package dev.oillamp;

import dev.cli.LampConversation;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampJob;
import dev.cli.LampJobAuthor;
import dev.cli.LampRunOutcome;
import dev.cli.LampSaveKind;

import dev.cli.LampSave;
import dev.cli.LampTask;
import dev.cli.LampRun;
import dev.cli.LampAgentProgress;
import dev.cli.LampProblem;
import dev.cli.LampPrompt;
import sprouts.Association;
import sprouts.Tuple;

/// Hands prompts to the agent (pi, in the sandbox) one at a time, and waits for each answer.
/// Prompts come from two places: jobs on the schedule that are due, and `oillamp agent <dir> prompt`. They wait in
/// one queue, so a question asked while a job is being worked on waits until it is done. Handling
/// one prompt is called a run (`run-12`).
///
/// A prompt is not passed on as written: [WakePromptUtil] puts the agent's notes and what recent
/// runs did in front of it. The lamp is saved before a job's run if anything changed, and after it
/// always, so the history keeps what the user did apart from what the agent did. The questions
/// someone asks are saved together instead, once the chat has been quiet for
/// `autosave.chat_quiet_minutes`, as a job's run begins, or as the session ends: saving a large
/// lamp takes a while, and a chat would wait for it twice with every question. A run is stopped after
/// `schedule.max_run_minutes`.
///
/// Due jobs are queued only while `schedule.enabled` is on, and only while they are late by no more
/// than `schedule.max_delay_minutes`; a later one is missed, and [LampEvent.RunMissed] says so. The
/// agent changes its own schedule through [#answerAgent], under the same rules as the user.
///
/// A run is numbered as it is queued, one above the highest number the history and this session
/// know of ([#numberRun]).
///
/// The queue is kept in memory only: prompts still waiting when the session ends are dropped. The
/// pi process belongs to [Harness], not to this class.
final class AgentRunner {

    /// How often the schedule is looked at when nothing has changed.
    static final Duration TICK = Duration.ofSeconds(30);
    /// How long the end of a session waits for a run to stop and be saved.
    static final Duration WIND_DOWN = Duration.ofMinutes(6);
    /// The most of an agent's last message kept in the snapshot's message.
    private static final int ANSWER_KEPT = 16 * 1024;

    private final Machine machine;
    private final LampEventSink sink;
    private final LampLayout layout;
    private final boolean mountedWorkspace;
    private final LampTomlConfig.Schedule config;
    private final LampTomlConfig.Autosave autosave;
    private final LampTomlConfig.History historyPolicy;
    private final SessionId session;
    private final ScheduleBook book;
    private final Harness harness;
    private final BackgroundTasks tasks;
    /// The session's queue. Every run's activity goes through it, so that one thread (the event
    /// loop) is the only writer of the state the host-access gate reads.
    private final java.util.function.Consumer<SessionEvent> post;

    private final LinkedBlockingDeque<Pending> queue = new LinkedBlockingDeque<>();
    private final Semaphore look = new Semaphore(0);
    private volatile Optional<Pending> current = Optional.empty();
    /// The conversation the run in progress is in, once pi has opened or named it.
    private volatile Optional<LampId.Conversation.Full> currentConversation = Optional.empty();
    /// The run someone cancelled while it was in progress. Kept by name, so that a cancel that comes
    /// before the harness has started the run still stops it, and one that comes late stops no
    /// other run.
    private volatile Optional<LampId.Run> cancelled = Optional.empty();
    private volatile boolean stopping;
    /// Whether the worker is saving a quiet chat, which an interrupt could break.
    private volatile boolean savingChat;
    /// The questions answered since the lamp was last saved, oldest first, while their chat is
    /// not yet quiet. Only the worker touches them, and [#stop] once the worker has ended.
    private final List<Answered> unsavedQuestions = new ArrayList<>();
    /// When the chat may be saved: quiet long enough after its last question, or after a save of
    /// it that failed, so that a history that cannot be written is not tried every second. Only
    /// the worker touches it.
    private Instant chatQuietFrom = Instant.MIN;
    private volatile Optional<Thread> worker = Optional.empty();
    /// Why the schedule could not be read the last time it was looked at, so that the same reason
    /// is reported once, not every half minute. Used only by the thread that watches the schedule.
    private Optional<String> unreadable = Optional.empty();
    /// The highest run number this session has given out. A run's snapshots are made as it begins
    /// and ends, if at all, so the history does not yet know the runs that wait or work now.
    private int lastNumbered;
    /// Where the runs' model requests go, and with which key.
    private volatile ModelRoute route;

    /// A run waiting its turn, why it was queued, and whoever waits for its end.
    private record Pending(LampRun run, Reason reason, CompletableFuture<LampEvent.RunFinished> done) {
        Optional<ScheduledJob> job() { return reason instanceof Reason.JobDue due ? Optional.of(due.job()) : Optional.empty(); }
        Optional<LampPrompt> prompt() { return reason instanceof Reason.Asked asked ? Optional.of(asked.prompt()) : Optional.empty(); }
        /// Whether it is saved by itself, rather than with the chat: it is not someone's question.
        boolean ownWork() { return !(reason instanceof Reason.Asked); }
    }

    /// Why a run was queued, with what only that kind of run has.
    private sealed interface Reason {
        /// Someone asked: what a person or a program sent, where it goes and what goes with it.
        record Asked(LampPrompt prompt) implements Reason {}
        /// A job came due; its run starts a conversation of its own.
        record JobDue(ScheduledJob job) implements Reason {}
        /// A background task ended while the agent was not working in its conversation.
        record TaskEnded(LampTask task) implements Reason {}
    }

    /// A question's run that ended, and the conversation it answered in, until its chat is saved.
    private record Answered(LampRun run, Optional<dev.cli.LampId.Conversation.Full> conversation) {}

    /// @param route        where model requests go and with which key, as the session starts
    /// @param instructions what the agent is told in addition to pi's own instructions, for the
    ///                     whole session; empty to leave pi's instructions as they are
    /// @param modelOnThisMachine whether the model service is on this machine, where a model may
    ///                     take minutes to begin an answer
    /// @param autosave     when runs are saved: a job's just before it begins and as it ends, and
    ///                     questions together once their chat is quiet
    /// @param post         puts a run's activity on the session's queue, so that the one event loop
    ///                     keeps it in the state; the host-access gate reads it from there
    AgentRunner(Machine machine, LampEventSink sink, ModelRoute route, Optional<String> model, LampLayout layout, LampTomlConfig.Schedule config,
                LampTomlConfig.Autosave autosave, LampTomlConfig.History historyPolicy, SessionId session,
                Optional<String> instructions, boolean modelOnThisMachine, boolean mountedWorkspace, java.util.function.Consumer<SessionEvent> post) {
        this.machine = machine;
        this.route = route;
        this.historyPolicy = historyPolicy;
        this.sink = sink;
        this.layout = layout;
        this.mountedWorkspace = mountedWorkspace;
        this.config = config;
        this.autosave = autosave;
        this.session = session;
        this.book = new ScheduleBook(layout);
        this.post = post;
        this.harness = new Harness(machine, layout, model, modelOnThisMachine, instructions, sink);
        this.tasks = new BackgroundTasks(machine, layout, sink, this::taskEnded);
    }

