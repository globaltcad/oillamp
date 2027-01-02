package dev.gui.genie;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import dev.gui.AppLog;
import dev.gui.desktop.Desktop;
import dev.gui.model.ChatAttachment;
import dev.gui.model.Conversation;
import dev.gui.model.Conversations;
import dev.gui.model.Genie;
import dev.gui.model.LampWindow;
import dev.gui.model.Lang;
import dev.gui.model.Handout;
import dev.gui.model.History;
import dev.gui.model.Notice;
import dev.gui.model.Settings;
import dev.gui.pi.PiEvent;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.cli.LampAgentProgress;
import dev.cli.LampConversation;
import dev.cli.LampConversationTags;
import dev.cli.LampConversationHead;
import dev.lamp.LampClient;
import dev.cli.CliCommand;
import dev.lamp.LampFailedException;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampPrompt;
import dev.cli.LampRun;
import dev.cli.LampRunOutcome;
import dev.cli.LampWallpaper;

import sprouts.Association;
import sprouts.Guarded;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Keeps one genie alive: lights its lamp, asks its agent through the lamp's session, and passes
/// files.
///
/// The genie's agent is the pi that the lamp's session holds. Everything goes through the Lamp
/// API: a message is sent with [Lamp#prompt], the answer comes back as the session's run events,
/// and the conversations are read from the lamp with [Lamp#conversations], awake or asleep.
///
/// It decides nothing about what the window shows. Everything that happens becomes a change to
/// the genie, `UnaryOperator<Genie>`, handed to `changes`; the app applies it to its state.
///
/// Waking and sleeping take long, so they run one after the other on a thread of the runner's
/// own; the calls return at once. Only a lamp still being lit is put out, or left running, from
/// the caller's thread: see [Lighting].
public final class GenieRunner {

    // ─── types ─────────────────────────────────────────────────────────────────────────────

    /// What a genie's model runs in, such as Ollama on this computer.
    @FunctionalInterface
    public interface ModelService {
        /// Starts it if Genies can and it does not run, and waits until it answers. It returns as
        /// well when it could not be started: the genie's question then fails in the chat, where
        /// the user sees it. Called from any thread but Swing's.
        ///
        /// @param litWith the address of the model service the genie's lamp was lit with, which it
        ///                uses until it is put out, whatever the settings say by then; nothing for
        ///                a lamp that was joined, whose service is not known
        void keepRunning(Optional<String> litWith) throws InterruptedException;
    }

    /// Where the chat is.
    ///
    /// @param here      where the next message goes: the conversation's file, relative to the
    ///                  genie's home, and the entry it continues after; both empty for a new
    ///                  conversation
    /// @param workingIn the conversation the chat is working in, once pi has opened it, so a
    ///                  message sent while the first answer is still being written can join it
    /// @param askedIn   the file of the conversation the chat's runs were asked in, as `here`
    ///                  named it then: empty for a new one; the chat follows them only while it
    ///                  shows that conversation
    private record ChatPlace(Conversations.Here here, Optional<LampId.Conversation.Full> workingIn, String askedIn) {
        static final ChatPlace NEW = new ChatPlace(Conversations.Here.UNKNOWN, Optional.empty(), "");

        ChatPlace withHere(Conversations.Here now) { return new ChatPlace(now, workingIn, askedIn); }
        ChatPlace withWorkingIn(Optional<LampId.Conversation.Full> now) { return new ChatPlace(here, now, askedIn); }
        ChatPlace withAskedIn(String now) { return new ChatPlace(here, workingIn, now); }
        /// Runs are asked where the chat is now.
        ChatPlace askedHere() { return withAskedIn(here.file()); }
    }

    /// The upload of a message's attachments, which belongs to the chat that asked for it.
    private sealed interface Upload {
        record None() implements Upload {}
        /// `message` is the id the message will have, which tells this upload from any other;
        /// `worker` uploads, and `done` completes as the chat's turn ends.
        record Uploading(LampId.Message message, Thread worker, CompletableFuture<Void> done) implements Upload {}

        default boolean isOf(LampId.Message message) {
            return this instanceof Uploading uploading && uploading.message().equals(message);
        }
    }

    /// How far the lighter got with the lamp a waking lights, which takes minutes the first time,
    /// as its sandbox image is built: the user may put the genie to sleep meanwhile, or close
    /// Genies. What they ask is noted in [LampState.Waking#asked], and done to the lamp through
    /// what the lighter handed over, as soon as it did; waking then hears what was asked.
    private sealed interface Lighting {
        /// What was asked of the lamp being lit, before it ran.
        enum Asked { NOTHING, PUT_OUT, LEAVE_RUNNING }

        @SuppressWarnings("unchecked")
        Tuple<CompletableFuture<Void>> NO_ONE_WAITS = Tuple.of((Class<CompletableFuture<Void>>) (Class<?>) CompletableFuture.class);

        /// No lamp is being lit: one is being joined, or the lighter is done.
        record Off() implements Lighting {}
        /// The lighter has not yet handed over the lamp it lights. `waiting` complete once it did,
        /// and what was asked of the lamp by then was done, or once the lighter is done.
        record WaitingForTheLamp(Tuple<CompletableFuture<Void>> waiting) implements Lighting {}
        /// The lighter handed over the lamp, and what was asked of it by then was done. `lamp` is
        /// kept for what is asked later; empty when something was asked before, as that is done
        /// to it already.
        record HandedOver(Optional<LampLighter.Starting> lamp) implements Lighting {}
    }

    /// One waking of the genie: the lamp it lit or joined, from then until that lamp is
    /// forgotten. A lamp's events are heard, and what was sent to it followed, only while its
    /// waking is the runner's: a lamp's last events, such as its session stopping, can arrive
    /// after it went out and the genie woke again, and must not break the genie that lives on.
    private record WakeId(UUID value) {
        static WakeId next() { return new WakeId(UUID.randomUUID()); }
    }

    /// What the chat follows of a lamp's runs, from the lamp's waking until it is forgotten.
    ///
    /// `runsOfThisChat` are the runs the chat did not send but follows as its own: the one in
    /// progress the chat found as it joined the lamp, and a background task's wake-up in the
    /// conversation it shows, each with what completes as it ends. The runs it sends itself it
    /// hears through their observers; other runs, such as a scheduled job's, change only the tree
    /// of conversations. `chatRun` is the run that answers the chat now, if one does. `catchUp` is
    /// the catch-up of a lamp being joined, which can end after the lamp runs.
    private record Following(Association<LampId.Run, CompletableFuture<Void>> runsOfThisChat, ChatRun chatRun, CatchUp catchUp) {
        @SuppressWarnings("unchecked")
        static final Following NOTHING = new Following(
                Association.between(LampId.Run.class, (Class<CompletableFuture<Void>>) (Class<?>) CompletableFuture.class),
                new ChatRun.Idle(), new CatchUp.Over());

        Following withRunOfThisChat(LampId.Run run, CompletableFuture<Void> done) {
            return new Following(runsOfThisChat.put(run, done), chatRun, catchUp);
        }

        Following withoutRunOfThisChat(LampId.Run run) {
            return new Following(runsOfThisChat.remove(run), chatRun, catchUp);
        }

        Following withChatRun(ChatRun now) {
            return new Following(runsOfThisChat, now, catchUp);
        }

        Following withCatchUp(CatchUp now) {
            return new Following(runsOfThisChat, chatRun, now);
        }
    }

    /// What the genie's lamp is doing. Each state with a lamp has the [WakeId] of its waking, and
    /// what the chat follows of it.
    private sealed interface LampState {
        record Asleep() implements LampState {}
        /// Being lit or joined; it does not run yet, but a lamp being joined catches up. `asked` is
        /// what the user asked of a lamp being lit meanwhile, last: the genie is falling asleep, or
        /// left its lamp running, from then on.
        record Waking(Following following, WakeId wake, Lighting.Asked asked, Lighting lighting) implements LampState {
            @Override public Waking withFollowing(Following now) { return new Waking(now, wake, asked, lighting); }
            Waking withAsked(Lighting.Asked now) { return new Waking(following, wake, now, lighting); }
            Waking withLighting(Lighting now) { return new Waking(following, wake, asked, now); }
        }
        /// `litWith` is what the lamp was lit with; empty for a lamp that was joined, whose service
        /// and key Genies cannot know.
        record Awake(LampLighter.Lit lit, Optional<LitWith> litWith, Following following, WakeId wake) implements LampState {}
        /// Being put out, or let go of: what the lamp reports meanwhile is how it ends. Empty for a
        /// lamp put out while it is being lit, before it ran.
        record FallingAsleep(Optional<LampLighter.Lit> lit, Optional<LitWith> litWith, Following following, WakeId wake) implements LampState {}
        /// Left running as the app closes. What it reports after that is for the app that joins
        /// it next; once it is forgotten, its `wake` is one of no lamp's.
        record LeftRunning(WakeId wake) implements LampState {}

        /// The waking this state belongs to; none while asleep.
        default Optional<WakeId> wakeId() {
            return switch (this) {
                case Asleep _ -> Optional.empty();
                case Waking waking -> Optional.of(waking.wake());
                case Awake awake -> Optional.of(awake.wake());
                case FallingAsleep falling -> Optional.of(falling.wake());
                case LeftRunning left -> Optional.of(left.wake());
            };
        }

        /// What the chat follows of the lamp; nothing without one.
        default Following followed() {
            return switch (this) {
                case Waking waking -> waking.following();
                case Awake awake -> awake.following();
                case FallingAsleep falling -> falling.following();
                case Asleep _, LeftRunning _ -> Following.NOTHING;
            };
        }

        default LampState withFollowing(Following now) {
            return switch (this) {
                case Waking waking -> waking.withFollowing(now);
                case Awake awake -> new Awake(awake.lit(), awake.litWith(), now, awake.wake());
                case FallingAsleep falling -> new FallingAsleep(falling.lit(), falling.litWith(), now, falling.wake());
                case Asleep _, LeftRunning _ -> this;
            };
        }

        /// The lamp while it runs: awake, or falling asleep.
        default Optional<LampLighter.Lit> runningLamp() {
            return switch (this) {
                case Awake awake -> Optional.of(awake.lit());
                case FallingAsleep falling -> falling.lit();
                case Asleep _, Waking _, LeftRunning _ -> Optional.empty();
            };
        }

        /// What the lamp was lit with, while it runs; empty for a lamp that was joined.
        default Optional<LitWith> litWithIfKnown() {
            return switch (this) {
                case Awake awake -> awake.litWith();
                case FallingAsleep falling -> falling.litWith();
                case Asleep _, Waking _, LeftRunning _ -> Optional.empty();
            };
        }

        /// Whether the genie is falling asleep, asleep, or left its lamp running.
        default boolean sleeping() {
            return switch (this) {
                case Asleep _, FallingAsleep _, LeftRunning _ -> true;
                case Waking waking -> waking.asked() != Lighting.Asked.NOTHING;
                case Awake _ -> false;
            };
        }

        default boolean leftRunning() {
            return this instanceof LeftRunning || (this instanceof Waking waking && waking.asked() == Lighting.Asked.LEAVE_RUNNING);
        }
    }

