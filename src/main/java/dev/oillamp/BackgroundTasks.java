package dev.oillamp;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampTask;
import sprouts.Association;
import sprouts.Tuple;

/// The agent's background tasks: commands it starts with `background_start`, which the session
/// runs in the sandbox, detached from the run that started them, for as long as the session lasts.
///
/// Each task is a process of its own in the sandbox, reached through ssh as pi is. A small shell
/// wrapper there starts the command in a process group of its own, with its output going to
/// `~/.genie/tasks/<id>.log`, and says how it ended with one line, `oillamp-exit <status>`. When
/// the wrapper reads a line, or its input ends, as when the session closes its connection, it
/// stops the command's process group. So the session knows of every task at first hand, and a
/// task never outlives the session.
///
/// The session reports each change of a task with [LampEvent.TaskChanged], and hands a task that
/// ended to `ended`, which decides how the agent hears of it.
final class BackgroundTasks {

    /// How much of a task's log the agent can read at once.
    static final int LARGEST_OUTPUT = 200_000;
    /// How long a stopped task's command has to end before its process group is killed.
    private static final int STOP_GRACE_SECONDS = 5;

    /// A task as the session holds it.
    private sealed interface Held {
        LampTask task();

        /// Its command runs, and `process` is the wrapper that runs it.
        record Running(LampTask task, Machine.Conversation process) implements Held {}
        /// It was asked to stop, and its wrapper has not said yet that it ended.
        record Stopping(LampTask task, Machine.Conversation process) implements Held {}
        /// It ended; what is left is for `background_list` and `background_output`.
        record Ended(LampTask task) implements Held {}
    }

    private final Machine machine;
    private final LampLayout layout;
    private final LampEventSink sink;
    private final Consumer<LampTask> ended;
    /// Guards [#held]: a task is numbered, started and put in under it, so no two get one number.
    private final Object lock = new Object();
    private Association<LampId.Task, Held> held = Association.betweenLinked(LampId.Task.class, Held.class);

    /// @param ended told of each task that ended, once, after [LampEvent.TaskChanged] said so
    BackgroundTasks(Machine machine, LampLayout layout, LampEventSink sink, Consumer<LampTask> ended) {
        this.machine = machine;
        this.layout = layout;
        this.sink = sink;
        this.ended = ended;
    }

    /// Starts `command` in the sandbox, in `directory` or, when that is not there, in
    /// `~/workspace`.
    ///
    /// @param conversation the conversation of the run in progress, where its end is reported
    /// @return the task, running
    LampTask start(String command, String label, String directory, LampId.Conversation.Full conversation,
                   LampId.Run run, LampId.ToolCall toolCall) {
        LampTask task;
        Machine.Conversation process;
        synchronized (lock) {
            task = new LampTask(nextId(), conversation, run, toolCall, command, label, new LampTask.State.Running());
            process = machine.converse(Machine.Command.of(wrapperArgv(task, directory)).labelled(task.id().value()).shieldedFromSignals());
            held = held.put(task.id(), new Held.Running(task, process));
        }
        sink.accept(new LampEvent.TaskChanged(task));
        Thread.ofVirtual().name("oillamp-" + task.id()).start(() -> followUntilEnded(task.id(), process));
        return task;
    }

    /// Asks a running task to stop. It ends as [LampTask.State.Stopped], and the agent is not told.
    ///
    /// @return the task as it is now; empty when there is no such task
    Optional<LampTask> stop(LampId.Task id) {
        Optional<Held> before;
        synchronized (lock) {
            before = held.get(id);
            if (before.orElse(null) instanceof Held.Running running)
                held = held.put(id, new Held.Stopping(running.task(), running.process()));
        }
        if (before.orElse(null) instanceof Held.Running running) askToStop(running.process());
        return before.map(Held::task);
    }

    /// Stops every task that still runs, as the session ends, and waits a little for them.
    void stopAll() {
        Tuple<Held.Running> running = heldNow().values().retainIf(Held.Running.class);
        for (Held.Running task : running) stop(task.task().id());
        for (Held.Running task : running) task.process().close();
    }

    /// Every task of this session, oldest first.
    Tuple<LampTask> all() { return heldNow().values().mapTo(LampTask.class, Held::task); }

    /// The tasks that still run, oldest first.
    Tuple<LampTask> running() { return all().retainIf(LampTask::running); }

    Optional<LampTask> task(LampId.Task id) { return heldNow().get(id).map(Held::task); }

    private Association<LampId.Task, Held> heldNow() {
        synchronized (lock) {
            return held;
        }
    }