    /// Starts working, once the sandbox is up. Runs asked for before this wait until now.
    ///
    /// First the session's instructions and model are written into pi's files in the agent's
    /// home, so that pi, which the first run starts, reads them.
    void begin() {
        if (worker.isPresent()) return;
        harness.prepare(sink);
        worker = Optional.of(Thread.ofVirtual().name("oillamp-runs").start(this::performQueuedRuns));
        if (config.enabled()) Thread.ofVirtual().name("oillamp-schedule").start(this::watchTheSchedule);
    }

    /// A queued prompt: its run, whether it joined a run already going on, and a future completed
    /// when the run ends.
    record Queued(LampRun run, boolean joined, CompletableFuture<LampEvent.RunFinished> done) {}

    /// Queues `prompt`, its conversation named by its whole id, as a new run.
    ///
    /// @return the queued run; an error when the session is ending
    ///
    /// A prompt that asks to join a run in progress in its conversation, with
    /// [LampPrompt.WhileWorking], is steered into that run instead, when it still takes messages.
    Result<Queued> queue(PromptCheckUtil.Resolved prompt) {
        if (stopping) return Result.err(ProblemCatalogUtil.runRefused("the session is ending"));
        // Now, rather than when the run's turn comes: the program that sent it may delete its files.
        Result<AttachmentUtil.Stored> copied = AttachmentUtil.stored(layout, prompt.prompt());
        if (!(copied instanceof Result.Ok<AttachmentUtil.Stored>(AttachmentUtil.Stored stored, var _))) return Result.err(copied.problems());
        LampPrompt lampPrompt = stored.prompt();
        if (lampPrompt.placement() instanceof LampPrompt.Placement.In && prompt.conversation().isPresent()) {
            String said = lampPrompt.text().isBlank() ? "(a message with files and no text)" : lampPrompt.text().strip();
            Optional<Pending> joined = steerInto(prompt.conversation().get(), AttachmentUtil.withFiles(lampPrompt.text(), stored.files()),
                    stored.files(), lampPrompt.whileWorking(), lampPrompt.messageId(), said);
            if (joined.isPresent()) return Result.ok(new Queued(joined.get().run(), true, joined.get().done()));
        }
        CompletableFuture<LampEvent.RunFinished> done = new CompletableFuture<>();
        LampRun run = new LampRun(numberRun(), new LampRun.Cause.Asked(), prompt.prompt().text().strip(), prompt.conversation(), stored.files());
        enqueue(new Pending(run, new Reason.Asked(stored.prompt()), done));
        return Result.ok(new Queued(run, false, done));
    }

    /// Steers `text` into the run in progress, if it works in `conversation` and still takes
    /// messages.
    ///
    /// @param instruction what the host-access checker takes for what the person added to the run
    /// @return the run it joined; empty when it joined none
    private Optional<Pending> steerInto(LampId.Conversation.Full conversation, String text, Tuple<dev.cli.LampFile> files,
                                        LampPrompt.WhileWorking how, Optional<LampId.Message> messageId, String instruction) {
        Optional<Pending> working = current;
        Optional<LampId.Conversation.Full> where = currentConversation.or(() -> working.flatMap(pending -> pending.run().conversation()));
        if (working.isEmpty() || !where.equals(Optional.of(conversation))) return Optional.empty();
        if (!harness.steer(text, files, how, messageId)) return Optional.empty();
        post.accept(new SessionEvent.RunSteered(working.get().run().id().value(), instruction));
        return working;
    }

    /// Has every run from the next one on answered by `model`, as the service names it, and
    /// makes it pi's default for new conversations.
    void useModel(String model) { harness.useModel(model, sink); }

    /// Has pi add `text` to its system prompt from the next run on, in place of the session's
    /// instructions so far.
    void useInstructions(String text) { harness.useInstructions(text, sink); }

    /// Sends `key` with every model request from now on, to the same service, in place of the key
    /// the session started with. The model relay and the host-access checker take it at their next
    /// request, since they ask for [#route] for every one.
    void useKey(String key) { route = new ModelRoute(route.service(), route.keyEnv(), Optional.of(key)); }

    /// Where the next model request goes, and with which key: the model relay and the host-access
    /// checker ask for every request.
    ModelRoute route() { return route; }

    /// The model the next run is answered by, as [#useModel] or `--model` last said; empty when
    /// the session leaves it to pi.
    Optional<String> model() { return harness.model(); }

    /// Stops a run: the one in progress, or one still waiting, which then never starts.
    ///
    /// @param run the run, or empty for the one in progress
    /// @return what was cancelled, or why nothing was
    Result<String> cancel(Optional<String> run) {
        Optional<Pending> working = current;
        if (working.isPresent() && run.map(id -> id.equals(working.get().run().id().value())).orElse(true)) {
            cancelled = Optional.of(working.get().run().id());
            return Result.ok(working.get().run().id().value());
        }
        if (run.isEmpty()) return Result.err(ProblemCatalogUtil.runRefused("the agent is not working on anything"));
        for (Pending waiting : queue)
            if (waiting.run().id().value().equals(run.get()) && queue.remove(waiting)) {
                LampEvent.RunFinished finished = new LampEvent.RunFinished(waiting.run(), LampRunOutcome.CANCELLED,
                        "cancelled before the agent got to it", Optional.empty(), Duration.ZERO, waiting.run().conversation());
                sink.accept(finished);
                waiting.done().complete(finished);
                return Result.ok(run.get());
            }
        return Result.err(ProblemCatalogUtil.runRefused("no run called " + run.get() + " is in progress or waiting"));
    }

    /// The run in progress and those waiting, for `oillamp status`.
    LampEvent.AgentStatus status() {
        Tuple<LampRun> waiting = Tuple.of(LampRun.class);
        for (Pending pending : queue) waiting = waiting.add(pending.run());
        return new LampEvent.AgentStatus(current.map(pending -> new LampEvent.AgentStatus.Current(pending.run(), harness.toolCallWaiting())),
                waiting, tasks.running());
    }

    /// Gives the agent the answer to the call `toolCallId` of a client's tool, which the run in
    /// progress waits for. With `run`, only a call of that run.
    Result<LampId.ToolCall> answerToolCall(LampId.ToolCall toolCallId, String text, boolean failed, Optional<String> run) {
        if (run.isPresent() && !current.map(pending -> pending.run().id().value()).equals(run))
            return Result.err(ProblemCatalogUtil.noToolCallWaiting(toolCallId, "the run " + run.get() + " is not in progress"));
        return harness.answerToolCall(toolCallId, text, failed);
    }

    /// Looks at the schedule now, because it changed.
    void scheduleChanged() { look.release(); }