    /// The catch-up of a lamp being joined, which ends with the agent's status.
    private sealed interface CatchUp {
        record Over() implements CatchUp {}
        /// `held` are the lamp's events so far, heard once the chat is set up, so that the run in
        /// progress is replayed into it; `rejoinAt` is where the chat goes when the genie is not
        /// answering a question of the user's, and the chat is still at `placeBefore`, where it
        /// was as the lamp was joined.
        record Holding(Conversations.Here rejoinAt, Tuple<LampEvent> held, ChatPlace placeBefore) implements CatchUp {}
    }

    /// The run that answers this chat, if one does.
    private sealed interface ChatRun {
        record Idle() implements ChatRun {}
        /// `run` is the one the stop button stops; `saidSoFar` holds what the agent said so far in
        /// each of its messages being written; `answered` whether one of them ended, even failed.
        record Answering(LampId.Run run, Association<LampId.Message, Tuple<String>> saidSoFar, boolean answered) implements ChatRun {}
    }

    private final class AttachmentSend {
        final Thread worker;
        final LampId.ConversationKey key = new LampId.ConversationKey(UUID.randomUUID().toString());
        final LampId.Message message = new LampId.Message(UUID.randomUUID().toString());

        AttachmentSend(LampLighter.Lit lit, WakeId wake, CompletableFuture<Void> earlier, CompletableFuture<Void> done,
                       String original, String text, Tuple<ChatAttachment.Draft> images) {
            worker = Thread.ofVirtual().name("upload chat attachments").unstarted(() -> {
                String group = null;
                boolean handedOver = false;
                try {
                    earlier.get();
                    keepModelRunning();
                    if (!state.get().upload().isOf(message)) return;
                    var here = chat().here();
                    var conversation = conversationIn(here.file());
                    group = conversation.map(ChatAttachments::group).orElse("key_" + key.value());
                    var uploaded = ChatAttachments.upload(lit, group, message.value(), images);
                    String bucket = group;
                    command(() -> {
                        if (uploadEnded(message)) {
                            if (!lamp().sleeping() && lamp().wakeId().filter(wake::equals).isPresent()) {
                                sendUploaded(lit, wake, here, conversation, key, message, bucket, original, text, uploaded, done);
                                return;
                            }
                            changes.accept(Genie::releaseAttachmentDraft);
                        }
                        forgetUnsentAttachments(bucket, message);
                        done.complete(null);
                    });
                    handedOver = true;
                } catch (InterruptedException cancelled) {
                    // Navigation or ending the session already released the draft.
                } catch (IOException | RuntimeException | ExecutionException failed) {
                    if (group != null) forgetUnsentAttachments(group, message);
                    group = null;
                    try {
                        command(() -> {
                            if (uploadEnded(message))
                                changes.accept(genie -> genie.attachmentSendFailed(new Notice.ChatAttachmentSendFailed(reasonOf(failed))));
                        });
                    } catch (RejectedExecutionException closing) {
                        // Closing the app releases any upload still marked as pending.
                    }
                } finally {
                    if (!handedOver) {
                        if (group != null) forgetUnsentAttachments(group, message);
                        done.complete(null);
                    }
                }
            });
        }
    }

    /// What a lamp was lit with: the model service, the key and the model. The key stays in
    /// memory, as it does in the lamp's engine, and is never shown.
    private record LitWith(String service, String key, String model) {
        @Override public String toString() { return "LitWith[service=" + service + ", model=" + model + "]"; }
    }

    /// A change to the genie's home, with its lamp out, through the history's keeper.
    @FunctionalInterface
    private interface HomeChange {
        void change(LampClient client, Path lamp) throws IOException, InterruptedException, LampFailedException;
    }

    private interface Transfer { void run(LampLighter.Lit lit) throws IOException, InterruptedException; }

    /// What happens to the runner, handled one after the other, in the order it happened, on the
    /// thread of [#inputs].
    private sealed interface Input {
        /// `event` of the session of the lamp of `wake`.
        record LampSaid(WakeId wake, LampEvent event) implements Input {}
        /// `event` of a run the chat sent to the lamp of `wake`, for `hearing`, the run's observer.
        record ChatRunSaid(WakeId wake, LampEvent event, Consumer<LampEvent> hearing) implements Input {}
        /// A turn of the chat ended: `done` completes once what its run said before was heard.
        record TurnEnded(CompletableFuture<Void> done) implements Input {}
        /// The lamp went out: what it said before is heard first, and `done` completes after.
        record WentOut(CompletableFuture<Void> done) implements Input {}
        /// The user sent `text` where the chat is. It may join the run the chat follows, if one ran
        /// as it was sent; otherwise it waits for `earlier`, the chat's turns before.
        record SendMessage(String text, boolean mayJoin, CompletableFuture<Void> earlier, CompletableFuture<Void> done) implements Input {}
        /// A question to hand to the lamp, made once it is handled; empty when there is none to
        /// ask after all. `done` completes as the chat's turn ends.
        record Ask(Supplier<Optional<LampPrompt>> question, CompletableFuture<Void> done) implements Input {}
        /// The genie's conversations are to be read from its lamp again.
        record ReadConversations() implements Input {}
        /// A command of the user's, such as waking the genie or going to a conversation: it runs
        /// once the commands before it ended, one after the other, as `job` may wait a long time,
        /// as lighting a lamp does.
        record Command(Runnable job) implements Input {}
        /// The command that ran ended.
        record CommandEnded() implements Input {}
        /// The user goes to another place in the conversations: `job` runs at once, whatever
        /// command runs, even while the genie wakes.
        record Navigate(Runnable job) implements Input {}
        /// No command is taken any more: `allEnded` completes once those taken have ended.
        record Close(CompletableFuture<Void> allEnded) implements Input {}
        /// The lighter handed over `starting`, the lamp of `wake` it lights.
        record LightingStarted(WakeId wake, LampLighter.Starting starting) implements Input {}
        /// The lighter is done with the lamp of `wake`: `handled` completes once this is handled.
        record LightingEnded(WakeId wake, CompletableFuture<Void> handled) implements Input {}
        /// The user puts the genie to sleep: a lamp still being lit stops starting at once.
        record PutOutWhileLighting() implements Input {}
        /// Genies closes, and leaves the lamp running: a lamp still being lit goes on starting, and
        /// `done` completes once it was told, not once it runs; any other once the commands ended.
        record LeaveRunning(Runnable job, CompletableFuture<Void> done) implements Input {}
        /// The runner closes: nothing is heard after this, and the turns still waiting end.
        record Stop() implements Input {}
    }

    /// What handling an [Input] wants done, once it is handled, in the order it asked.
    private sealed interface Effect {
        /// Applies `change` to the genie the window shows.
        record Show(UnaryOperator<Genie> change) implements Effect {}
        /// Reads the genie's conversations from its lamp again.
        record ReadConversations() implements Effect {}
        /// Looks into the outbox, and announces what is new.
        record LookIntoOutbox() implements Effect {}
        /// Has the genie's model answer, as the agent asks it again in a moment.
        record KeepModelRunning() implements Effect {}
        /// Runs `job`, one of the user's commands, on a thread of its own.
        record RunCommand(Runnable job) implements Effect {}
        /// Stops `lamp`, still being lit, starting; waits until it did on a thread of its own.
        record PutOutStarting(LampLighter.Starting lamp) implements Effect {}
        /// Lets `lamp`, still being lit, go on starting, and run on after the app has closed.
        record LeaveStartingRunning(LampLighter.Starting lamp) implements Effect {}
        /// Completes `done`, once the effects asked for before it are done.
        record Complete(CompletableFuture<Void> done) implements Effect {}
    }

    /// Everything about the genie that changes, as one value: the runner's state, which is only
    /// ever replaced as a whole, under [#state]'s lock.
    ///
    /// @param lamp               what the genie's lamp is doing
    /// @param chat               where the chat is; it stays while the genie sleeps, as the user
    ///                           reads conversations then too
    /// @param chatTurns          what completes once the chat's earlier turns settled: attachment
    ///                           placement waits for them, including the first one whose
    ///                           conversation does not yet have a file
    /// @param upload             the chat's attachment upload, if one runs
    /// @param waitingForTheModel the threads that wait for the model service before they hand over
    ///                           a question; the stop button ends the waiting, and so does putting
    ///                           the lamp out
    /// @param sessionStateSaid   the state and its sentence of the last
    ///                           [LampEvent.SessionStateChanged] logged
    /// @param commands           the user's commands: the one that runs, and those that wait for it
    private record RunnerState(LampState lamp, ChatPlace chat, CompletableFuture<Void> chatTurns, Upload upload,
                               ValueSet<Thread> waitingForTheModel, String sessionStateSaid, Commands commands) {
        static RunnerState initial() {
            return new RunnerState(new LampState.Asleep(), ChatPlace.NEW, CompletableFuture.completedFuture(null),
                    new Upload.None(), ValueSet.of(Thread.class), "", Commands.NONE);
        }

        RunnerState withLamp(LampState now) { return new RunnerState(now, chat, chatTurns, upload, waitingForTheModel, sessionStateSaid, commands); }
        RunnerState withChat(ChatPlace now) { return new RunnerState(lamp, now, chatTurns, upload, waitingForTheModel, sessionStateSaid, commands); }
        RunnerState withChatTurns(CompletableFuture<Void> now) { return new RunnerState(lamp, chat, now, upload, waitingForTheModel, sessionStateSaid, commands); }
        RunnerState withUpload(Upload now) { return new RunnerState(lamp, chat, chatTurns, now, waitingForTheModel, sessionStateSaid, commands); }
        RunnerState withWaitingForTheModel(ValueSet<Thread> now) { return new RunnerState(lamp, chat, chatTurns, upload, now, sessionStateSaid, commands); }
        RunnerState withSessionStateSaid(String now) { return new RunnerState(lamp, chat, chatTurns, upload, waitingForTheModel, now, commands); }
        RunnerState withCommands(Commands now) { return new RunnerState(lamp, chat, chatTurns, upload, waitingForTheModel, sessionStateSaid, now); }
    }

    /// The user's commands, which run one after the other.
    ///
    /// @param running whether one runs now
    /// @param waiting those that wait for it, in the order they came
    /// @param closing what completes once every command taken ended, once the runner closes;
    ///                empty while it takes commands
    private record Commands(boolean running, Tuple<Input.Command> waiting, Optional<CompletableFuture<Void>> closing) {
        static final Commands NONE = new Commands(false, Tuple.of(Input.Command.class), Optional.empty());

        Commands withRunning(boolean now) { return new Commands(now, waiting, closing); }
        Commands withWaiting(Tuple<Input.Command> now) { return new Commands(running, now, closing); }
        Commands withClosing(CompletableFuture<Void> allEnded) { return new Commands(running, waiting, Optional.of(allEnded)); }
    }

    // ─── state ─────────────────────────────────────────────────────────────────────────────

    private static final Logger LOG = LoggerFactory.getLogger(GenieRunner.class);
    private static final LampConversationTags A_CHAT_IN_GENIES = LampConversationTags.none()
        .with(LampConversationTags.SOURCE, LampConversationTags.SOURCE_CHAT).with(LampConversationTags.CLIENT, "genies");