    /// The end of a task's log, at most `most` bytes of it.
    String output(LampId.Task id, int most) throws IOException {
        return FilesystemUtil.readEndInAgentHome(layout.agentDir(), logOf(id), most).orElse("");
    }

    // ─── a task's process ──────────────────────────────────────────────────────────────────

    /// Reads what the wrapper says until it ends, then reports how the task ended.
    private void followUntilEnded(LampId.Task id, Machine.Conversation process) {
        Optional<Integer> exitCode = Optional.empty();
        String why = "";
        try {
            while (exitCode.isEmpty()) {
                Optional<String> line = process.receive(Duration.ofMinutes(1));
                if (line.isPresent() && line.get().startsWith("oillamp-exit "))
                    exitCode = parsedExitCode(line.get().substring("oillamp-exit ".length()));
            }
        } catch (EOFException gone) {
            why = process.errorOutput().isBlank() ? "its connection into the sandbox ended" : process.errorOutput().strip();
        } catch (IOException broken) {
            why = ProblemCatalogUtil.reason(broken);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            why = "the session stopped waiting for it";
        }
        process.close();
        LampTask.State state = exitCode.<LampTask.State>map(LampTask.State.Exited::new).orElse(new LampTask.State.Lost(why));
        finish(id, state);
    }

    private void finish(LampId.Task id, LampTask.State state) {
        Optional<LampTask> finished;
        synchronized (lock) {
            finished = held.get(id).map(task -> switch (task) {
                case Held.Stopping stopping -> stopping.task().in(new LampTask.State.Stopped());
                case Held.Running running -> running.task().in(state);
                case Held.Ended done -> done.task();
            });
            if (finished.isPresent()) held = held.put(id, new Held.Ended(finished.get()));
        }
        finished.ifPresent(task -> {
            sink.accept(new LampEvent.TaskChanged(task));
            ended.accept(task);
        });
    }

    private static Optional<Integer> parsedExitCode(String text) {
        try {
            return Optional.of(Integer.parseInt(text.strip()));
        } catch (NumberFormatException notANumber) {
            return Optional.of(-1);
        }
    }

    /// The wrapper reads one line, or the end of its input, as the sign to stop.
    private static void askToStop(Machine.Conversation process) {
        try {
            process.send("stop");
        } catch (IOException alreadyEnded) {
            // Its wrapper has ended: so has the task.
        }
    }

    // ─── names and commands ────────────────────────────────────────────────────────────────

    /// One above the highest task number of this session and of the logs earlier sessions left,
    /// so that a new task never writes into an old task's log.
    private LampId.Task nextId() {
        int highest = 0;
        for (String name : FilesystemUtil.list(layout.genieDir().resolve("tasks")).entries())
            if (name.matches("task-[1-9][0-9]{0,8}\\.log")) highest = Math.max(highest, numberOf(name.replace(".log", "")));
        for (LampTask task : all()) highest = Math.max(highest, numberOf(task.id().value()));
        return new LampId.Task("task-" + (highest + 1));
    }

    private static int numberOf(String id) { return Integer.parseInt(id.substring("task-".length())); }

    private static Path logOf(LampId.Task id) { return Path.of(".genie", "tasks", id.value() + ".log"); }

    /// The ssh command that runs the wrapper in the sandbox, as the session reaches pi.
    private Tuple<String> wrapperArgv(LampTask task, String directory) {
        // `set -m` gives the command a process group of its own, whose id is its pid, so that
        // stopping it stops whatever it started. The watcher reads the wrapper's own input, which
        // a background job would otherwise not get.
        String wrapper = """
                set -m
                mkdir -p ~/.genie/tasks || exit 1
                cd "$2" 2>/dev/null || cd ~/workspace 2>/dev/null || cd ~
                bash -lc "$1" >>"$HOME/.genie/tasks/$3.log" 2>&1 </dev/null &
                task=$!
                exec 3<&0
                ( read -r _ <&3; kill -TERM -"$task" 2>/dev/null; sleep %d; kill -KILL -"$task" 2>/dev/null ) &
                watcher=$!
                wait "$task"
                code=$?
                kill "$watcher" 2>/dev/null
                echo "oillamp-exit $code"
                """.formatted(STOP_GRACE_SECONDS);
        String remote = "bash -c " + quoted(wrapper) + " oillamp-task " + quoted(task.command()) + " "
                + quoted(directory.isBlank() ? "~/workspace" : directory) + " " + quoted(task.id().value());
        return SandboxSshUtil.harnessArgv(layout).removeLast().add(remote);
    }

    /// ssh joins its arguments with spaces and gives them to a shell in the sandbox.
    private static String quoted(String argument) {
        return "'" + argument.replace("'", "'\\''") + "'";
    }
}