    /// What the agent is doing, for `oillamp status`.
    String describe() {
        String waiting = queue.isEmpty() ? "" : ", " + queue.size() + " more waiting";
        return current.map(pending -> "working on " + pending.run().id() + " (" + causeOf(pending.run()) + ")" + waiting)
                .orElse(queue.isEmpty() ? "idle" : "starting" + waiting);
    }

    boolean busy() { return current.isPresent() || !queue.isEmpty(); }

    /// Why a run was woken, in a word or two, for `status` and the history.
    private static String causeOf(LampRun run) {
        return switch (run.cause()) {
            case LampRun.Cause.Asked _ -> "asked";
            case LampRun.Cause.JobDue due -> "job " + due.job();
            case LampRun.Cause.TaskEnded ended -> "task " + ended.task();
        };
    }

    /// The run in progress, if any. The host-access gate judges a request by this run, because
    /// the session knows which run the agent is in and the agent's own word for it is no fact.
    Optional<LampRun> currentRun() { return current.map(Pending::run); }

    /// Stops the run in progress, if any, and every waiting one, as the session ends. Waits until
    /// the run in progress is saved, for at most [#WIND_DOWN].
    void stop() {
        stopping = true;
        tasks.stopAll();
        harness.stop();
        look.release();
        // A worker with no run waits for the next one with a timed poll, and would notice
        // `stopping` when the poll times out. That time-out has been seen to come more than a
        // minute late on a virtual thread, holding up the end of the session, so an idle worker
        // is woken at once. Never one working on a run: an interrupt could break the save at its
        // end. The worker sets `current` before it looks at `stopping`, and this method the other
        // way round, so one of the two always sees the other: either the worker is woken here, or
        // it sees `stopping` and leaves its run to be reported below as never started.
        // Nor one saving a quiet chat, for the same reason, with the same care: the worker sets
        // `savingChat` before it looks at `stopping`.
        if (current.isEmpty() && !savingChat) worker.ifPresent(Thread::interrupt);
        boolean ended = worker.map(thread -> {
            try {
                thread.join(WIND_DOWN);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return !thread.isAlive();
        }).orElse(true);
        // The chat is over with the session, however long ago its last question was. Not while
        // a worker that did not end might still touch the questions.
        if (ended) saveChat();
        for (Pending left; (left = queue.poll()) != null; ) {
            LampEvent.RunFinished finished = new LampEvent.RunFinished(left.run(), LampRunOutcome.INTERRUPTED,
                    "the session ended before the agent got to it", Optional.empty(), Duration.ZERO,
                    left.run().conversation());
            // An application that sent the question waits for this event, not for the future.
            sink.accept(finished);
            left.done().complete(finished);
        }
        harness.close();
    }

    // ─── the schedule ──────────────────────────────────────────────────────────────────────

    private void watchTheSchedule() {
        while (!stopping) {
            removeFinishedJobsAndQueueDueOnes();
            try {
                look.tryAcquire(TICK.toMillis(), TimeUnit.MILLISECONDS);
                look.drainPermits();
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void removeFinishedJobsAndQueueDueOnes() {
        Instant now = machine.now();
        ZoneId zone = machine.zone();
        Result<Schedule> read = book.read();
        if (!(read instanceof Result.Ok<Schedule>(Schedule schedule, var _))) {
            Optional<String> why = Optional.of(read.problems().first().whatHappened());
            if (!why.equals(unreadable)) sink.acceptProblems(read.problems().map(ProblemCatalogUtil::asWarning));
            unreadable = why;
            return;
        }
        if (unreadable.isPresent()) sink.accept(new LampEvent.Ok("schedule", "the schedule can be read again"));
        unreadable = Optional.empty();
        for (ScheduledJob finished : schedule.finished(now, zone))
            if (book.update(current -> Result.ok(current.without(finished.id())), s -> s).isOk())
                sink.accept(new LampEvent.JobRemoved(finished.describe(zone, now), finished.expiredAt(now)
                        ? "it expired" : "it ran, and will not run again"));
        for (ScheduledJob due : schedule.due(now, zone)) {
            if (stopping || isQueued(due.id())) continue;
            if (hasRunItsOneTime(due)) {
                if (book.update(current -> Result.ok(current.without(due.id())), s -> s).isOk())
                    sink.accept(new LampEvent.JobRemoved(due.describe(zone, now),
                            "it runs once and already has; an earlier state of the lamp brought it back"));
                continue;
            }
            Optional<Instant> missed = due.missedAt(now, zone, config.maxDelay());
            if (missed.isPresent()) {
                passOver(due, missed.get(), now, zone);
                continue;
            }
            if (due.author() == LampJobAuthor.AGENT && agentRunsInADay(now) >= config.maxAgentRunsPerDay()) {
                book.update(current -> Result.ok(current.ran(due.id(), now)), s -> s);
                sink.accept(new LampEvent.Info("schedule",
                        due.id() + " was due, but was skipped: the agent's jobs ran "
                        + config.maxAgentRunsPerDay() + " times in the last 24 hours, the most "
                        + "`schedule.max_agent_runs_per_day` allows"));
                continue;
            }
            enqueue(new Pending(new LampRun(numberRun(), Optional.of(new LampId.Job(due.id())), due.prompt(), Optional.empty()),
                    new Reason.JobDue(due), new CompletableFuture<>()));
        }
    }

    /// Leaves out a run that is too late, and tells whoever listens, so that an application can
    /// still have the job's prompt answered if it wants to. A repeating job then waits for its
    /// next time after now; a job that runs once has none, and comes off the schedule.
    private void passOver(ScheduledJob job, Instant due, Instant now, ZoneId zone) {
        boolean once = job.when() instanceof ScheduledJob.When.Once;
        if (!book.update(current -> Result.ok(once ? current.without(job.id()) : current.ran(job.id(), now)), s -> s).isOk())
            return;
        LampJob passed = job.ranAt(now).describe(zone, now);
        sink.accept(new LampEvent.RunMissed(passed, due, Duration.between(due, now)));
        if (once) sink.accept(new LampEvent.JobRemoved(passed, "its one run, due at "
                + TimeNotationUtil.show(due, zone) + ", was missed: it was more than "
                + config.maxDelayMinutes() + " minutes late, the most `schedule.max_delay_minutes` allows"));
    }

    /// The name of a new run, such as `run-12`: one above the highest number on any branch of the
    /// history and the highest this session gave out, whichever is higher. Not a counter in the
    /// schedule file, because a restore or a switch brings that file back, and the counter with it.
    /// Every branch, because each branch has its own runs, and a number must name one run of the
    /// lamp, whichever branch it was on. Not the history alone either, because the runs that wait or
    /// work now are not in it yet. A history that cannot be read counts as one without runs.
    private synchronized LampId.Run numberRun() {
        int saved = new History(layout).highestRun().orElseGet(problems -> 0);
        lastNumbered = Math.max(lastNumbered, saved) + 1;
        return new LampId.Run("run-" + lastNumbered);
    }

    private boolean isQueued(String job) {
        LampId.Job wanted = new LampId.Job(job);
        return current.flatMap(pending -> pending.run().job()).filter(wanted::equals).isPresent()
            || queue.stream().anyMatch(pending -> pending.run().job().filter(wanted::equals).isPresent());
    }

    /// How many runs of the agent's own jobs began in the last 24 hours: those in progress or
    /// waiting now, and those [LampLayout#agentRuns()] lists, which holds every run that began
    /// whether a snapshot was saved after it or not. Also those the history records on any branch,
    /// since every run costs tokens whichever branch it was on, for the runs of a lamp from before
    /// that file was kept. Each run counts once, by its name.
    private int agentRunsInADay(Instant now) {
        Set<String> runs = new HashSet<>(agentRunsListed(now).keySet());
        for (Pending pending : queue) if (isAgents(pending)) runs.add(pending.run().id().value());
        current.filter(AgentRunner::isAgents).ifPresent(pending -> runs.add(pending.run().id().value()));
        runs.addAll(new History(layout).agentRunsInADay(now).orElseGet(_ -> Set.of()));
        return runs.size();
    }

    /// Whether the run is one of the agent's own jobs, which `schedule.max_agent_runs_per_day`
    /// limits. A run for a background task that ended is not: it goes on with the work of the run
    /// that started the task.
    private static boolean isAgents(Pending pending) {
        return pending.job().filter(job -> job.author() == LampJobAuthor.AGENT).isPresent();
    }

    /// The runs [LampLayout#agentRuns()] lists as begun in the last day, with when each began. A
    /// file that cannot be read lists none: the history still counts the runs it records.
    private synchronized Map<String, Instant> agentRunsListed(Instant now) {
        Map<String, Instant> runs = new LinkedHashMap<>();
        for (String line : FilesystemUtil.readString(layout.agentRuns()).orElse("").lines().toList()) {
            String[] parts = line.split(" ", -1);
            if (parts.length != 2) continue;
            try {
                Instant began = Instant.ofEpochSecond(Long.parseLong(parts[1]));
                if (began.isAfter(now.minus(Duration.ofDays(1)))) runs.put(parts[0], began);
            } catch (NumberFormatException | java.time.DateTimeException unreadable) {
                // A line oillamp did not write; it counts no run.
            }
        }
        return runs;
    }

    /// Adds a run of the agent's own jobs to [LampLayout#agentRuns()], as `<run> <epoch second>`,
    /// and drops the runs that began more than a day ago, so the file stays as small as the limit.
    private synchronized void listAgentRun(String run, Instant began) {
        Map<String, Instant> runs = agentRunsListed(began);
        runs.put(run, began);
        StringBuilder text = new StringBuilder();
        runs.forEach((name, at) -> text.append(name).append(' ').append(at.getEpochSecond()).append('\n'));
        try {
            FilesystemUtil.writeBytes(layout.agentRuns(), text.toString().getBytes(StandardCharsets.UTF_8), PosixMode.PRIVATE_FILE);
        } catch (IOException unwritable) {
            sink.accept(new LampEvent.Warning(ProblemCatalogUtil.agentRunsNotListed(layout.agentRuns(),
                    ProblemCatalogUtil.reason(unwritable))));
        }
    }

    /// How many jobs [LampLayout#oneTimeRuns()] lists at most, the newest: enough for years.
    private static final int MOST_ONE_TIME_RUNS = 1000;

    /// Whether `job` runs once and has. Such a job is off the schedule from the moment its run
    /// begins, but a restore, a switch or a reset brings back a schedule from before that, with
    /// the job on it. The user went back to undo what was done, not to have it done again.
    private boolean hasRunItsOneTime(ScheduledJob job) {
        return job.when() instanceof ScheduledJob.When.Once && oneTimeRunsListed().contains(oneTimeRun(job));
    }

    /// A job's line in [LampLayout#oneTimeRuns()]: its id, and when it was added, because a job
    /// added after a restore can get the id of one that ran before it.
    private static String oneTimeRun(ScheduledJob job) { return job.id() + " " + job.created(); }

    private List<String> oneTimeRunsListed() {
        return FilesystemUtil.readString(layout.oneTimeRuns()).orElse("").lines().toList();
    }

    private void listOneTimeRun(ScheduledJob job) {
        List<String> runs = new ArrayList<>(oneTimeRunsListed());
        runs.add(oneTimeRun(job));
        List<String> newest = runs.subList(Math.max(0, runs.size() - MOST_ONE_TIME_RUNS), runs.size());
        try {
            FilesystemUtil.writeBytes(layout.oneTimeRuns(), (String.join("\n", newest) + "\n").getBytes(StandardCharsets.UTF_8),
                    PosixMode.PRIVATE_FILE);
        } catch (IOException unwritable) {
            sink.accept(new LampEvent.Info("schedule", "could not note that " + job.id() + " ran, so it may run again "
                    + "after a restore: " + ProblemCatalogUtil.reason(unwritable)));
        }
    }

    private void enqueue(Pending pending) {
        int ahead = queue.size() + (current.isPresent() ? 1 : 0);
        queue.add(pending);
        if (ahead > 0) sink.accept(new LampEvent.RunQueued(pending.run(), ahead - 1));
    }

    // ─── a run ─────────────────────────────────────────────────────────────────────────────

    private void performQueuedRuns() {
        while (!stopping) {
            Pending next;
            try {
                next = queue.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (next == null) {
                saveChatIfQuiet();
                continue;
            }
            current = Optional.of(next);
            if (stopping) {
                current = Optional.empty();
                queue.addFirst(next);
                return;
            }
            LampEvent.RunFinished finished;
            Optional<RuntimeException> crashed = Optional.empty();
            try {
                finished = perform(next);
            } catch (RuntimeException bug) {
                crashed = Optional.of(bug);
                // Whoever heard the run start must hear it end, or it seems to go on for ever.
                finished = new LampEvent.RunFinished(next.run(), LampRunOutcome.FAILED,
                        ProblemCatalogUtil.reason(bug), Optional.empty(), Duration.ZERO, next.run().conversation());
            }
            // Reported here, once, and outside the catch above: a listener that fails on this
            // event must not make the run look failed and finish a second time. Whoever waits for
            // the run is answered even then.
            try {
                if (crashed.isPresent())
                    sink.accept(new LampEvent.Warning(
                            ProblemCatalogUtil.runFailed(next.run().id().value(), ProblemCatalogUtil.reason(crashed.get()))));
                sink.accept(finished);
            } finally {
                next.done().complete(finished);
                current = Optional.empty();
                currentConversation = Optional.empty();
            }
        }
    }

    private LampEvent.RunFinished perform(Pending pending) {
        LampRun run = pending.run();
        // A prompt that waited may no longer fit its conversation; then it never starts.
        Optional<LampPrompt> placed = switch (pending.reason()) {
            case Reason.Asked asked -> Optional.of(asked.prompt());
            case Reason.TaskEnded ended -> Optional.of(LampPrompt.in(ended.task().conversation(), run.prompt()));
            case Reason.JobDue _ -> Optional.empty();
        };
        Optional<LampProblem> conflict = placed.flatMap(prompt -> PromptCheckUtil.problem(layout, prompt));
        Result<Optional<Harness.Target>> target = placed.map(prompt -> PromptCheckUtil.target(layout, prompt))
                .orElse(Result.ok(Optional.empty()));
        if (conflict.isEmpty() && target instanceof Result.Err<Optional<Harness.Target>> wrong) conflict = Optional.of(wrong.problems().first());
        if (conflict.isPresent())
            return new LampEvent.RunFinished(run, LampRunOutcome.CONFLICT, conflict.get().whatHappened(), Optional.empty(),
                    Duration.ZERO, run.conversation());
        Optional<Harness.Target> where = ((Result.Ok<Optional<Harness.Target>>) target).value();
        // The questions a job interrupts keep a snapshot of their own, rather than going into the
        // job's: there they would lose their conversation, and count as what the job changed.
        // Before the job is marked as run, so that the schedule's change is the job's. When the
        // save fails, the job's snapshots hold them, as below.
        if (pending.ownWork()) saveChat();
        Instant started = machine.now();
        ZoneId zone = machine.zone();
        pending.job().ifPresent(job -> startedJob(job, started, zone));
        if (isAgents(pending)) listAgentRun(run.id().value(), started);
        currentConversation = run.conversation();
        sink.accept(new LampEvent.RunStarted(run));
        // Without the names of its files, which may be a stranger's words and not the person's: the
        // host-access checker takes this for what the person asked.
        post.accept(new SessionEvent.RunBegan(run.id().value(), instructionOf(pending)));

        History history = new History(layout, historyPolicy, sink);
        try {
        Association<String, String> trailers = Association.between(String.class, String.class)
                .put(GitObjectUtil.RUN_TRAILER, run.id().value());
        Optional<String> base = Optional.empty();
        // A question is saved with the rest of its chat, unless each one is saved by itself.
        boolean savedByItself = pending.ownWork() || autosave.savesEachQuestion();
        // Whether the history now holds what the questions before this run changed.
        boolean heldTheChat = false;
        if (savedByItself && autosave.beforeRun()) {
            Result<History.Saving> before = history.save(LampSaveKind.BEFORE_RUN, "before " + run.id(), Optional.of(session),
                    trailers, false, started);
            if (before instanceof Result.Ok<History.Saving>(History.Saving saving, var _)) {
                saving.made().ifPresent(made -> sink.accept(new LampEvent.Saved(made, saving.files())));
                base = saving.latest().map(saved -> saved.id().value());
                heldTheChat = true;
            } else {
                sink.acceptProblems(before.problems().map(ProblemCatalogUtil::asWarning));
            }
        } else {
            // Without a save just before, the newest snapshot is the nearest to where the run
            // began, and what the run changed then also holds what changed since that snapshot.
            base = history.pinLatest().orElseGet(_ -> Optional.empty());
        }

        // A job wakes an agent that knows nothing of why, so its prompt carries the agent's notes
        // and recent runs. What a person asks goes as they wrote it: it is what a chat shows as
        // their message, and AGENTS.md already tells the agent to read its notes.
        String prompt = pending.job().isPresent() ? wakePrompt(pending, history, started, zone)
                                                  : AttachmentUtil.withFiles(run.prompt(), run.files());
        // A job's conversation is named after its run; a question someone asked is known by itself.
        // LampConversation#job reads the job back from this name, so the two change together.
        Optional<String> name = run.job().map(job -> run.id() + " (" + job + ")");
        Harness.Answer answer = harness.run(name, prompt, config.maxRun(), where, extrasOf(pending),
                () -> cancelled.equals(Optional.of(run.id())),
                progress -> remember(progress, run.id()));
        if (answer.outcome() == LampRunOutcome.FAILED && !answer.text().isBlank() && answer.text().startsWith("pi "))
            sink.accept(new LampEvent.Warning(ProblemCatalogUtil.runFailed(run.id().value(), answer.text())));
        Instant ended = machine.now();

        String outcome = answer.outcome().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        String said = answer.text().strip();
        if (said.length() > ANSWER_KEPT) said = said.substring(0, ANSWER_KEPT) + "\n[…]";
        Association<String, String> after = trailers
                .put(GitObjectUtil.AUTHOR_TRAILER, switch (pending.reason()) {
                    case Reason.Asked _ -> "user";
                    case Reason.JobDue due -> due.job().author() == LampJobAuthor.AGENT ? "agent" : "user";
                    case Reason.TaskEnded _ -> "agent";
                })
                .put(GitObjectUtil.OUTCOME_TRAILER, outcome);
        if (pending.job().isPresent()) after = after.put(GitObjectUtil.JOB_TRAILER, pending.job().get().id());
        if (base.isPresent()) after = after.put(GitObjectUtil.BASE_TRAILER, base.get());
        Optional<dev.cli.LampId.Conversation.Full> conversation = answer.conversation().map(dev.cli.LampId.Conversation.Full::new).or(run::conversation);
        if (conversation.isPresent()) after = after.put(GitObjectUtil.CONVERSATION_TRAILER, conversation.get().value());
        String message = run.id() + " (" + causeOf(run) + ") " + outcome
                + (said.isEmpty() ? "" : "\n\n" + said);
        Optional<LampSave> snapshot = Optional.empty();
        if (!savedByItself) {
            unsavedQuestions.add(new Answered(run, conversation));
            chatQuietFrom = ended.plus(Duration.ofMinutes(autosave.chatQuietMinutes()));
        }
        if (savedByItself && autosave.afterRun()) {
            Result<History.Saving> saved = history.save(LampSaveKind.RUN, message, Optional.of(session), after, true, ended);
            if (saved instanceof Result.Ok<History.Saving>(History.Saving saving, var _)) {
                snapshot = saving.made();
                heldTheChat |= snapshot.isPresent();
                if (!saving.skipped().isEmpty())
                    sink.accept(new LampEvent.Warning(
                            ProblemCatalogUtil.filesNotSaved(layout.root(), saving.skipped())));
            } else {
                sink.acceptProblems(saved.problems().map(ProblemCatalogUtil::asWarning));
            }
        }
        // A snapshot of a job's run holds what the chat before it changed too, when the chat
        // could not be saved by itself before the run. One that failed does not, and the chat
        // waits for its own save.
        if (heldTheChat) unsavedQuestions.clear();
        return new LampEvent.RunFinished(run, answer.outcome(), answer.text().strip(),
                snapshot, Duration.between(started, ended), conversation);
        } finally {
            history.releaseBase();
        }
    }

    /// What the host-access checker takes for what the person asked in `pending`. The notice of a
    /// background task's end holds the end of its output, which the sandbox wrote, so the checker
    /// is not shown it as the person's words.
    private static String instructionOf(Pending pending) {
        return switch (pending.reason()) {
            case Reason.TaskEnded ended -> noInstructionFor(ended.task());
            case Reason.Asked _, Reason.JobDue _ ->
                pending.run().prompt().isBlank() ? "(a message with files and no text)" : pending.run().prompt();
        };
    }

    private static String noInstructionFor(LampTask task) {
        return "(no instruction of the person's: the agent's background task " + task.id()
             + " ended; the notice holds its output, which came from the sandbox)";
    }

    /// What goes with a prompt besides its text. A prompt from a head that brings no state of its
    /// own starts with the head's state, as the conversation holds it now.
    private Harness.Extras extrasOf(Pending pending) {
        if (pending.prompt().isEmpty()) return Harness.Extras.NONE;
        LampPrompt prompt = pending.prompt().get();
        Optional<dev.cli.LampConversationHead> head = switch (prompt.placement()) {
            case LampPrompt.Placement.ContinueFrom from -> Optional.of(from.head());
            case LampPrompt.Placement.ForkFrom from -> Optional.of(from.head());
            case LampPrompt.Placement.InsteadOf instead -> Optional.of(instead.head());
            case LampPrompt.Placement.Fresh _, LampPrompt.Placement.Importing _, LampPrompt.Placement.In _ -> Optional.empty();
        };
        Optional<String> state = prompt.state().or(() -> head
                .flatMap(at -> dev.lamp.Lamp.conversationHead(layout.root(), at.conversationId(), at.messageId()))
                .flatMap(dev.cli.LampConversationHead::state));
        Optional<dev.cli.LampId.ConversationKey> key = switch (prompt.placement()) {
            case LampPrompt.Placement.Fresh fresh -> fresh.key();
            case LampPrompt.Placement.Importing importing -> importing.key();
            default -> Optional.empty();
        };
        dev.cli.LampConversationTags tags = switch (prompt.placement()) {
            case LampPrompt.Placement.Fresh fresh -> fresh.tags();
            case LampPrompt.Placement.Importing importing -> importing.tags();
            default -> dev.cli.LampConversationTags.none();
        };
        Optional<dev.cli.LampTranscript> history = prompt.placement() instanceof LampPrompt.Placement.Importing importing
                ? Optional.of(importing.history()) : Optional.empty();
        return new Harness.Extras(prompt.messageId(), state, prompt.context(), prompt.clientTools(), key, tags, history,
                pending.run().prompt(), pending.run().files(), prompt.acceptsFiles());
    }

    /// Puts what the run did on the session's queue first, and only then tells the application:
    /// whoever has heard of a tool call can count on a host request made after it being judged
    /// with that call among the run's activity.
    private void remember(LampAgentProgress progress, LampId.Run run) {
        if (progress instanceof LampAgentProgress.ConversationOpened opened
                && current.map(pending -> pending.run().id().value()).equals(Optional.of(run.value())))
            currentConversation = Optional.of(opened.conversationId());
        if (progress instanceof LampAgentProgress.ToolCallEnded closed)
            post.accept(new SessionEvent.RunToolCalled(run.value(), closed.call().name(), closed.call().summary()));
        if (progress instanceof LampAgentProgress.ReasoningText thought)
            post.accept(new SessionEvent.RunThought(run.value(), thought.delta()));
        sink.accept(new LampEvent.RunProgress(run, progress));
    }

    // ─── saving a chat ─────────────────────────────────────────────────────────────────────

    /// Saves the chat once no run has begun for `autosave.chat_quiet_minutes` since its last
    /// question was answered. On the worker, between runs, so that no run changes the lamp
    /// while it is saved, and a question asked meanwhile waits for the save.
    private void saveChatIfQuiet() {
        if (unsavedQuestions.isEmpty() || machine.now().isBefore(chatQuietFrom)) return;
        savingChat = true;
        try {
            if (!stopping && !saveChat()) chatQuietFrom = machine.now().plus(Duration.ofMinutes(autosave.chatQuietMinutes()));
        } finally {
            savingChat = false;
        }
    }

    /// Saves the questions answered since the last save in one snapshot, which names the last of
    /// them as its run, so that run numbers stay unique beyond this session. Made even when
    /// nothing changed, for that reason, as a run's last snapshot is. When the save fails, the
    /// questions wait for the next.
    ///
    /// @return false when the save failed
    private boolean saveChat() {
        if (unsavedQuestions.isEmpty()) return true;
        Answered first = unsavedQuestions.getFirst();
        Answered last = unsavedQuestions.getLast();
        boolean one = unsavedQuestions.size() == 1;
        Association<String, String> trailers = Association.between(String.class, String.class)
                .put(GitObjectUtil.RUN_TRAILER, last.run().id().value())
                .put(GitObjectUtil.AUTHOR_TRAILER, "user");
        if (last.conversation().isPresent()) trailers = trailers.put(GitObjectUtil.CONVERSATION_TRAILER, last.conversation().get().value());
        String message = one ? last.run().id() + " (asked)"
                                       : first.run().id() + " to " + last.run().id() + " (asked)";
        Result<History.Saving> saved = new History(layout, historyPolicy, sink)
                .save(LampSaveKind.CHAT, message, Optional.of(session), trailers, true, machine.now());
        if (saved instanceof Result.Ok<History.Saving>(History.Saving saving, var _)) {
            unsavedQuestions.clear();
            saving.made().ifPresent(made -> sink.accept(new LampEvent.Saved(made, saving.files())));
            if (!saving.skipped().isEmpty())
                sink.accept(new LampEvent.Warning(ProblemCatalogUtil.filesNotSaved(layout.root(), saving.skipped())));
            return true;
        }
        sink.acceptProblems(saved.problems().map(ProblemCatalogUtil::asWarning));
        return false;
    }

    /// Records that a job's run began. A job that runs once is then done, and comes off the schedule.
    private void startedJob(ScheduledJob job, Instant now, ZoneId zone) {
        boolean once = job.when() instanceof ScheduledJob.When.Once;
        if (once) listOneTimeRun(job);
        book.update(schedule -> Result.ok(once ? schedule.without(job.id()) : schedule.ran(job.id(), now)), s -> s);
        if (once) sink.accept(
                new LampEvent.JobRemoved(job.describe(zone, now), "it runs once, and this is that run"));
    }

    private String wakePrompt(Pending pending, History history, Instant now, ZoneId zone) {
        Optional<WakePromptUtil.HandoverNotes> notes = notes(layout.agentDir(), layout.handover(), false);
        // The old notes file belonged to the lamp. A host project's NOTES.md is not a handover.
        if (!mountedWorkspace)
            notes = notes.or(() -> notes(layout.agentDir(), layout.workspace().resolve("NOTES.md"), true));
        Tuple<WakePromptUtil.Described> recent = recentRuns(history, WakePromptUtil.RECENT_RUNS);
        WakePromptUtil.Reason reason = pending.job().<WakePromptUtil.Reason>map(WakePromptUtil.Reason.ByJob::new)
                .orElseGet(WakePromptUtil.Reason.Asked::new);
        return WakePromptUtil.render(reason, pending.run().prompt(), notes, config.notesMaxKb() * 1024, recent,
                                     autosave.afterRun(), now, zone);
    }

    /// The agent's notes in `file`, unless there are none. A link is not followed: the agent could
    /// have it point at any file of the user's, which the prompt would then carry into the
    /// sandbox. Such notes count as none, so the agent is asked to write them anew. Notes that
    /// are there but cannot be read, such as a file over [FilesystemUtil#LARGEST_AGENT_FILE],
    /// say why, so the agent mends them rather than start over.
    private static Optional<WakePromptUtil.HandoverNotes> notes(Path home, Path file, boolean inOldPlace) {
        try {
            return FilesystemUtil.readInAgentHome(home, home.relativize(file)).filter(text -> !text.isBlank())
                    .map(text -> new WakePromptUtil.HandoverNotes(text, inOldPlace));
        } catch (FilesystemUtil.LinkInAgentHome link) {
            return Optional.empty();
        } catch (IOException failed) {
            // The reason names the file on the host; the agent knows its home as `~`.
            String why = ProblemCatalogUtil.reason(failed).replace(home.toString(), "~");
            return Optional.of(new WakePromptUtil.HandoverNotes("", inOldPlace, Optional.of(why)));
        }
    }

    /// The last `count` runs on the current branch, newest first, with what each changed. Another
    /// branch's runs are left out: the agent remembers the state it is in, not the others.
    private static Tuple<WakePromptUtil.Described> recentRuns(History history, int count) {
        Tuple<WakePromptUtil.Described> found = Tuple.of(WakePromptUtil.Described.class);
        Result<Tuple<GitObjectUtil.Commit>> commits = history.commitList();
        if (!(commits instanceof Result.Ok<Tuple<GitObjectUtil.Commit>>(Tuple<GitObjectUtil.Commit> all, var _))) return found;
        for (GitObjectUtil.Commit commit : all) {
            if (found.size() >= count) break;
            Optional<WakePromptUtil.Past> past = WakePromptUtil.Past.of(commit);
            if (past.isEmpty()) continue;
            found = found.add(describe(history, past.get(), WakePromptUtil.CHANGES_SHOWN));
        }
        return found;
    }

    private static WakePromptUtil.Described describe(History history, WakePromptUtil.Past past, int most) {
        Optional<History.Changes> changes = history.runChanges(past.base(), past.tree(), most)
                .orElseGet(_ -> Optional.empty());
        return changes.map(found -> new WakePromptUtil.Described(past, found.shown(), found.more(), true))
                .orElseGet(() -> new WakePromptUtil.Described(past, Tuple.of(History.Change.class), false, false));
    }

    // ─── the agent's requests ──────────────────────────────────────────────────────────────

    /// Answers the agent's background task tools, which ask through their socket in the sandbox.
    /// The session holds the tasks; the tools only forward the agent's calls. Requests:
    ///
    /// - `start`, with `command`, `label`, `cwd` and `toolCall`, the agent's `background_start`
    ///   call: only during a run, whose conversation the task's end goes to;
    /// - `list`; `output`, with `task` and `lines`; `stop`, with `task`.
    ///
    /// The answers are written for the agent to read.
    Control.Reply answerBackground(Control.Request request) {
        return switch (request.op()) {
            case "start" -> startTask(request);
            case "list" -> Control.Reply.ok().with("text", BackgroundTaskTextUtil.listing(tasks.all()));
            case "output" -> taskNamed(request).map(task -> {
                try {
                    return Control.Reply.ok().with("text", BackgroundTaskTextUtil.output(task,
                            tasks.output(task.id(), BackgroundTasks.LARGEST_OUTPUT), linesWanted(request)));
                } catch (IOException unreadable) {
                    return Control.Reply.failed("the log of " + task.id() + " cannot be read: " + ProblemCatalogUtil.reason(unreadable));
                }
            }).orElseGet(() -> noSuchTask(request));
            case "stop" -> taskNamed(request).flatMap(task -> tasks.stop(task.id()))
                    .map(task -> Control.Reply.ok().with("text", task.running()
                            ? "Stopping " + task.id() + ". You will not be told when it has ended."
                            : task.id() + " is not running: " + BackgroundTaskTextUtil.state(task.state()) + "."))
                    .orElseGet(() -> noSuchTask(request));
            default -> Control.Reply.failed("unknown request: " + request.op() + ". The requests here are start, list, output and stop.");
        };
    }

    private Control.Reply startTask(Control.Request request) {
        String command = request.arguments().get("command").orElse("").strip();
        if (command.isEmpty()) return Control.Reply.failed("Give a command to run in the background.");
        if (stopping) return Control.Reply.failed("The session is ending, so no task can start.");
        Optional<Pending> working = current;
        Optional<LampId.Conversation.Full> conversation = currentConversation;
        if (working.isEmpty() || conversation.isEmpty())
            return Control.Reply.failed("A background task can only be started during a run of yours.");
        LampId.ToolCall toolCall;
        try {
            toolCall = new LampId.ToolCall(request.arguments().get("toolCall").orElse(""));
        } catch (IllegalArgumentException notAnId) {
            return Control.Reply.failed("say which tool call starts the task");
        }
        LampTask task = tasks.start(command, request.arguments().get("label").orElse("").strip(),
                request.arguments().get("cwd").orElse(""), conversation.get(), working.get().run().id(), toolCall);
        return Control.Reply.ok().with("task", task.id().value()).with("text", "Started " + task.id()
                + (task.label().isEmpty() ? "" : " (" + task.label() + ")") + ". It runs in the background; you will be told "
                + "when it ends, in this conversation. Read its output with background_output(\"" + task.id()
                + "\"), or stop it with background_stop(\"" + task.id() + "\").");
    }

    private Optional<LampTask> taskNamed(Control.Request request) {
        try {
            return tasks.task(new LampId.Task(request.arguments().get("task").orElse("").strip()));
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }

    private static Control.Reply noSuchTask(Control.Request request) {
        return Control.Reply.failed("There is no task called '" + request.arguments().get("task").orElse("")
                + "' in this session. background_list lists them.");
    }

    private static int linesWanted(Control.Request request) {
        try {
            return Math.max(1, Math.min(2000, Integer.parseInt(request.arguments().get("lines").orElse("80"))));
        } catch (NumberFormatException notANumber) {
            return 80;
        }
    }

    /// A task ended. The agent hears of it in the task's conversation: in the run in progress, if
    /// that works there and still takes messages, or else in a run of its own. Not of a task it
    /// stopped, nor once the session ends.
    private void taskEnded(LampTask task) {
        if (task.state() instanceof LampTask.State.Stopped || stopping) return;
        String tail;
        try {
            tail = tasks.output(task.id(), BackgroundTaskTextUtil.TAIL_IN_NOTICE);
        } catch (IOException unreadable) {
            tail = "";
        }
        String notice = BackgroundTaskTextUtil.notice(task, tail);
        if (steerInto(task.conversation(), notice, Tuple.of(dev.cli.LampFile.class), LampPrompt.WhileWorking.STEER,
                Optional.empty(), noInstructionFor(task)).isPresent()) return;
        LampRun run = new LampRun(numberRun(), new LampRun.Cause.TaskEnded(task.id()), notice, Optional.of(task.conversation()),
                Tuple.of(dev.cli.LampFile.class));
        enqueue(new Pending(run, new Reason.TaskEnded(task), new CompletableFuture<>()));
    }

    /// Answers the agent, which asks through the schedule socket in the sandbox. Every request is
    /// judged by the same rules as the user's, plus the limits on the agent's own jobs; anything
    /// it sends is data, never a command to run.
    ///
    /// The answers are written for the agent to read: a tool shows the `text` of a reply, or its
    /// `error`, as they are.
    Control.Reply answerAgent(Control.Request request) {
        Instant now = machine.now();
        ZoneId zone = machine.zone();
        return switch (request.op()) {
            case "list" -> book.read().map(schedule -> Control.Reply.ok().with("text", listing(schedule, now, zone)))
                    .orElseGet(problems -> Control.Reply.failed(problems.first().whatHappened()));
            case "add" -> {
                String prompt = request.arguments().get("prompt").orElse("");
                Result<Schedule.Changed> added = Schedule.readWhen(present(request, "cron"), present(request, "at"), now, zone)
                        .flatMap(when -> Schedule.readEnd(present(request, "expires"), now, zone)
                        .flatMap(end -> book.update(schedule -> schedule.add(new Schedule.Request(when, prompt, end),
                                LampJobAuthor.AGENT, now, zone, config), Schedule.Changed::schedule)));
                if (!(added instanceof Result.Ok<Schedule.Changed>(Schedule.Changed change, var _)))
                    yield Control.Reply.failed(added.problems().first().whatHappened());
                sink.accept(new LampEvent.JobAdded(change.job().describe(zone, now)));
                look.release();
                yield Control.Reply.ok().with("text", "Added " + change.job().id() + ": " + describe(change.job(), zone)
                        + (config.enabled() ? "" : " The schedule is switched off by the user, so it will not run until they switch it on."));
            }
            case "remove" -> {
                Result<Schedule.Changed> removed = book.update(schedule -> schedule.remove(
                        request.arguments().get("id").orElse(""), LampJobAuthor.AGENT, layout.root()), Schedule.Changed::schedule);
                if (!(removed instanceof Result.Ok<Schedule.Changed>(Schedule.Changed change, var _)))
                    yield Control.Reply.failed(removed.problems().first().whatHappened());
                sink.accept(
                        new LampEvent.JobRemoved(change.job().describe(zone, now), "removed by the agent"));
                yield Control.Reply.ok().with("text", "Removed " + change.job().id() + ".");
            }
            case "history" -> Control.Reply.ok().with("text", history(request.arguments().get("run").orElse("").strip(), zone));
            default -> Control.Reply.failed("unknown request: " + request.op());
        };
    }

    private static Optional<String> present(Control.Request request, String key) {
        return request.arguments().get(key).filter(value -> !value.isBlank());
    }

    private String listing(Schedule schedule, Instant now, ZoneId zone) {
        StringBuilder out = new StringBuilder();
        out.append(!config.enabled() ? "The schedule is switched off by the user: no job runs.\n"
                 : schedule.paused() ? "The user has paused the schedule: no job runs until they resume it.\n" : "");
        out.append("Times are on the clock of ").append(zone.getId()).append("; it is now ").append(TimeNotationUtil.show(now, zone))
           .append(". Your jobs: ").append(schedule.byAgent().size()).append(" of at most ").append(config.maxAgentJobs())
           .append(".\n");
        if (schedule.jobs().isEmpty()) return out.append("There are no jobs.").toString();
        for (ScheduledJob job : schedule.jobs())
            out.append("\n- ").append(job.id()).append(job.author() == LampJobAuthor.AGENT ? " (yours)" : " (the user's; you cannot change it)")
               .append(": ").append(describe(job, zone)).append("\n  Task: ").append(job.prompt().strip().replace("\n", "\n  ")).append('\n');
        return out.toString();
    }

    private static String describe(ScheduledJob job, ZoneId zone) {
        return "runs " + (job.when() instanceof ScheduledJob.When.Once ? "" : "on \"") + job.describeWhen(zone)
                + (job.when() instanceof ScheduledJob.When.Once ? "" : "\"")
                + (!job.enabled() ? ", switched off by the user" : job.next(zone).map(next -> ", next at " + TimeNotationUtil.show(next, zone)).orElse(""))
                + job.expires().map(end -> ", until " + TimeNotationUtil.show(end, zone)).orElse("") + ".";
    }

    /// One run in full, or a list of the recent ones when `run` is empty: those on the current
    /// branch, as in the wake prompt.
    private String history(String run, ZoneId zone) {
        History history = new History(layout);
        Result<Tuple<GitObjectUtil.Commit>> commits = history.commitList();
        if (!(commits instanceof Result.Ok<Tuple<GitObjectUtil.Commit>>(Tuple<GitObjectUtil.Commit> all, var _)))
            return "The lamp's history cannot be read: " + commits.problems().first().whatHappened();
        Tuple<WakePromptUtil.Past> runs = Tuple.of(WakePromptUtil.Past.class);
        for (GitObjectUtil.Commit commit : all) runs = WakePromptUtil.Past.of(commit).map(runs::add).orElse(runs);
        if (run.isEmpty()) {
            if (runs.isEmpty()) return "There have been no runs yet.";
            StringBuilder out = new StringBuilder("The last runs, newest first:\n");
            for (WakePromptUtil.Past past : runs.stream().limit(20).toList())
                out.append("\n- ").append(past.run()).append(", ").append(TimeNotationUtil.show(past.at(), zone)).append(", ")
                   .append(past.job().orElse("asked by the user")).append(": ").append(past.outcome());
            return out.append("\n\nGive a run's name for what it changed and what you said at its end.").toString();
        }
        Optional<WakePromptUtil.Past> found = runs.stream().filter(past -> past.run().equals(run)).findFirst();
        if (found.isEmpty()) return "There is no run called '" + run + "'. Leave the run out to list the recent ones.";
        WakePromptUtil.Past past = found.get();
        WakePromptUtil.Described described = describe(history, past, 100);
        StringBuilder out = new StringBuilder();
        out.append(past.run()).append(", ").append(TimeNotationUtil.show(past.at(), zone)).append(", ")
           .append(past.job().map(job -> "for " + job).orElse("asked by the user")).append(": ").append(past.outcome()).append(".\n");
        out.append(!described.available() ? "\nChanges unavailable: the starting snapshot is no longer retained.\n"
                : described.changes().isEmpty() ? "\nIt changed no files.\n" : "\nIt changed:\n");
        for (History.Change change : described.changes())
            out.append("- ").append(change.path()).append(" (").append(change.kind()).append(")\n");
        if (described.more()) out.append("- and more\n");
        if (!past.answer().isBlank()) out.append("\nWhat you said at its end:\n\n").append(past.answer()).append('\n');
        return out.toString();
    }
}