    private final Path directory;
    /// Whether someone made the lamp elsewhere, with `oillamp at`, not Genies. See the constructor.
    private final boolean fromElsewhere;
    private final LampLighter lighter;
    private final Consumer<UnaryOperator<Genie>> changes;
    /// See the constructor.
    private final ModelService modelService;
    private final ScheduleKeeper schedule;
    private final HistoryKeeper history;
    private final HostAccessKeeper hostAccess;


    /// What happened and was not handled yet; see [Input].
    private final BlockingQueue<Input> inputs = new LinkedBlockingQueue<>();
    private final Thread inputThread;
    /// Whether [#close] was called: no command is taken after that.
    private volatile boolean closed;
    /// What handling the current input asked for so far; only touched on [#inputThread].
    private Tuple<Effect> emitted = Tuple.of(Effect.class);

    /// Changed only by functions of the state before, each run once under its lock. Waiting and
    /// uploading never hold up a command.
    private final Guarded<RunnerState> state = Guarded.of(RunnerState.class, RunnerState.initial());

    public GenieRunner(Path directory, LampLighter lighter, Consumer<UnaryOperator<Genie>> changes) {
        this(directory, false, lighter, changes, _ -> { });
    }

    /// @param fromElsewhere whether someone made the lamp elsewhere, with `oillamp at`: Genies
    ///                      joins it when it is lit, and lights it as it is when it is not
    /// @param modelService  what the genie's model runs in
    public GenieRunner(Path directory, boolean fromElsewhere, LampLighter lighter, Consumer<UnaryOperator<Genie>> changes, ModelService modelService) {
        this.directory = directory;
        this.fromElsewhere = fromElsewhere;
        this.lighter = lighter;
        this.changes = changes;
        this.modelService = modelService;
        this.schedule = new ScheduleKeeper(directory, lighter.client(), changes);
        this.history = new HistoryKeeper(directory, lighter.client(), changes);
        this.hostAccess = new HostAccessKeeper(directory, lighter.client(), lighter.mcpTokens(), changes);
        this.inputThread = Thread.ofVirtual().name("genie inputs").start(this::handleInputs);
    }

    /// The genie's schedule, which can be read and changed awake or asleep.
    public ScheduleKeeper schedule() { return schedule; }

    /// The genie's history, which can be read and saved to awake or asleep.
    public HistoryKeeper history() { return history; }

    /// The genie's host access, which can be read awake or asleep, and changed asleep.
    public HostAccessKeeper hostAccess() { return hostAccess; }

    /// The genie's lamp directory.
    public Path directory() { return directory; }

    // ─── handling what happens ─────────────────────────────────────────────────────────────

    private void handleInputs() {
        while (true) {
            Input input;
            try {
                input = inputs.take();
            } catch (InterruptedException interrupted) {
                return;
            }
            if (input instanceof Input.Stop) {
                // Nothing is asked any more; the turns still waiting end.
                for (Input left : inputs) {
                    if (left instanceof Input.Ask ask) ask.done().complete(null);
                    if (left instanceof Input.SendMessage send) send.done().complete(null);
                }
                return;
            }
            try {
                handle(input);
            } catch (RuntimeException failed) {
                LOG.warn("Could not handle {}", input, failed);
            }
        }
    }

    private void handle(Input input) {
        emitted = Tuple.of(Effect.class);
        try {
            handleNow(input);
        } finally {
            Tuple<Effect> effects = emitted;
            emitted = Tuple.of(Effect.class);
            effects.forEach(this::run);
        }
    }

    private void handleNow(Input input) {
        switch (input) {
            case Input.LampSaid said when isStillHeard(said.wake()) -> {
                logged(said.event());
                onLampEvent(said.event());
            }
            case Input.ChatRunSaid said when isStillHeard(said.wake()) -> said.hearing().accept(said.event());
            case Input.LampSaid _, Input.ChatRunSaid _ -> { }
            case Input.TurnEnded ended -> ended.done().complete(null);
            case Input.WentOut out -> {
                lampWentOut();
                out.done().complete(null);
            }
            case Input.SendMessage send -> {
                Optional<LampPrompt> joining = send.mayJoin() ? joiningTheRun(send.text()) : Optional.empty();
                if (joining.isPresent()) {
                    sendQuestion(() -> joining, send.done());
                    return;
                }
                // After the entry the chat shows, in the conversation it shows, once the earlier turn ended.
                var _ = send.earlier().whenComplete((_, _) -> inputs.add(new Input.Ask(() -> {
                    Conversations.Here here = chat().here();
                    return Optional.of(questionAt(here, conversationIn(here.file()), send.text()));
                }, send.done())));
            }
            case Input.Ask ask -> sendQuestion(ask.question(), ask.done());
            case Input.ReadConversations _ -> emit(new Effect.ReadConversations());
            case Input.Command command -> {
                Commands commands = state.get().commands();
                if (commands.closing().isPresent()) return;
                if (commands.running()) changeCommands(it -> it.withWaiting(it.waiting().add(command)));
                else {
                    changeCommands(it -> it.withRunning(true));
                    emit(new Effect.RunCommand(command.job()));
                }
            }
            case Input.CommandEnded _ -> startNextCommand();
            case Input.Navigate navigate -> navigate.job().run();
            case Input.LightingStarted started -> lightingStarted(started.wake(), started.starting());
            case Input.LightingEnded ended -> {
                lightingEnded(ended.wake());
                emit(new Effect.Complete(ended.handled()));
            }
            case Input.PutOutWhileLighting _ -> {
                // Falling asleep before the lamp is told, so that what it reports as it stops
                // starting is heard as such.
                var _ = askWhileLighting(Lighting.Asked.PUT_OUT, () -> emitShow(Genie::fallingAsleep));
            }
            case Input.LeaveRunning leave -> {
                if (askWhileLighting(Lighting.Asked.LEAVE_RUNNING, () -> { })) {
                    // Told at once if the lighter handed it over already; otherwise as it does.
                    if (lamp() instanceof LampState.Waking waking && waking.lighting() instanceof Lighting.WaitingForTheLamp waiting)
                        changeWaking(it -> it.withLighting(new Lighting.WaitingForTheLamp(waiting.waiting().add(leave.done()))));
                    else emit(new Effect.Complete(leave.done()));
                    handleNow(new Input.Close(new CompletableFuture<>()));
                } else {
                    handleNow(new Input.Command(leave.job()));
                    handleNow(new Input.Close(leave.done()));
                }
            }
            case Input.Close close -> {
                changeCommands(it -> it.withClosing(close.allEnded()));
                if (!state.get().commands().running()) startNextCommand();
            }
            case Input.Stop _ -> { }
        }
    }

    /// Asks for `effect`, done once the input being handled is.
    private void emit(Effect effect) {
        if (Thread.currentThread() != inputThread) throw new IllegalStateException("effects are emitted only while an input is handled");
        emitted = emitted.add(effect);
    }

    private void emitShow(UnaryOperator<Genie> change) { emit(new Effect.Show(change)); }

    private void emitProblem(Notice problem) { emitShow(genie -> genie.withTranscript(genie.transcript().problem(problem))); }

    private void run(Effect effect) {
        switch (effect) {
            case Effect.Show show -> changes.accept(show.change());
            case Effect.ReadConversations _ -> {
                Tuple<Conversation> read = Tuple.of(Conversation.class, Lamp.conversations(directory).stream()
                        .map(LampApiConversionUtil::conversation).toList());
                changes.accept(genie -> genie.withConversations(genie.conversations().withAll(read)));
            }
            case Effect.LookIntoOutbox _ -> checkOutbox();
            case Effect.PutOutStarting put -> Thread.ofVirtual().name("put out a lamp being lit").start(put.lamp()::putOut);
            case Effect.LeaveStartingRunning leave -> leave.lamp().leaveRunning();
            case Effect.Complete complete -> complete.done().complete(null);
            case Effect.RunCommand command -> Thread.ofVirtual().name("genie").start(() -> {
                try {
                    command.job().run();
                } catch (RuntimeException failed) {
                    LOG.warn("A command failed", failed);
                } finally {
                    inputs.add(new Input.CommandEnded());
                }
            });
            case Effect.KeepModelRunning _ -> Thread.ofVirtual().name("keep model running").start(() -> {
                try {
                    keepModelRunning();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
        }
    }

    private void lampWentOut() {
        history.wentOut();
        hostAccess.wentOut();
    }

    private void changeCommands(UnaryOperator<Commands> change) { state.update(now -> now.withCommands(change.apply(now.commands()))); }

    /// Runs the command that waited longest, if one does. Once the runner closes and none is left,
    /// every command taken ended: nothing is handled any more.
    private void startNextCommand() {
        Commands commands = state.get().commands();
        if (!commands.waiting().isEmpty()) {
            Input.Command next = commands.waiting().first();
            changeCommands(it -> it.withRunning(true).withWaiting(it.waiting().removeFirst()));
            emit(new Effect.RunCommand(next.job()));
            return;
        }
        changeCommands(it -> it.withRunning(false));
        if (commands.closing().isPresent()) {
            commands.closing().get().complete(null);
            inputs.add(new Input.Stop());
        }
    }

    /// Takes `job` as a command of the user's; see [Input.Command].
    ///
    /// @throws RejectedExecutionException once the runner closed
    private void command(Runnable job) {
        if (state.get().commands().closing().isPresent() || closed) throw new RejectedExecutionException("the genie's runner closed");
        inputs.add(new Input.Command(job));
    }

    /// Has `job` go to another place in the conversations; see [Input.Navigate].
    private void navigate(Runnable job) {
        if (!closed) inputs.add(new Input.Navigate(job));
    }

    /// Takes no command any more.
    ///
    /// @return what completes once every command taken ended
    private CompletableFuture<Void> close() {
        closed = true;
        var allEnded = new CompletableFuture<Void>();
        inputs.add(new Input.Close(allEnded));
        return allEnded;
    }

    /// Whether what the lamp of `wake` said, which it said while the runner followed it, is still
    /// heard: not once the genie woke again, with another lamp.
    private boolean isStillHeard(WakeId wake) {
        return lamp().wakeId().map(wake::equals).orElse(true);
    }

    // ─── reading and changing the state ────────────────────────────────────────────────────

    private ChatPlace chat() { return state.get().chat(); }

    private void changeChat(UnaryOperator<ChatPlace> change) { state.update(now -> now.withChat(change.apply(now.chat()))); }

    /// Ends the upload of `message`'s attachments, if it is still the chat's.
    ///
    /// @return whether it was
    private boolean uploadEnded(LampId.Message message) {
        return state.getAndUpdate(now -> now.upload().isOf(message) ? now.withUpload(new Upload.None()) : now).upload().isOf(message);
    }

    private LampState lamp() { return state.get().lamp(); }

    /// Changes what the lamp is doing with `change`, and gives what it did before.
    private LampState changeLamp(UnaryOperator<LampState> change) {
        return state.getAndUpdate(now -> now.withLamp(change.apply(now.lamp()))).lamp();
    }

    /// Changes what the lamp is doing with `change` while the genie is waking, and gives what it did before.
    private LampState changeWaking(UnaryOperator<LampState.Waking> change) {
        return changeLamp(state -> state instanceof LampState.Waking waking ? change.apply(waking) : state);
    }

    /// Changes what the chat follows of the lamp, if there is one, and gives what it followed before.
    private Following changeFollowing(UnaryOperator<Following> change) {
        return changeLamp(state -> state.withFollowing(change.apply(state.followed()))).followed();
    }

    /// Whether what the lamp of `wake` reports is still for the chat: the runner follows that lamp,
    /// and did not leave it running for the app that joins it next.
    private boolean chatHears(WakeId wake) {
        LampState state = lamp();
        return state.wakeId().filter(wake::equals).isPresent() && !state.leftRunning();
    }

    /// The lamp that was being lit or joined runs now. One whose session stopped meanwhile is
    /// falling asleep with it.
    private void lampRuns(LampLighter.Lit lit, Optional<LitWith> litWith) {
        changeLamp(state -> switch (state) {
            case LampState.Waking waking -> new LampState.Awake(lit, litWith, waking.following(), waking.wake());
            case LampState.LeftRunning _ -> state;
            case LampState.FallingAsleep falling -> new LampState.FallingAsleep(Optional.of(lit), litWith, falling.following(), falling.wake());
            case LampState.Asleep _, LampState.Awake _ -> new LampState.FallingAsleep(Optional.of(lit), litWith, Following.NOTHING, WakeId.next());
        });
    }

    // ─── waking ────────────────────────────────────────────────────────────────────────────

    /// Lights the lamp, and shows the genie's most recent conversation.
    ///
    /// @param key       the model key, from the settings or the environment; the lamp's engine keeps it
    /// @param wallpaper the sandbox desktop's wallpaper, if the lamp is new
    public void wake(String name, Settings settings, String key, LampWallpaper wallpaper) {
        wake(name, new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL), settings, key, wallpaper, "", "");
    }

    /// Wakes the genie in one of its conversations.
    ///
    /// @param conversation the conversation's file relative to the genie's home, or empty for
    ///                     its most recent one
    /// @param leaf         the entry to continue after, or empty for where the conversation stands
    public void wake(
        final String name,
        final Lang lang,
        final Settings settings,
        final String key,
        final LampWallpaper wallpaper,
        final String conversation,
        final String leaf
    ) {
        command(() -> {
            if (lamp().runningLamp().isPresent()) return;
            // Lit already, by someone else, or by a Genies that left it running, it is joined:
            // lighting it again would find it taken.
            if (lighter.isLit(directory)) {
                join(conversation, leaf);
                tell(name, lang);
                return;
            }
            var wake = WakeId.next();
            ChatPlace placeBefore = chat();
            changeLamp(_ -> new LampState.Waking(Following.NOTHING, wake, Lighting.Asked.NOTHING, new Lighting.WaitingForTheLamp(Lighting.NO_ONE_WAITS)));
            changes.accept(Genie::waking);
            Consumer<LampLighter.Starting> handedOver = starting -> inputs.add(new Input.LightingStarted(wake, starting));
            try {
                LampLighter.Lit lit;
                try {
                    lit = fromElsewhere
                        ? lighter.lightAsItIs(
                                directory, settings, key,
                                what -> changes.accept(genie -> genie.lampSays(what)), heardFromThisLamp(wake),
                                handedOver
                            )
                        : lighter.light(
                                directory, name, lang, settings, key, wallpaper,
                                what -> changes.accept(genie -> genie.lampSays(what)), heardFromThisLamp(wake),
                                handedOver
                            );
                } finally {
                    // What was asked of the lamp while it was lit is known once this is handled.
                    var handled = new CompletableFuture<Void>();
                    inputs.add(new Input.LightingEnded(wake, handled));
                    handled.join();
                }
                // Asked for before the lamp ran, and done to it now that it does.
                switch (lamp() instanceof LampState.Waking waking ? waking.asked() : Lighting.Asked.NOTHING) {
                    case PUT_OUT -> {
                        forgetLamp(Optional.of(lit), LampLighter.Lit::close);
                        changes.accept(Genie::asleep);
                        return;
                    }
                    case LEAVE_RUNNING -> {
                        forgetLamp(Optional.of(lit), LampLighter.Lit::leaveRunning);
                        return;
                    }
                    case NOTHING -> lampRuns(lit, Optional.of(new LitWith(settings.service().strip(), key, settings.model().strip())));
                }
                changes.accept(genie -> genie.lampSays(new Genie.Activity.WakingTheGenie()));
                GenieFileTransferUtil.makeDirectories(lit);
                // The user may have gone to another conversation while the lamp was lit; they stay there.
                if (chat().equals(placeBefore)) showConversation(fileOrMostRecent(conversation), leaf);
                var files = GenieFileTransferUtil.list(lit);
                changes.accept(genie -> genie.withHandouts(files).awake());
                reloadConversations();
            } catch (IOException | RuntimeException failed) {
                var asked = lamp() instanceof LampState.Waking waking ? waking.asked() : Lighting.Asked.NOTHING;
                forgetLamp(lamp().runningLamp(), LampLighter.Lit::close);
                // A lamp put out while it was lit did not start, as the user asked.
                if (asked == Lighting.Asked.NOTHING) changes.accept(genie -> genie.broken(why(failed)));
                else changes.accept(Genie::asleep);
            } catch (InterruptedException interrupted) {
                forgetLamp(lamp().runningLamp(), LampLighter.Lit::close);
                changes.accept(Genie::asleep);
                Thread.currentThread().interrupt();
            }
        });
    }

    /// The lighter handed over the lamp of `wake` it lights. What the user asked of it already is
    /// done to it now; otherwise it is kept for what they may ask until it runs.
    private void lightingStarted(WakeId wake, LampLighter.Starting starting) {
        if (!(lamp() instanceof LampState.Waking waking) || !waking.wake().equals(wake)
            || !(waking.lighting() instanceof Lighting.WaitingForTheLamp waiting)) return;
        switch (waking.asked()) {
            case PUT_OUT -> emit(new Effect.PutOutStarting(starting));
            case LEAVE_RUNNING -> emit(new Effect.LeaveStartingRunning(starting));
            case NOTHING -> { }
        }
        var kept = waking.asked() == Lighting.Asked.NOTHING ? Optional.of(starting) : Optional.<LampLighter.Starting>empty();
        changeWaking(it -> it.withLighting(new Lighting.HandedOver(kept)));
        waiting.waiting().forEach(done -> emit(new Effect.Complete(done)));
    }

    private void lightingEnded(WakeId wake) {
        if (!(lamp() instanceof LampState.Waking waking) || !waking.wake().equals(wake)) return;
        changeWaking(it -> it.withLighting(new Lighting.Off()));
        if (waking.lighting() instanceof Lighting.WaitingForTheLamp waiting) waiting.waiting().forEach(done -> emit(new Effect.Complete(done)));
    }

    /// Asks the lamp being lit, if one is, to be put out or left running: runs `first`, then does
    /// it to the lamp at once, if the lighter handed it over already, otherwise as it does.
    /// Waking then ends with the lamp out, or left running.
    ///
    /// @return whether a lamp was being lit
    private boolean askWhileLighting(Lighting.Asked asked, Runnable first) {
        if (!(lamp() instanceof LampState.Waking waking) || waking.lighting() instanceof Lighting.Off) return false;
        changeWaking(it -> it.withAsked(asked));
        first.run();
        if (waking.lighting() instanceof Lighting.HandedOver(Optional<LampLighter.Starting> handed) && handed.isPresent())
            emit(asked == Lighting.Asked.LEAVE_RUNNING ? new Effect.LeaveStartingRunning(handed.get()) : new Effect.PutOutStarting(handed.get()));
        return true;
    }

    /// Sends the user's message, to where the chat is. While the genie works in the conversation
    /// the chat shows, the message joins that run ([LampPrompt.WhileWorking#STEER]), in that
    /// conversation by its id. Otherwise, while the genie still works on another run, it waits its
    /// turn: where the chat is, it knows only once that run has ended. Placed before, the message
    /// would go after what the chat showed when it was sent, and so start a branch, or a new
    /// conversation, of its own, beside the run. Finding where the chat is reads files, so it
    /// happens on the conversation reader's thread, not the caller's.
    public void sendMessage(String text) {
        var done = new CompletableFuture<Void>();
        var earlier = trackChatTurn(done);
        // While the genie works in the conversation the chat shows, the message joins that run, at
        // the agent's next tool boundary. Whether it does is decided where the prompt is made: the
        // run may have ended meanwhile, and the message then waits its turn, as without a run.
        boolean mayJoin = !earlier.isDone() && lamp().followed().chatRun() instanceof ChatRun.Answering;
        inputs.add(new Input.SendMessage(text, mayJoin, earlier, done));
    }

    /// A message that joins the run the genie works on in the conversation the chat shows; empty
    /// when it works on none there now, or pi has not yet said which conversation it is in.
    private Optional<LampPrompt> joiningTheRun(String text) {
        ChatPlace place = chat();
        Optional<LampId.Conversation.Full> working = place.workingIn();
        if (!(lamp().followed().chatRun() instanceof ChatRun.Answering) || working.isEmpty()) return Optional.empty();
        Conversations.Here here = place.here();
        boolean shownHere = here.file().isEmpty()
                || conversationIn(here.file()).map(it -> it.id().equals(working.get())).orElse(false);
        if (!shownHere) return Optional.empty();
        return Optional.of(LampPrompt.in(working.get(), text).withWhileWorking(LampPrompt.WhileWorking.STEER));
    }

    private CompletableFuture<Void> trackChatTurn(CompletableFuture<Void> done) {
        return state.getAndUpdate(now -> now.withChatTurns(now.chatTurns().isDone() ? done : CompletableFuture.allOf(now.chatTurns(), done))).chatTurns();
    }

    /// An upload still belongs to the chat that requested it. Leaving that chat cancels the
    /// unsent transfer, and the user can send the intact draft again where they choose.
    public void sendWithAttachments(String original, String text, Tuple<ChatAttachment.Draft> images) {
        var done = new CompletableFuture<Void>();
        var earlier = trackChatTurn(done);
        command(() -> {
            if (!(lamp() instanceof LampState.Awake awake)) {
                changes.accept(genie -> genie.attachmentSendFailed(new Notice.AsleepWakeItFirst()));
                done.complete(null);
                return;
            }
            var send = new AttachmentSend(awake.lit(), awake.wake(), earlier, done, original, text, images);
            state.update(now -> now.withUpload(new Upload.Uploading(send.message, send.worker, done)));
            send.worker.start();
        });
    }

    private void cancelAttachmentUpload() {
        if (!(state.getAndUpdate(now -> now.withUpload(new Upload.None())).upload() instanceof Upload.Uploading send)) return;
        send.worker().interrupt();
        send.done().complete(null);
        changes.accept(Genie::releaseAttachmentDraft);
    }

    private void sendUploaded(LampLighter.Lit lit, WakeId wake, Conversations.Here here, Optional<LampConversation> conversation,
                              LampId.ConversationKey key, LampId.Message message, String group, String original,
                              String text, Tuple<ChatAttachment> uploaded, CompletableFuture<Void> done) {
        boolean submitting = false;
        boolean following = false;
        try {
            LampPrompt question = questionAt(here, conversation, text).withMessageId(message);
            if (conversation.isEmpty()) question = question.withConversationKey(key);
            String paths = uploaded.stream()
                .map(file -> "/home/agent/inbox/conversations/" + group + "/" + message.value() + "/" + file.name())
                .collect(java.util.stream.Collectors.joining("\n"));
            question = question.withContext("Files the user attached to this message (paths in the sandbox)", paths);
            changeChat(place -> place.withAskedIn(here.file()));
            // The prompt can report events before returning its handle. Queue the bubble before
            // any of those events, regardless of which thread announces it first.
            var accepted = new Runnable() {
                private boolean announced;
                private boolean delivered;

                @Override public synchronized void run() {
                    if (announced) return;
                    changes.accept(genie -> genie.sendingWithAttachments(text, message.value(), uploaded));
                    announced = true;
                }

                void delivered() {
                    if (delivered) return;
                    delivered = true;
                    changes.accept(genie -> genie.clearSentDraft(original));
                }

                void hear(LampEvent event) {
                    run();
                    if (event instanceof LampEvent.RunProgress progress
                        && progress.progress() instanceof LampAgentProgress.MessageToAgent given
                        && message.equals(given.messageId())) delivered();
                    if (event instanceof LampEvent.RunFinished finished && !delivered) {
                        // A run can be accepted and then fail before pi is given the question.
                        // If we missed the delivery event, look for this exact message, not its text.
                        if (finished.outcome() != LampRunOutcome.FINISHED
                            && finished.conversation().flatMap(id -> Lamp.conversation(directory, id))
                                .flatMap(it -> it.entry(message)).isEmpty()
                            && conversationHolding(conversation, key, message).isEmpty()) {
                            forgetUnsentAttachments(group, message);
                            Notice notice = finished.answer().isBlank() ? new Notice.NotDelivered()
                                : new Notice.ChatAttachmentSendFailed(finished.answer());
                            changes.accept(genie -> genie.unsentAttachments(message.value(), notice));
                            changeFollowing(following -> following.withChatRun(new ChatRun.Idle()));
                            reloadConversations();
                            return;
                        }
                        delivered();
                    }
                    heardOfThisChatsRun(event);
                }
            };
            submitting = true;
            var handle = lit.prompt(question, event -> {
                if (chatHears(wake)) inputs.add(new Input.ChatRunSaid(wake, event, accepted::hear));
            });
            if (chatHears(wake)) accepted.run();
            handle.completion().whenComplete((_, _) -> inputs.add(new Input.TurnEnded(done)));
            following = true;
        } catch (LampFailedException | IllegalStateException | IllegalArgumentException rejected) {
            forgetUnsentAttachments(group, message);
            changes.accept(genie -> genie.attachmentSendFailed(new Notice.ChatAttachmentSendFailed(reasonOf(rejected))));
        } catch (IOException | InterruptedException failed) {
            if (!submitting) forgetUnsentAttachments(group, message);
            // Once submitted, a connection failure is inconclusive. Check for the exact
            // message before returning the draft; never delete files on this failure alone.
            var delivered = conversationHolding(conversation, key, message);
            if (delivered.isPresent()) {
                LOG.debug("Submission of attachment message {} reported an error, but the message was saved", message, failed);
                var found = delivered.get();
                var history = LampApiConversionUtil.history(directory, found, found.leaf().map(LampId.Message::value).orElse(""));
                changeChat(place -> place.withHere(new Conversations.Here(found.file(), history.leaf())));
                changes.accept(genie -> genie.clearSentDraft(original).shows(found.file(), history));
                reloadConversations();
            } else {
                changes.accept(genie -> genie.attachmentSendFailed(new Notice.ChatAttachmentSendFailed(reasonOf(failed))));
            }
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            if (!following) done.complete(null);
        }
    }

    private Optional<LampConversation> conversationHolding(Optional<LampConversation> conversation, LampId.ConversationKey key,
                                                             LampId.Message message) {
        var stored = conversation.isPresent() ? Lamp.conversation(directory, conversation.get().id())
            : Lamp.conversationWithKey(directory, key);
        return stored.filter(it -> it.entry(message).isPresent());
    }

    private void forgetUnsentAttachments(String group, LampId.Message message) {
        try {
            ChatAttachments.removeMessage(directory, group, message.value());
        } catch (IOException failed) {
            LOG.warn("Could not remove files of an unsent message", failed);
        }
    }

    /// Stops the run that answers this chat. What the genie did until then stays, and is saved.
    /// A question that still waits for the model service is not asked any more.
    public void stopAnswering() {
        stopWaitingForTheModel();
        if (lamp().followed().chatRun() instanceof ChatRun.Answering answering) stopRun(answering.run());
    }

    /// Has the genie's model answer, as [ModelService#keepRunning] does. A lamp from elsewhere that
    /// Genies did not light answers with the service its own configuration names, which is not
    /// Genies' to start.
    private void keepModelRunning() throws InterruptedException {
        Optional<LitWith> was = lamp().litWithIfKnown();
        if (!fromElsewhere || was.isPresent()) modelService.keepRunning(was.map(LitWith::service));
    }

    /// [#keepModelRunning], unless it is given up by [#stopWaitingForTheModel].
    ///
    /// @return whether the question that waits for it may still be asked
    private boolean modelRunsBeforeStop() {
        Thread waiting = Thread.currentThread();
        state.update(now -> now.withWaitingForTheModel(now.waitingForTheModel().add(waiting)));
        try {
            keepModelRunning();
        } catch (InterruptedException stopped) {
            state.update(now -> now.withWaitingForTheModel(now.waitingForTheModel().remove(waiting)));
            return false;
        }
        // Whoever takes the thread out first decides, so it is never interrupted later on.
        return state.getAndUpdate(now -> now.withWaitingForTheModel(now.waitingForTheModel().remove(waiting))).waitingForTheModel().contains(waiting);
    }

    private void stopWaitingForTheModel() {
        state.getAndUpdate(now -> now.withWaitingForTheModel(now.waitingForTheModel().clear())).waitingForTheModel().forEach(Thread::interrupt);
    }

    /// Stops `run`, such as a job's. What the genie did until then stays, and is saved.
    public void stopRun(String run) {
        stopRun(new LampId.Run(run));
    }

    private void stopRun(LampId.Run run) {
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        if (lit.isEmpty()) return;
        Thread.ofVirtual().name("stop").start(() -> {
            try {
                lit.get().cancel(run);
            } catch (IOException | LampFailedException failed) {
                showProblem(new Notice.CouldNotBeStopped(reasonOf(failed)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// The user allows or refuses a request the genie's lamp asked them about, named by the id the
    /// lamp gave the question.
    public void decidePermission(String question, boolean allowed) {
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        changes.accept(genie -> genie.withNotifications(genie.notifications().decided(question, allowed)));
        if (lit.isEmpty()) return;
        Thread.ofVirtual().name("permission").start(() -> {
            try {
                lit.get().decidePermission(new LampId.Question(question), allowed);
            } catch (IOException | LampFailedException failed) {
                showProblem(new Notice.DecisionDidNotReachTheLamp(reasonOf(failed)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Has the genie's lamp open `window` onto its sandbox, on the user's desktop. Where it did
    /// not, `whenNot` hears why, as oillamp said it, from a thread of this runner's.
    public void open(LampWindow window, Consumer<String> whenNot) {
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        if (lit.isEmpty()) return;
        Thread.ofVirtual().name("open " + window).start(() -> {
            try {
                lit.get().open(window);
            } catch (IOException | LampFailedException failed) {
                whenNot.accept(reasonOf(failed));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ─── its conversations ─────────────────────────────────────────────────────────────────

    /// Shows a conversation, from its start to the entry `leaf`. The next message continues from
    /// there. Works while the genie sleeps, while it wakes, and while it answers in another
    /// conversation; a genie that wakes then stays where the user went.
    ///
    /// @param conversation its file relative to the genie's home
    /// @param leaf         the entry to continue after, or empty for where the conversation stands
    public void goToConversation(String conversation, String leaf) {
        navigate(() -> {
            cancelAttachmentUpload();
            showConversation(conversation, leaf);
        });
    }

    /// Shows the conversation pi knows by `id`, where it stands, such as the one a job's run had.
    public void openConversation(String id) {
        navigate(() -> Lamp.conversation(directory, new LampId.Conversation.Full(id)).ifPresentOrElse(conversation -> {
            cancelAttachmentUpload();
            showConversation(conversation.file(), "");
        }, () -> showProblem(new Notice.ConversationGone())));
    }

    /// Starts a new conversation: the chat empties, and the next message begins it. The others stay.
    public void startAfresh() {
        navigate(() -> {
            cancelAttachmentUpload();
            showConversation("", "");
        });
    }

    /// Asks `text` instead of the user's question `id`. The question and what followed it stay
    /// in the conversation, as a branch of their own.
    public void askInstead(String id, String text) {
        var done = new CompletableFuture<Void>();
        // Later messages wait for this one. It waits for none: it names the question it replaces,
        // so it does not depend on where the chat is once an earlier run ends.
        var _ = trackChatTurn(done);
        inputs.add(new Input.Ask(() -> {
            var head = conversationIn(chat().here().file()).flatMap(conversation -> LampApiConversionUtil.entryNamed(conversation, id)
                .flatMap(question -> Lamp.conversationHead(directory, conversation.id(), question.id())));
            if (head.isEmpty()) showProblem(new Notice.QuestionsConversationGone());
            return head.map(it -> LampPrompt.insteadOf(it, text));
        }, done));
    }

    /// Deletes a conversation for good. Deleting the one the chat shows starts a new one.
    ///
    /// @param conversation its file relative to the genie's home
    public void forgetConversation(String conversation) {
        command(() -> {
            try {
                Optional<LampConversation> doomed = conversationIn(conversation);
                if (doomed.isEmpty()) showProblem(new Notice.ConversationGone());
                else {
                    boolean shown = chat().here().file().equals(conversation);
                    if (shown) cancelAttachmentUpload();
                    Lamp.deleteConversation(directory, doomed.get().id());
                    if (shown) showConversation("", "");
                    try {
                        ChatAttachments.removeConversation(directory, doomed.get());
                    } catch (IOException failed) {
                        showProblem(new Notice.ChatAttachmentCleanupFailed(reasonOf(failed)));
                    }
                }
            } catch (IOException failed) {
                showProblem(new Notice.ConversationNotDeleted(reasonOf(failed)));
            }
            reloadConversations();
        });
    }

    /// Reads the genie's conversations from its lamp again, awake or asleep.
    public void reloadConversations() {
        inputs.add(new Input.ReadConversations());
    }

    /// Makes the chat show `file` up to `leaf`, and the next message go there. Empty `file` for a
    /// new conversation.
    private void showConversation(String file, String leaf) {
        Optional<LampConversation> conversation = conversationIn(file);
        if (conversation.isEmpty()) {
            changeChat(place -> place.withHere(Conversations.Here.UNKNOWN).withWorkingIn(Optional.empty()));
            changes.accept(genie -> genie.shows("", new PiEvent.History(Tuple.of(PiEvent.History.Line.class), "")));
            return;
        }
        String at = LampApiConversionUtil.entryNamed(conversation.get(), leaf).isPresent() ? leaf
                : conversation.get().leaf().map(LampId.Message::value).orElse("");
        changeChat(place -> place.withHere(new Conversations.Here(file, at)).withWorkingIn(Optional.of(conversation.get().id())));
        PiEvent.History history = LampApiConversionUtil.history(directory, conversation.get(), at);
        changes.accept(genie -> genie.shows(file, history));
    }

    /// The conversation kept in `file`, relative to the genie's home.
    private Optional<LampConversation> conversationIn(String file) {
        if (file.isEmpty()) return Optional.empty();
        return Lamp.conversations(directory).stream().filter(c -> c.file().equals(file)).findFirst();
    }

    private LampPrompt questionAt(Conversations.Here here, Optional<LampConversation> conversation, String text) {
        // Tells AG-UI clients, such as a phone's chat app, that the person chats here, so they list it with their own chats.
        if (conversation.isEmpty()) return LampPrompt.fresh(text).withConversationTags(A_CHAT_IN_GENIES);
        LampId.Conversation id = conversation.get().id();
        if (here.leaf().isEmpty() || conversation.get().leaf().map(LampId.Message::value).filter(here.leaf()::equals).isPresent())
            return LampPrompt.in(id, text);
        Optional<LampConversation.Entry> entry = LampApiConversionUtil.entryNamed(conversation.get(), here.leaf());
        Optional<LampConversationHead> head = entry.flatMap(it -> Lamp.conversationHead(directory, id, it.id()));
        // An entry that is gone meanwhile: the conversation goes on where it stands.
        if (head.isEmpty()) return LampPrompt.in(id, text);
        boolean aQuestion = entry.get().message() instanceof LampMessage.ToAgent;
        return aQuestion ? LampPrompt.insteadOf(head.get(), text) : LampPrompt.forkFrom(head.get(), text);
    }

    // ─── a lamp left running ───────────────────────────────────────────────────────────────

    /// Joins the genie's lamp, if it was left running when the app last closed. The chat shows
    /// the answer the genie is writing, if it answers one of the user's questions; otherwise the
    /// conversation given. The genie is told to answer in the language and tone Genies speaks now,
    /// as by [#useLanguage]: it may have been lit in others.
    ///
    /// @param name         the genie's name, which its instructions say
    /// @param lang         the language and tone Genies speaks
    /// @param conversation the conversation's file relative to the genie's home, or empty for
    ///                     its most recent one
    /// @param leaf         the entry to continue after, or empty for where the conversation stands
    public void rejoin(String name, Lang lang, String conversation, String leaf) {
        command(() -> {
            if (lamp().runningLamp().isPresent() || !lighter.isLit(directory)) return;
            join(conversation, leaf);
            tell(name, lang);
        });
    }

    /// Joins the lamp, which is lit, on the worker's thread. A lamp that cannot be joined, or
    /// that fails as it is joined, is let go of, never put out: its session goes on, whoever
    /// started it. One from elsewhere then says that it is lit, but not joined, rather than
    /// seeming asleep, which Wake would take at its word.
    private void join(String conversation, String leaf) {
        var wake = WakeId.next();
        var catchingUp = new CatchUp.Holding(new Conversations.Here(conversation, leaf), Tuple.of(LampEvent.class), chat());
        changeLamp(_ -> new LampState.Waking(Following.NOTHING.withCatchUp(catchingUp), wake, Lighting.Asked.NOTHING, new Lighting.Off()));
        changes.accept(genie -> genie.waking().withActivity(fromElsewhere ? new Genie.Activity.JoiningLitElsewhere()
                                                                          : new Genie.Activity.JoiningLeftRunning()));
        try {
            Optional<LampLighter.Lit> lit = lighter.join(directory, heardFromThisLamp(wake));
            if (lit.isEmpty()) {
                changeFollowing(following -> following.withCatchUp(new CatchUp.Over()));
                if (fromElsewhere && lighter.isLit(directory))
                    changes.accept(genie -> genie.broken(new Genie.Broke.CouldNotJoin()));
                else changes.accept(Genie::asleep);
                return;
            }
            lampRuns(lit.get(), Optional.empty());
            var files = GenieFileTransferUtil.list(lit.get());
            changes.accept(genie -> genie.withHandouts(files).awake());
            reloadConversations();
        } catch (IOException | RuntimeException failed) {
            changeFollowing(following -> following.withCatchUp(new CatchUp.Over()));
            // Let go of, never put out: its session goes on, whoever started it.
            forgetLamp(lamp().runningLamp(), LampLighter.Lit::leaveRunning);
            changes.accept(genie -> genie.broken(new Genie.Broke.JoinFailed(why(failed))));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /// `event` in the [AppLog], as a line from this genie's lamp: its warnings and failures as
    /// such, its notes as information, and everything else as detail.
    ///
    /// The session reports its state again whenever anything in it changes, such as who used its
    /// AG-UI server; only a change of the state itself, or of its sentence, is information.
    private void logged(LampEvent event) {
        AppLog.Level level = switch (event) {
            case LampEvent.Failure _ -> AppLog.Level.ERROR;
            case LampEvent.Warning _ -> AppLog.Level.WARN;
            case LampEvent.SessionStateChanged changed -> {
                String said = changed.status().state() + " — " + changed.status().detail();
                boolean news = !said.equals(state.getAndUpdate(now -> now.withSessionStateSaid(said)).sessionStateSaid());
                yield news ? AppLog.Level.INFO : AppLog.Level.DEBUG;
            }
            case LampEvent.Info _, LampEvent.Ok _, LampEvent.StepStarted _ -> AppLog.Level.INFO;
            default -> AppLog.Level.DEBUG;
        };
        AppLog log = AppLog.shared();
        if (log.keeps(level)) log.add(level, "lamp " + directory.getFileName(), event.toString());
    }

    /// The catch-up of a lamp being joined has ended. A question of the user's that the genie
    /// answers becomes this chat's run again, and the chat shows it; then what was held back is
    /// heard, in order.
    private void caughtUp(LampEvent.AgentStatus status, CatchUp.Holding holding) {
        Optional<LampRun> answering = status.current().map(LampEvent.AgentStatus.Current::run).filter(run -> run.job().isEmpty());
        if (answering.isPresent()) {
            var done = new CompletableFuture<Void>();
            changeFollowing(following -> following.withRunOfThisChat(answering.get().id(), done));
            var _ = trackChatTurn(done);
            showAnswering(answering.get());
        } else if (chat().equals(holding.placeBefore())) {
            showConversation(fileOrMostRecent(holding.rejoinAt().file()), holding.rejoinAt().leaf());
        }
        holding.held().forEach(this::onLampEvent);
    }

    /// `file`, if the genie still has that conversation; otherwise the user's most recent one.
    /// A job's run is not the user's: it is listed with the scheduled runs, and the user's next
    /// message must not land in it unasked. So with only job runs, the chat starts empty.
    private String fileOrMostRecent(String file) {
        List<LampConversation> all = Lamp.conversations(directory);
        if (all.stream().anyMatch(conversation -> conversation.file().equals(file))) return file;
        return all.stream().filter(conversation -> conversation.job().isEmpty()).findFirst()
                  .map(LampConversation::file).orElse("");
    }

    /// Shows the conversation `run` answers in, as it stood before its question.
    private void showAnswering(LampRun run) {
        Optional<LampConversation> conversation = run.conversation().flatMap(id -> Lamp.conversation(directory, id));
        String file = conversation.map(LampConversation::file).orElse("");
        String before = conversation.map(it -> entryBefore(it, run.prompt())).orElse("");
        changeChat(place -> place.withHere(conversation.isPresent() ? new Conversations.Here(file, before) : Conversations.Here.UNKNOWN).askedHere());
        PiEvent.History history = conversation.map(it -> LampApiConversionUtil.history(directory, it, before))
                .orElseGet(() -> new PiEvent.History(Tuple.of(PiEvent.History.Line.class), ""));
        changes.accept(genie -> genie.answering(file, history, run.prompt()));
    }

    /// The entry the question `prompt` follows in `conversation`: the one before it, once pi has
    /// written the question down, otherwise where the conversation stands. What pi wrote after
    /// the question is the run's, which is heard again.
    private static String entryBefore(LampConversation conversation, String prompt) {
        Tuple<LampConversation.Entry> line = conversation.line();
        for (int i = line.size() - 1; i >= 0; i--) {
            LampConversation.Entry entry = line.get(i);
            if (entry.message() instanceof LampMessage.ToAgent toAgent && toAgent.text().strip().equals(prompt.strip()))
                return entry.parent().map(LampId.Message::value).orElse("");
        }
        return conversation.leaf().map(LampId.Message::value).orElse("");
    }

    /// Leaves the lamp running as the app closes, and waits until it is told.
    ///
    /// A lamp still being lit is told to go on, and to run on after the app has closed, and this
    /// returns as soon as the lamp was told, not once it runs, which could take minutes. Until
    /// its session runs, nothing can join it: a Genies opened again meanwhile shows the genie
    /// asleep, and joins its lamp once it runs, when it looks for lamps, every minute, or when
    /// the user wakes the genie. Woken before then, the genie says that its lamp is busy.
    public void leaveRunningAndWait(long seconds) throws InterruptedException {
        if (closed) return;
        var done = new CompletableFuture<Void>();
        inputs.add(new Input.LeaveRunning(() -> {
            var lit = lamp().runningLamp();
            changeLamp(state -> new LampState.LeftRunning(state.wakeId().orElseGet(WakeId::next)));
            cancelAttachmentUpload();
            lit.ifPresent(LampLighter.Lit::leaveRunning);
        }, done));
        closed = true;
        awaitEnd(done, seconds);
    }

    /// Hands a question to the lamp's session, on a thread of its own: it starts a short-lived
    /// engine process, which takes a moment.
    private void sendQuestion(Supplier<Optional<LampPrompt>> makeQuestion, CompletableFuture<Void> done) {
        boolean started = false;
        try {
            Optional<LampPrompt> asked = makeQuestion.get();
            if (asked.isEmpty()) return;
            LampPrompt question = asked.get();
            if (!(lamp() instanceof LampState.Awake awake)) {
                showProblem(new Notice.AsleepWakeItFirst());
                return;
            }
            LampLighter.Lit lit = awake.lit();
            changeChat(ChatPlace::askedHere);
            WakeId wake = awake.wake();
            Thread.ofVirtual().name("send").start(() -> {
                boolean following = false;
                try {
                    // Where the question goes is settled by now, so the user can look at another
                    // conversation, or press Stop, while the model service starts.
                    if (!modelRunsBeforeStop() || lamp().wakeId().filter(wake::equals).isEmpty()) {
                        showProblem(new Notice.NotDelivered());
                        changes.accept(genie -> genie.hear(new PiEvent.Settled()).withConversations(genie.conversations().withAside(Optional.empty())));
                        return;
                    }
                    // A message that joined the run in progress hears nothing here: the chat
                    // follows that run already.
                    var handle = lit.prompt(question, event -> {
                        if (chatHears(wake)) inputs.add(new Input.ChatRunSaid(wake, event, this::heardOfThisChatsRun));
                    });
                    handle.completion().whenComplete((_, _) -> inputs.add(new Input.TurnEnded(done)));
                    following = true;
                } catch (IOException | LampFailedException failed) {
                    changes.accept(genie -> genie.hear(new PiEvent.Refused("prompt", reasonOf(failed))));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    if (!following) done.complete(null);
                }
            });
            started = true;
        } finally {
            if (!started) done.complete(null);
        }
    }

    // ─── what the lamp reports ─────────────────────────────────────────────────────────────

    /// Hears the events of the lamp lit or joined now, until it is put out, let go of, or goes
    /// out by itself.
    private Consumer<LampEvent> heardFromThisLamp(WakeId wake) {
        return event -> {
            if (lamp().wakeId().filter(wake::equals).isPresent()) inputs.add(new Input.LampSaid(wake, event));
        };
    }

    /// Every event of the lamp's session, in the order the lamp reported them.
    private void onLampEvent(LampEvent event) {
        if (lamp().leftRunning()) return;
        if (lamp().followed().catchUp() instanceof CatchUp.Holding holding) {
            if (event instanceof LampEvent.AgentStatus status) {
                changeFollowing(following -> following.withCatchUp(new CatchUp.Over()));
                caughtUp(status, holding);
            } else {
                changeFollowing(following -> following.withCatchUp(new CatchUp.Holding(holding.rejoinAt(), holding.held().add(event), holding.placeBefore())));
            }
            return;
        }
        // Whichever run it is, the agent asks its model again in a moment, and then finds it.
        if (event instanceof LampEvent.RunProgress progress && progress.progress() instanceof LampAgentProgress.Retrying)
            emit(new Effect.KeepModelRunning());
        schedule.onLampEvent(event, Instant.now());
        history.onLampEvent(event);
        hostAccess.onLampEvent(event, Instant.now());
        Association<LampId.Run, CompletableFuture<Void>> followed = lamp().followed().runsOfThisChat();
        switch (event) {
            // A run this chat found answering when it joined the lamp; the runs it sends itself it
            // hears through their observers instead.
            case LampEvent.RunStarted started when followed.containsKey(started.run().id()) ->
                chatRunStarted(started.run().id());
            case LampEvent.RunProgress progress when followed.containsKey(progress.run()) -> chatRunProgress(progress);
            case LampEvent.RunFinished finished when followed.containsKey(finished.run().id()) -> {
                var done = changeFollowing(following -> following.withoutRunOfThisChat(finished.run().id())).runsOfThisChat().get(finished.run().id());
                try { chatRunFinished(finished); }
                finally { done.ifPresent(it -> it.complete(null)); }
            }
            // A run the chat did not start, such as a background task's wake-up, in the
            // conversation the chat shows: follow it as this chat's run.
            case LampEvent.RunStarted started when !followed.containsKey(started.run().id())
                    && started.run().prompt().startsWith("[oillamp] Background task")
                    && started.run().conversation().filter(id -> chat().workingIn().map(id::equals).orElse(false)).isPresent() -> {
                var adopted = new CompletableFuture<Void>();
                changeFollowing(following -> following.withRunOfThisChat(started.run().id(), adopted));
                var _ = trackChatTurn(adopted);
                chatRunStarted(started.run().id());
                emitShow(genie -> genie.withPhase(Genie.Phase.WORKING).withActivity(new Genie.Activity.Thinking()));
            }
            // Another run, such as a scheduled job's, may have added to the conversations.
            case LampEvent.RunFinished _ -> emit(new Effect.ReadConversations());
            case LampEvent.LookAtDesktop look -> emitShow(genie -> genie.shows(look.what()));
            // How the session ends, as oillamp tells it while the lamp is put out.
            case LampEvent.Info info when lamp().sleeping() ->
                emitShow(genie -> genie.lampSays(new Genie.Activity.LampSays(info.text())));
            case LampEvent.StepStarted step when lamp().sleeping() ->
                emitShow(genie -> genie.lampSays(new Genie.Activity.LampSays(step.step().describe())));
            // Its session ended by itself, and the engine's process ends with it: nothing is left
            // to put out, and closing the lamp here, on the thread that reads its events, would
            // wait for that very thread. It is forgotten as one put out is, so that what it still
            // reports, late, cannot reach the genie once it woke again.
            case LampEvent.SessionStateChanged changed when changed.status().state().equals("stopped") && !lamp().sleeping() -> {
                forgetLamp(lamp().runningLamp(), _ -> { });
                emitShow(genie -> genie.broken(new Genie.Broke.SandboxStopped(changed.status().detail())));
            }
            default -> { }
        }
    }

    /// An event of a run this chat sent, as the run's observer hears it: from the run's first event
    /// on, so the chat never has to tell its run from another one by the question's text.
    private void heardOfThisChatsRun(LampEvent event) {
        switch (event) {
            case LampEvent.RunStarted started -> chatRunStarted(started.run().id());
            case LampEvent.RunProgress progress -> chatRunProgress(progress);
            case LampEvent.RunFinished finished -> chatRunFinished(finished);
            default -> { }
        }
    }

    /// A run of this chat started; what the agent says from now on is that run's. A run heard
    /// starting again, as a lamp being joined replays it, keeps what it said so far.
    private void chatRunStarted(LampId.Run run) {
        changeFollowing(following -> following.withChatRun(
                following.chatRun() instanceof ChatRun.Answering answering && answering.run().equals(run) ? answering
                        : new ChatRun.Answering(run, LampApiConversionUtil.NOTHING_SAID, false)));
    }

    /// What the agent did in a run of this chat, as the chat shows it.
    private void chatRunProgress(LampEvent.RunProgress progress) {
        if (progress.progress() instanceof LampAgentProgress.ConversationOpened opened)
            changeChat(place -> place.withWorkingIn(Optional.of(opened.conversationId())));
        // A run's observer hears it start before it hears its progress: see LampRunHandle.
        var said = switch (changeFollowing(following -> following.chatRun() instanceof ChatRun.Answering answering
                ? following.withChatRun(new ChatRun.Answering(answering.run(), LampApiConversionUtil.saidAfter(progress.progress(), answering.saidSoFar()),
                        answering.answered() || progress.progress() instanceof LampAgentProgress.MessageFromAgentEnded))
                : following).chatRun()) {
            case ChatRun.Answering answering -> answering.saidSoFar();
            case ChatRun.Idle _ -> LampApiConversionUtil.NOTHING_SAID;
        };
        LampApiConversionUtil.chatEventFor(progress.progress(), said).ifPresent(heard -> emitShow(genie -> genie.hear(heard)));
    }

    /// A run of this chat ended: the chat learns where the conversation now stands, and pi's ids
    /// for what was said, and the genie is ready.
    private void chatRunFinished(LampEvent.RunFinished finished) {
        LampId.Run run = finished.run().id();
        boolean answered = changeFollowing(following -> following.withChatRun(new ChatRun.Idle())).chatRun() instanceof ChatRun.Answering answering
                && answering.run().equals(run) && answering.answered();
        if (!answered && finished.outcome() != LampRunOutcome.FINISHED && !finished.answer().isBlank())
            emitProblem(new Notice.Said(finished.answer()));
        Optional<LampConversation> conversation = finished.conversation().flatMap(id -> Lamp.conversation(directory, id));
        if (!answered && finished.outcome() != LampRunOutcome.FINISHED && !holdsAsLastQuestion(conversation, finished.run().prompt()))
            emitProblem(new Notice.NotDelivered());
        emitShow(genie -> genie.hear(new PiEvent.Settled()));
        if (conversation.isPresent()) {
            String file = conversation.get().file();
            String leaf = conversation.get().leaf().map(LampId.Message::value).orElse("");
            // The user may be reading another conversation; they stay there.
            changeChat(place -> {
                var working = place.withWorkingIn(Optional.of(conversation.get().id()));
                return place.here().file().equals(place.askedIn()) ? working.withHere(new Conversations.Here(file, leaf)) : working;
            });
            PiEvent.History history = LampApiConversionUtil.history(directory, conversation.get(), leaf);
            emitShow(genie -> genie.finishedIn(file, history));
        } else {
            emitShow(genie -> genie.withConversations(genie.conversations().withAside(Optional.empty())));
        }
        emit(new Effect.LookIntoOutbox());
        emit(new Effect.ReadConversations());
    }

    /// Whether `prompt` is the last message to the agent in `conversation`, as it is once pi was
    /// given it. A run that failed before then, such as on a model pi does not know, leaves no
    /// trace of it, and without a conversation pi saved nothing at all.
    private static boolean holdsAsLastQuestion(Optional<LampConversation> conversation, String prompt) {
        return conversation.flatMap(it -> it.line().stream()
                        .filter(entry -> entry.message() instanceof LampMessage.ToAgent)
                        .reduce((_, later) -> later))
                .filter(last -> last.message().text().strip().equals(prompt.strip()))
                .isPresent();
    }

    /// Has the genie answer with the model `settings` name from its next message on, without
    /// putting its lamp out: whatever runs on its desktop goes on. A job that runs next uses it
    /// too, and so does a conversation the genie starts.
    ///
    /// A new `key` for the same service is handed over with the model, and the lamp's relay
    /// sends it from then on: a user who pastes another key expects the genie to use it at once.
    /// Only the service is fixed while the lamp is lit: its relay sends every request to the
    /// service it was lit with, which may not know a model from another place at all, and pi in
    /// the sandbox was set up for that service. So with another service, and for a lamp that was
    /// joined, whose service and key are not known, the genie keeps its model until it next
    /// wakes, with all the new settings. Nothing happens while the genie sleeps either, nor ever
    /// for a lamp from elsewhere, whose own configuration names its model.
    ///
    /// @param key the key `settings` give, or empty when they give none
    public void useModel(Settings settings, String key) {
        command(() -> {
            String wanted = settings.model().strip();
            Optional<LampLighter.Lit> lit = lamp().runningLamp();
            Optional<LitWith> was = lamp().litWithIfKnown();
            Optional<WakeId> wake = lamp().wakeId();
            // A lamp from elsewhere answers with the model its own configuration names.
            if (fromElsewhere || lit.isEmpty() || was.isEmpty() || wanted.isEmpty()) return;
            if (!was.get().service().equals(settings.service().strip())) return;
            // Without a key there is nothing to send: the lamp keeps the one it has.
            boolean newKey = !key.isBlank() && !was.get().key().equals(key);
            if (!newKey && wanted.equals(was.get().model())) return;
            try {
                lit.get().useModel(wanted, newKey ? Optional.of(key) : Optional.empty());
                var now = Optional.of(new LitWith(was.get().service(), newKey ? key : was.get().key(), wanted));
                changeLamp(state -> state instanceof LampState.Awake awake && wake.equals(Optional.of(awake.wake()))
                        ? new LampState.Awake(awake.lit(), now, awake.following(), awake.wake()) : state);
            } catch (IOException | LampFailedException | IllegalArgumentException failed) {
                String why = failed instanceof LampFailedException refused ? refused.problem().whatHappened() : reasonOf(failed);
                showProblem(new Notice.KeepsAnsweringWith(was.get().model(), why));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Tells the awake genie called `name` to answer in `lang` from its next message on, in
    /// whatever conversation, without its lamp going out: its instructions, which say the
    /// language and tone, are given to the lamp again. A sleeping genie is told when it next
    /// wakes. A lamp from elsewhere keeps the instructions its own configuration gives it.
    public void useLanguage(String name, Lang lang) {
        command(() -> tell(name, lang));
    }

    /// [#useLanguage], on the worker's thread.
    private void tell(String name, Lang lang) {
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        if (fromElsewhere || lit.isEmpty()) return;
        try {
            lit.get().useInstructions(GenieInstructionsUtil.about(name, lang));
        } catch (IOException | LampFailedException failed) {
            LOG.warn("{} keeps answering in the language and tone it was told before, as its lamp did not take the new one",
                    name, failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void showProblem(Notice problem) {
        changes.accept(genie -> genie.withTranscript(genie.transcript().problem(problem)));
    }

    // ─── sleeping ──────────────────────────────────────────────────────────────────────────

    /// Puts the lamp out. The genie's home, and with it the conversations, stays. Until the lamp
    /// is out, which takes a while as the sandbox stops and the home may be saved, the genie is
    /// falling asleep, and says what its lamp reports meanwhile.
    ///
    /// A lamp still being lit stops starting, at once rather than once it runs: its sandbox image
    /// is not finished, and a sandbox that came up part of the way is removed.
    public void sleep() {
        // Falling asleep before the lamp is told, so that what it reports as it stops starting
        // is heard as such.
        inputs.add(new Input.PutOutWhileLighting());
        command(() -> {
            if (lamp().runningLamp().isPresent())
                changes.accept(Genie::fallingAsleep);
            forgetLamp(lamp().runningLamp(), LampLighter.Lit::close);
            changes.accept(Genie::asleep);
            reloadConversations();
        });
    }

    /// Sleeps and waits until the lamp is out, as when the app closes. Once is enough: after
    /// that, and after [#leaveRunningAndWait], it does nothing.
    public void sleepAndWait(long seconds) throws InterruptedException {
        if (closed) return;
        sleep();
        awaitEnd(close(), seconds);
    }

    private static void awaitEnd(CompletableFuture<Void> allEnded, long seconds) throws InterruptedException {
        try {
            allEnded.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException | ExecutionException notYet) {
            // The app closes without waiting longer.
        }
    }

    public boolean isAwake() { return lamp().runningLamp().isPresent(); }

    /// The address of the model service the genie's lamp was lit with, which it uses until it is
    /// put out; nothing while it is not lit, and for a lamp that was joined, whose service is not known.
    public Optional<String> litWithService() { return lamp().litWithIfKnown().map(LitWith::service); }

    /// The desktop, while the lamp is lit.
    public Optional<Desktop> desktop() { return lamp().runningLamp().map(LampLighter.Lit::desktop); }

    /// Ends the lamp with `ending`, then forgets it: nothing it reports from then on is heard,
    /// and the schedule, the history and the host access learn that it is out. For a lamp put
    /// out, let go of, or gone out by itself.
    ///
    /// The genie is sleeping before the lamp is told to end: its session reports how it ends,
    /// stopped at last, while `ending` waits, and that is heard as falling asleep, not as the
    /// sandbox stopping under the genie.
    ///
    /// @param lamp the state's running lamp, or one that just ran and is not the state's yet
    private void forgetLamp(Optional<LampLighter.Lit> lamp, Consumer<LampLighter.Lit> ending) {
        schedule.wentOut();
        var litWith = lamp().litWithIfKnown();
        changeLamp(state -> state.leftRunning() ? new LampState.LeftRunning(state.wakeId().orElseGet(WakeId::next))
                : new LampState.FallingAsleep(lamp, litWith, state.followed(), state.wakeId().orElseGet(WakeId::next)));
        cancelAttachmentUpload();
        stopWaitingForTheModel();
        state.update(now -> now.withChatTurns(CompletableFuture.completedFuture(null)));
        lamp.ifPresent(ending);
        var before = changeLamp(state -> state instanceof LampState.LeftRunning ? new LampState.LeftRunning(WakeId.next()) : new LampState.Asleep());
        // Messages waiting for these runs must not wait for ever: they find the genie asleep.
        before.followed().runsOfThisChat().values().forEach(done -> done.complete(null));
        var out = new Input.WentOut(new CompletableFuture<>());
        // On the input thread, as the lamp's session ends by itself, what it said before is heard already.
        if (Thread.currentThread() == inputThread) lampWentOut();
        else {
            inputs.add(out);
            out.done().join();
        }
    }

    // ─── going back in time, and other branches ────────────────────────────────────────────

    /// Brings the genie's home back to how it was at `moment`, conversations included. oillamp
    /// refuses while the sandbox runs, so a lit lamp is put out first, and the genie is left
    /// asleep. oillamp saves the home before it goes back, so this can be undone. The chat stays
    /// in its conversation if that is still there, and goes to the most recent one otherwise.
    public void goBackTo(History.Moment moment) {
        command(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.GoingBack()).noNote().noProblem()));
            if (lamp().runningLamp().isPresent()) {
                forgetLamp(lamp().runningLamp(), LampLighter.Lit::close);
                changes.accept(Genie::asleep);
            }
            changeHome(History.Problem.CouldNotGoBack::new, (client, lamp) -> client.run(new CliCommand.History.Restore(lamp, new LampId.Save.Full(moment.id()))));
        });
    }

    /// Moves the genie to the branch `branch`: its home becomes that branch's newest moment, and
    /// every save goes there from now on. oillamp saves what changed on the branch it leaves
    /// first. Only while the genie sleeps, which the app makes sure of; a lamp lit meanwhile is
    /// refused by oillamp, and the page says why.
    public void switchTo(String branch) {
        command(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.MovingTo(branch))
                    .noNote().noProblem().withPlan(Optional.empty())));
            changeHome(reason -> new History.Problem.CouldNotMoveTo(branch, reason), (client, lamp) -> client.run(new CliCommand.History.Switch(lamp, new LampId.Branch(branch))));
        });
    }

    /// Resets the branch the genie lives on back to `moment`, as the user confirmed: the moments
    /// after it leave the branch, and changes no moment holds are thrown away. Nothing is saved
    /// first, so this cannot be undone. Only while the genie sleeps, as [#switchTo].
    public void reset(String moment) {
        command(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.Resetting())
                    .noNote().noProblem().withPlan(Optional.empty())));
            changeHome(History.Problem.CouldNotReset::new, (client, lamp) -> client.run(new CliCommand.History.Reset.Yes(lamp, new LampId.Save.Full(moment))));
        });
    }

    /// Makes `change` to the genie's asleep home, then reads what came of it: the home, its lamp's
    /// file and its schedule are another moment's now, so the chat, the outbox, the history, its
    /// settings, the schedule and the host access are read again. The chat stays in its
    /// conversation if that is still there, and goes to the most recent one otherwise.
    ///
    /// @param failure what failed, with why, when oillamp could not make the change
    private void changeHome(Function<String, History.Problem> failure, HomeChange change) {
        try {
            change.change(history.client(), history.directory());
            Conversations.Here here = chat().here();
            showConversation(fileOrMostRecent(here.file()), here.leaf());
            // The outbox changed too; it is looked into again when the genie wakes.
            changes.accept(genie -> genie.withHandouts(Tuple.of(Handout.class))
                    .withHistory(genie.history().notBusy().withPicked("")));
        } catch (IOException | LampFailedException failed) {
            String why = failed instanceof LampFailedException refused ? refused.problem().whatHappened() : reasonOf(failed);
            changes.accept(genie -> genie.withHistory(genie.history().notBusy().withProblem(failure.apply(why))));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        reloadConversations();
        history.read();
        history.readSettings();
        schedule.read();
        hostAccess.read();
    }

    // ─── files ─────────────────────────────────────────────────────────────────────────────

    /// Looks into the outbox, and announces what is new.
    public void checkOutbox() {
        lamp().runningLamp().ifPresent(lit -> Thread.ofVirtual().name("outbox").start(() -> {
            try {
                var files = GenieFileTransferUtil.list(lit);
                changes.accept(genie -> genie.outbox(files));
            } catch (IOException | InterruptedException stillThere) {
                // Looked for again after the next answer.
                LOG.debug("Could not look into the outbox", stillThere);
            }
        }));
    }

    /// Copies the outbox file `name` to `target`, which the user chose.
    public void saveOutboxFile(String name, Path target) {
        transfer(Optional.of(new Notice.SavedFile(name, target.toString())), lit -> GenieFileTransferUtil.fetch(lit, name, target));
    }

    /// Copies the outbox file `name` into a new folder of its own among this computer's temporary
    /// files, for the user to drag where they want it. Both go when Genies does.
    public CompletableFuture<Path> fetchOutboxFile(String name) {
        CompletableFuture<Path> fetched = new CompletableFuture<>();
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        if (lit.isEmpty()) {
            showProblem(new Notice.AsleepWakeItFirst());
            fetched.completeExceptionally(new IOException("the sandbox is not running"));
            return fetched;
        }
        Thread.ofVirtual().name("handout").start(() -> {
            try {
                Path folder = Files.createTempDirectory("genies-");
                // Deleted in the opposite order: the file first, then its folder.
                folder.toFile().deleteOnExit();
                Path copy = folder.resolve(name);
                copy.toFile().deleteOnExit();
                GenieFileTransferUtil.fetch(lit.get(), name, copy);
                fetched.complete(copy);
            } catch (IOException | InterruptedException failed) {
                showProblem(new Notice.Said(reasonOf(failed)));
                fetched.completeExceptionally(failed);
            }
        });
        return fetched;
    }

    /// Deletes the outbox file `name`, which the user no longer wants, and looks into the
    /// outbox again, so the chat stops offering it.
    public void removeOutboxFile(String name) {
        transfer(Optional.empty(), lit -> {
            GenieFileTransferUtil.remove(lit, name);
            var files = GenieFileTransferUtil.list(lit);
            changes.accept(genie -> genie.outbox(files));
        });
    }

    /// Puts `file` into the genie's inbox, and tells the genie. A folder is not given: the chat
    /// says that only files are.
    public void giveFile(Path file) {
        String name = file.getFileName().toString();
        if (Files.isDirectory(file)) {
            showProblem(new Notice.NotAFile(name));
            return;
        }
        transfer(Optional.empty(), lit -> {
            GenieFileTransferUtil.give(lit, file);
            changes.accept(genie -> genie.gave(name));
        });
    }

    private void transfer(Optional<Notice> done, Transfer transfer) {
        Optional<LampLighter.Lit> lit = lamp().runningLamp();
        if (lit.isEmpty()) {
            showProblem(new Notice.AsleepWakeItFirst());
            return;
        }
        Thread.ofVirtual().name("transfer").start(() -> {
            try {
                transfer.run(lit.get());
                done.ifPresent(told -> changes.accept(genie -> genie.withTranscript(genie.transcript().notice(told))));
            } catch (IOException | InterruptedException failed) {
                showProblem(new Notice.Said(reasonOf(failed)));
            }
        });
    }

    /// Why the genie broke when lighting or joining its lamp failed with `failed`.
    /// Why `failed` broke the genie, as the user is shown it. The exception itself, with where it
    /// happened, goes to the log, as the user's words leave that out.
    private static Genie.Broke why(Exception failed) {
        if (!(failed instanceof LampLighter.Failed known)) return new Genie.Broke.Failed(reasonOf(failed));
        LOG.warn("Shown to the user as: {}", known.getMessage(), known);
        return known.why();
    }

    /// What `failed` says, as the user is shown it; logged with the exception, for the same reason.
    private static String reasonOf(Exception failed) {
        String reason = Optional.ofNullable(failed.getMessage()).filter(message -> !message.isBlank()).orElse(failed.toString());
        LOG.warn("Shown to the user as: {}", reason, failed);
        return reason;
    }
}
