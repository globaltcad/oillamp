package dev.gui.genie;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import sprouts.Tuple;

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

    private static final Logger LOG = LoggerFactory.getLogger(GenieRunner.class);

    private final Path directory;
    private final LampLighter lighter;
    private final Consumer<UnaryOperator<Genie>> changes;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("genie").factory());
    /// One reading after the other, so that an older reading never arrives after a newer one.
    private final ExecutorService conversationReader = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("conversations").factory());
    private final AtomicReference<LampState> lampState = new AtomicReference<>(new LampState.Asleep());

    /// Where the next message goes: the conversation's file, relative to the genie's home, and
    /// the entry it continues after. Both empty for a new conversation.
    private volatile Conversations.Here where = Conversations.Here.UNKNOWN;
    /// The conversation the chat is working in, once pi has opened it, so a message sent while the
    /// first answer is still being written can join it.
    private volatile Optional<LampId.Conversation.Full> currentConversation = Optional.empty();
    /// As [#where] named it when they were asked: empty for a new one. The chat follows them
    /// only while it shows that conversation.
    private volatile String conversationOfRuns = "";
    /// Attachment placement waits until earlier chat turns settle, including the first one whose
    /// conversation does not yet have a file. Waiting and uploading never occupy `work`.
    private final AtomicReference<CompletableFuture<Void>> chatTurns = new AtomicReference<>(CompletableFuture.completedFuture(null));
    private final AtomicReference<AttachmentSend> uploadingAttachment = new AtomicReference<>();
    /// See the constructor.
    private final ModelService modelService;
    /// The threads that wait for the model service before they hand over a question. The stop
    /// button ends the waiting, and so does putting the lamp out.
    private final Set<Thread> waitingForTheModel = ConcurrentHashMap.newKeySet();
    private final ScheduleKeeper schedule;
    private final HistoryKeeper history;
    private final HostAccessKeeper hostAccess;
    private final AtomicReference<CatchUp> catchUp = new AtomicReference<>(new CatchUp.Over());
    /// Whether someone made the lamp elsewhere, with `oillamp at`, not Genies. See the constructor.
    private final boolean fromElsewhere;
    /// How far the lighter got with the lamp a waking lights, which takes minutes the first time,
    /// as its sandbox image is built: the user may put the genie to sleep meanwhile, or close
    /// Genies. Waking waits on the runner's own thread until the lamp runs, so what they ask is
    /// noted in [LampState.Waking#asked] and done to the lamp from the caller's thread, through
    /// what the lighter handed over; waking then hears what was asked.
    private sealed interface Lighting {
        /// What was asked of the lamp being lit, before it ran.
        enum Asked { NOTHING, PUT_OUT, LEAVE_RUNNING }

        /// No lamp is being lit: one is being joined, or the lighter is done.
        record Off() implements Lighting {}
        /// The lighter has not yet handed over the lamp it lights. `handover` completes once it
        /// did, and what was asked of the lamp by then was done, or once the lighter is done.
        record WaitingForTheLamp(CompletableFuture<Void> handover) implements Lighting {}
        /// The lighter handed over `lamp`, as nothing was asked of it by then, and is not yet done:
        /// what is asked of it from now on is done to it at once.
        record HandingOver(LampLighter.Starting lamp, CompletableFuture<Void> handover) implements Lighting {}
        /// The lighter handed over the lamp, and what was asked of it by then was done. `lamp` is
        /// empty when something was asked before it was handed over, as that is done to it already.
        record HandedOver(Optional<LampLighter.Starting> lamp) implements Lighting {}

        /// The lamp being lit, once the lighter handed it over, for what is asked of it.
        default Optional<LampLighter.Starting> lampToAsk() {
            return switch (this) {
                case HandingOver handing -> Optional.of(handing.lamp());
                case HandedOver handed -> handed.lamp();
                case Off _, WaitingForTheLamp _ -> Optional.empty();
            };
        }

        /// What completes once the lighter handed the lamp over, while it has not yet.
        default Optional<CompletableFuture<Void>> pendingHandover() {
            return switch (this) {
                case WaitingForTheLamp waiting -> Optional.of(waiting.handover());
                case HandingOver handing -> Optional.of(handing.handover());
                case Off _, HandedOver _ -> Optional.empty();
            };
        }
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
    /// of conversations. `chatRun` is the run that answers the chat now, if one does.
    private record Following(Association<LampId.Run, CompletableFuture<Void>> runsOfThisChat, ChatRun chatRun) {
        @SuppressWarnings("unchecked")
        static final Following NOTHING = new Following(
                Association.between(LampId.Run.class, (Class<CompletableFuture<Void>>) (Class<?>) CompletableFuture.class),
                new ChatRun.Idle());

        Following withRunOfThisChat(LampId.Run run, CompletableFuture<Void> done) {
            return new Following(runsOfThisChat.put(run, done), chatRun);
        }

        Following withoutRunOfThisChat(LampId.Run run) {
            return new Following(runsOfThisChat.remove(run), chatRun);
        }

        Following withChatRun(ChatRun now) {
            return new Following(runsOfThisChat, now);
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
            Waking withFollowing(Following now) { return new Waking(now, wake, asked, lighting); }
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
    }

    private static Optional<WakeId> wakeOf(LampState state) {
        return switch (state) {
            case LampState.Asleep _ -> Optional.empty();
            case LampState.Waking waking -> Optional.of(waking.wake());
            case LampState.Awake awake -> Optional.of(awake.wake());
            case LampState.FallingAsleep falling -> Optional.of(falling.wake());
            case LampState.LeftRunning left -> Optional.of(left.wake());
        };
    }

    private static Following followingIn(LampState state) {
        return switch (state) {
            case LampState.Waking waking -> waking.following();
            case LampState.Awake awake -> awake.following();
            case LampState.FallingAsleep falling -> falling.following();
            case LampState.Asleep _, LampState.LeftRunning _ -> Following.NOTHING;
        };
    }

    private Following following() { return followingIn(Objects.requireNonNull(lampState.get())); }

    /// Changes what the chat follows of the lamp, if there is one, and gives what it followed before.
    private Following changeFollowing(UnaryOperator<Following> change) {
        return followingIn(Objects.requireNonNull(lampState.getAndUpdate(state -> switch (state) {
            case LampState.Waking waking -> waking.withFollowing(change.apply(waking.following()));
            case LampState.Awake awake -> new LampState.Awake(awake.lit(), awake.litWith(), change.apply(awake.following()), awake.wake());
            case LampState.FallingAsleep falling ->
                new LampState.FallingAsleep(falling.lit(), falling.litWith(), change.apply(falling.following()), falling.wake());
            case LampState.Asleep _, LampState.LeftRunning _ -> state;
        })));
    }

    /// Whether the lamp of `wake` is still the one the runner follows.
    private boolean isFollowing(WakeId wake) {
        return wakeOf(Objects.requireNonNull(lampState.get())).filter(wake::equals).isPresent();
    }

    /// The lamp while it runs: awake, or falling asleep.
    private Optional<LampLighter.Lit> lamp() {
        return switch (Objects.requireNonNull(lampState.get())) {
            case LampState.Awake awake -> Optional.of(awake.lit());
            case LampState.FallingAsleep falling -> falling.lit();
            case LampState.Asleep _, LampState.Waking _, LampState.LeftRunning _ -> Optional.empty();
        };
    }

    /// Whether the genie is falling asleep, asleep, or left its lamp running.
    private boolean sleeping() {
        return switch (Objects.requireNonNull(lampState.get())) {
            case LampState.Asleep _, LampState.FallingAsleep _, LampState.LeftRunning _ -> true;
            case LampState.Waking waking -> waking.asked() != Lighting.Asked.NOTHING;
            case LampState.Awake _ -> false;
        };
    }

    /// What the lamp was lit with, while it runs; empty for a lamp that was joined.
    private Optional<LitWith> litWith() {
        return switch (Objects.requireNonNull(lampState.get())) {
            case LampState.Awake awake -> awake.litWith();
            case LampState.FallingAsleep falling -> falling.litWith();
            case LampState.Asleep _, LampState.Waking _, LampState.LeftRunning _ -> Optional.empty();
        };
    }

    /// Whether what the lamp of `wake` reports is still for the chat: the runner follows that lamp,
    /// and did not leave it running for the app that joins it next.
    private boolean chatHears(WakeId wake) {
        LampState state = Objects.requireNonNull(lampState.get());
        return wakeOf(state).filter(wake::equals).isPresent() && !isLeftRunning(state);
    }

    private static boolean isLeftRunning(LampState state) {
        return state instanceof LampState.LeftRunning
            || state instanceof LampState.Waking waking && waking.asked() == Lighting.Asked.LEAVE_RUNNING;
    }

    /// The lamp that was being lit or joined runs now. One whose session stopped meanwhile is
    /// falling asleep with it.
    private void lampRuns(LampLighter.Lit lit, Optional<LitWith> litWith) {
        lampState.updateAndGet(state -> switch (state) {
            case LampState.Waking waking -> new LampState.Awake(lit, litWith, waking.following(), waking.wake());
            case LampState.LeftRunning _ -> state;
            case LampState.FallingAsleep falling -> new LampState.FallingAsleep(Optional.of(lit), litWith, falling.following(), falling.wake());
            case LampState.Asleep _, LampState.Awake _ -> new LampState.FallingAsleep(Optional.of(lit), litWith, Following.NOTHING, WakeId.next());
        });
    }

    /// The catch-up of a lamp being joined, which ends with the agent's status.
    private sealed interface CatchUp {
        record Over() implements CatchUp {}
        /// `held` are the lamp's events so far, heard once the chat is set up, so that the run in
        /// progress is replayed into it; `rejoinAt` is where the chat goes when the genie is not
        /// answering a question of the user's.
        record Holding(Conversations.Here rejoinAt, Tuple<LampEvent> held) implements CatchUp {}
    }

    /// The run that answers this chat, if one does.
    private sealed interface ChatRun {
        record Idle() implements ChatRun {}
        /// `run` is the one the stop button stops; `saidSoFar` holds what the agent said so far in
        /// each of its messages being written; `answered` whether one of them ended, even failed.
        record Answering(LampId.Run run, Association<LampId.Message, Tuple<String>> saidSoFar, boolean answered) implements ChatRun {}
    }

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
    }

    /// The genie's schedule, which can be read and changed awake or asleep.
    public ScheduleKeeper schedule() { return schedule; }

    /// The genie's history, which can be read and saved to awake or asleep.
    public HistoryKeeper history() { return history; }

    /// The genie's host access, which can be read awake or asleep, and changed asleep.
    public HostAccessKeeper hostAccess() { return hostAccess; }

    /// The genie's lamp directory.
    public Path directory() { return directory; }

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
        work.execute(() -> {
            if (lamp().isPresent()) return;
            // Lit already, by someone else, or by a Genies that left it running, it is joined:
            // lighting it again would find it taken.
            if (lighter.isLit(directory)) {
                join(conversation, leaf);
                tell(name, lang);
                return;
            }
            var wake = WakeId.next();
            lampState.set(new LampState.Waking(Following.NOTHING, wake, Lighting.Asked.NOTHING, new Lighting.Off()));
            changes.accept(Genie::waking);
            var handover = new CompletableFuture<Void>();
            lampState.updateAndGet(state -> state instanceof LampState.Waking waking
                    ? waking.withLighting(new Lighting.WaitingForTheLamp(handover)) : state);
            try {
                LampLighter.Lit lit;
                try {
                    lit = fromElsewhere
                        ? lighter.lightAsItIs(
                                directory, settings, key,
                                what -> changes.accept(genie -> genie.lampSays(what)), heardFromThisLamp(wake),
                                this::lightingStarted
                            )
                        : lighter.light(
                                directory, name, lang, settings, key, wallpaper,
                                what -> changes.accept(genie -> genie.lampSays(what)), heardFromThisLamp(wake),
                                this::lightingStarted
                            );
                } finally {
                    lightingEnded();
                }
                // Asked for before the lamp ran, and done to it now that it does.
                switch (askedWhileLighting()) {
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
                showConversation(fileOrMostRecent(conversation), leaf);
                var files = GenieFileTransferUtil.list(lit);
                changes.accept(genie -> genie.withHandouts(files).awake());
                reloadConversations();
            } catch (IOException | RuntimeException failed) {
                var asked = askedWhileLighting();
                putOutLamp();
                // A lamp put out while it was lit did not start, as the user asked.
                if (asked == Lighting.Asked.NOTHING) changes.accept(genie -> genie.broken(why(failed)));
                else changes.accept(Genie::asleep);
            } catch (InterruptedException interrupted) {
                putOutLamp();
                changes.accept(Genie::asleep);
                Thread.currentThread().interrupt();
            }
        });
    }

    /// The lighter handed over the lamp being lit. What the user asked of it already is done to
    /// it now; otherwise it is kept for what they may ask until it runs.
    private void lightingStarted(LampLighter.Starting starting) {
        var before = Objects.requireNonNull(lampState.getAndUpdate(state -> state instanceof LampState.Waking waking
                && waking.asked() == Lighting.Asked.NOTHING && waking.lighting() instanceof Lighting.WaitingForTheLamp waiting
                ? waking.withLighting(new Lighting.HandingOver(starting, waiting.handover())) : state));
        switch (before instanceof LampState.Waking waking ? waking.asked() : Lighting.Asked.NOTHING) {
            case PUT_OUT -> starting.putOut();
            case LEAVE_RUNNING -> starting.leaveRunning();
            case NOTHING -> { }
        }
        var handing = Objects.requireNonNull(lampState.getAndUpdate(state -> state instanceof LampState.Waking waking
                ? switch (waking.lighting()) {
                    case Lighting.HandingOver handingOver -> waking.withLighting(new Lighting.HandedOver(Optional.of(handingOver.lamp())));
                    case Lighting.WaitingForTheLamp _ -> waking.withLighting(new Lighting.HandedOver(Optional.empty()));
                    case Lighting.Off _, Lighting.HandedOver _ -> waking;
                }
                : state));
        if (handing instanceof LampState.Waking waking) waking.lighting().pendingHandover().ifPresent(done -> done.complete(null));
    }

    private void lightingEnded() {
        var before = Objects.requireNonNull(lampState.getAndUpdate(state -> state instanceof LampState.Waking waking
                ? waking.withLighting(new Lighting.Off()) : state));
        if (before instanceof LampState.Waking waking) waking.lighting().pendingHandover().ifPresent(done -> done.complete(null));
    }

    /// What the user asked of the lamp while it was lit, last.
    private Lighting.Asked askedWhileLighting() {
        return lampState.get() instanceof LampState.Waking waking ? waking.asked() : Lighting.Asked.NOTHING;
    }

    /// Asks the lamp being lit, if one is, to be put out or left running: runs `first`, then does
    /// it to the lamp at once, if the lighter handed it over already; putting out, which waits
    /// until the lamp is out, on a thread of its own. Waking then ends with the lamp out, or left
    /// running.
    ///
    /// @return whether a lamp was being lit
    private boolean askWhileLighting(Lighting.Asked asked, Runnable first) {
        var before = Objects.requireNonNull(lampState.getAndUpdate(state -> state instanceof LampState.Waking waking
                && !(waking.lighting() instanceof Lighting.Off) ? waking.withAsked(asked) : state));
        if (!(before instanceof LampState.Waking waking) || waking.lighting() instanceof Lighting.Off) return false;
        Optional<LampLighter.Starting> starting = waking.lighting().lampToAsk();
        first.run();
        if (asked == Lighting.Asked.LEAVE_RUNNING) starting.ifPresent(LampLighter.Starting::leaveRunning);
        else starting.ifPresent(lamp -> Thread.ofVirtual().name("put out a lamp being lit").start(lamp::putOut));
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
        boolean mayJoin = !earlier.isDone() && following().chatRun() instanceof ChatRun.Answering;
        try {
            conversationReader.execute(() -> {
                Optional<LampPrompt> joining = mayJoin ? joiningTheRun(text) : Optional.empty();
                if (joining.isPresent()) {
                    sendQuestion(joining::get, done);
                    return;
                }
                var _ = earlier.whenComplete((_, _) -> {
                    try {
                        conversationReader.execute(() -> sendQuestion(() -> questionWhereTheChatIs(text), done));
                    } catch (java.util.concurrent.RejectedExecutionException closing) {
                        done.complete(null);
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            done.complete(null);
        }
    }

    /// A message that joins the run the genie works on in the conversation the chat shows; empty
    /// when it works on none there now, or pi has not yet said which conversation it is in.
    private Optional<LampPrompt> joiningTheRun(String text) {
        Optional<LampId.Conversation.Full> working = currentConversation;
        if (!(following().chatRun() instanceof ChatRun.Answering) || working.isEmpty()) return Optional.empty();
        Conversations.Here here = where;
        boolean shownHere = here.file().isEmpty()
                || conversationIn(here.file()).map(it -> it.id().equals(working.get())).orElse(false);
        if (!shownHere) return Optional.empty();
        return Optional.of(LampPrompt.in(working.get(), text).withWhileWorking(LampPrompt.WhileWorking.STEER));
    }

    private CompletableFuture<Void> trackChatTurn(CompletableFuture<Void> done) {
        return chatTurns.getAndUpdate(earlier -> earlier.isDone() ? done : CompletableFuture.allOf(earlier, done));
    }

    /// An upload still belongs to the chat that requested it. Leaving that chat cancels the
    /// unsent transfer, and the user can send the intact draft again where they choose.
    public void sendWithAttachments(String original, String text, Tuple<ChatAttachment.Draft> images) {
        var done = new CompletableFuture<Void>();
        var earlier = trackChatTurn(done);
        work.execute(() -> {
            if (!(lampState.get() instanceof LampState.Awake awake)) {
                changes.accept(genie -> genie.attachmentSendFailed(new Notice.AsleepWakeItFirst()));
                done.complete(null);
                return;
            }
            var send = new AttachmentSend(awake.lit(), awake.wake(), earlier, done, original, text, images);
            uploadingAttachment.set(send);
            send.worker.start();
        });
    }

    private final class AttachmentSend {
        final Thread worker;
        final CompletableFuture<Void> done;
        final LampId.ConversationKey key = new LampId.ConversationKey(UUID.randomUUID().toString());
        final LampId.Message message = new LampId.Message(UUID.randomUUID().toString());

        AttachmentSend(LampLighter.Lit lit, WakeId wake, CompletableFuture<Void> earlier, CompletableFuture<Void> done,
                       String original, String text, Tuple<ChatAttachment.Draft> images) {
            this.done = done;
            worker = Thread.ofVirtual().name("upload chat attachments").unstarted(() -> {
                String group = null;
                boolean handedOver = false;
                try {
                    earlier.get();
                    keepModelRunning();
                    if (uploadingAttachment.get() != this) return;
                    var here = where;
                    var conversation = conversationIn(here.file());
                    group = conversation.map(ChatAttachments::group).orElse("key_" + key.value());
                    var uploaded = ChatAttachments.upload(lit, group, message.value(), images);
                    String bucket = group;
                    work.execute(() -> {
                        if (uploadingAttachment.compareAndSet(this, null)) {
                            if (!sleeping() && isFollowing(wake)) {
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
                } catch (IOException | RuntimeException | java.util.concurrent.ExecutionException failed) {
                    if (group != null) forgetUnsentAttachments(group, message);
                    group = null;
                    try {
                        work.execute(() -> {
                            if (uploadingAttachment.compareAndSet(this, null))
                                changes.accept(genie -> genie.attachmentSendFailed(new Notice.ChatAttachmentSendFailed(reasonOf(failed))));
                        });
                    } catch (java.util.concurrent.RejectedExecutionException closing) {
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

    private void cancelAttachmentUpload() {
        var send = uploadingAttachment.getAndSet(null);
        if (send == null) return;
        send.worker.interrupt();
        send.done.complete(null);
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
            conversationOfRuns = here.file();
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
                if (chatHears(wake)) accepted.hear(event);
            });
            if (chatHears(wake)) accepted.run();
            handle.completion().whenComplete((_, _) -> done.complete(null));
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
                where = new Conversations.Here(found.file(), history.leaf());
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
        if (following().chatRun() instanceof ChatRun.Answering answering) stopRun(answering.run());
    }

    /// Has the genie's model answer, as [ModelService#keepRunning] does. A lamp from elsewhere that
    /// Genies did not light answers with the service its own configuration names, which is not
    /// Genies' to start.
    private void keepModelRunning() throws InterruptedException {
        Optional<LitWith> was = litWith();
        if (!fromElsewhere || was.isPresent()) modelService.keepRunning(was.map(LitWith::service));
    }

    /// [#keepModelRunning], unless it is given up by [#stopWaitingForTheModel].
    ///
    /// @return whether the question that waits for it may still be asked
    private boolean modelRunsBeforeStop() {
        Thread waiting = Thread.currentThread();
        waitingForTheModel.add(waiting);
        try {
            keepModelRunning();
        } catch (InterruptedException stopped) {
            waitingForTheModel.remove(waiting);
            return false;
        }
        // Whoever takes the thread out first decides, so it is never interrupted later on.
        return waitingForTheModel.remove(waiting);
    }

    private void stopWaitingForTheModel() {
        for (Thread waiting : waitingForTheModel) if (waitingForTheModel.remove(waiting)) waiting.interrupt();
    }

    /// Stops `run`, such as a job's. What the genie did until then stays, and is saved.
    public void stopRun(String run) {
        stopRun(new LampId.Run(run));
    }

    private void stopRun(LampId.Run run) {
        Optional<LampLighter.Lit> lit = lamp();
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
        Optional<LampLighter.Lit> lit = lamp();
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
        Optional<LampLighter.Lit> lit = lamp();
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
    /// there. Works while the genie sleeps, and while it answers in another conversation.
    ///
    /// @param conversation its file relative to the genie's home
    /// @param leaf         the entry to continue after, or empty for where the conversation stands
    public void goToConversation(String conversation, String leaf) {
        work.execute(() -> {
            cancelAttachmentUpload();
            showConversation(conversation, leaf);
        });
    }

    /// Shows the conversation pi knows by `id`, where it stands, such as the one a job's run had.
    public void openConversation(String id) {
        work.execute(() -> Lamp.conversation(directory, new LampId.Conversation.Full(id)).ifPresentOrElse(conversation -> {
            cancelAttachmentUpload();
            showConversation(conversation.file(), "");
        }, () -> showProblem(new Notice.ConversationGone())));
    }

    /// Starts a new conversation: the chat empties, and the next message begins it. The others stay.
    public void startAfresh() {
        work.execute(() -> {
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
        conversationReader.execute(() -> sendQuestion(() -> {
            var head = conversationIn(where.file()).flatMap(conversation -> LampApiConversionUtil.entryNamed(conversation, id)
                .flatMap(question -> Lamp.conversationHead(directory, conversation.id(), question.id())));
            if (head.isEmpty()) {
                showProblem(new Notice.QuestionsConversationGone());
                return null;
            }
            return LampPrompt.insteadOf(head.get(), text);
        }, done));
    }

    /// Deletes a conversation for good. Deleting the one the chat shows starts a new one.
    ///
    /// @param conversation its file relative to the genie's home
    public void forgetConversation(String conversation) {
        work.execute(() -> {
            try {
                Optional<LampConversation> doomed = conversationIn(conversation);
                if (doomed.isEmpty()) showProblem(new Notice.ConversationGone());
                else {
                    if (where.file().equals(conversation)) cancelAttachmentUpload();
                    Lamp.deleteConversation(directory, doomed.get().id());
                    if (where.file().equals(conversation)) showConversation("", "");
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
        conversationReader.execute(() -> {
            Tuple<Conversation> all = Tuple.of(Conversation.class);
            for (LampConversation conversation : Lamp.conversations(directory)) all = all.add(LampApiConversionUtil.conversation(conversation));
            Tuple<Conversation> read = all;
            changes.accept(genie -> genie.withConversations(genie.conversations().withAll(read)));
        });
    }

    /// Makes the chat show `file` up to `leaf`, and the next message go there. Empty `file` for a
    /// new conversation.
    private void showConversation(String file, String leaf) {
        Optional<LampConversation> conversation = conversationIn(file);
        if (conversation.isEmpty()) {
            where = Conversations.Here.UNKNOWN;
            currentConversation = Optional.empty();
            changes.accept(genie -> genie.shows("", new PiEvent.History(Tuple.of(PiEvent.History.Line.class), "")));
            return;
        }
        String at = LampApiConversionUtil.entryNamed(conversation.get(), leaf).isPresent() ? leaf
                : conversation.get().leaf().map(LampId.Message::value).orElse("");
        where = new Conversations.Here(file, at);
        currentConversation = Optional.of(conversation.get().id());
        PiEvent.History history = LampApiConversionUtil.history(directory, conversation.get(), at);
        changes.accept(genie -> genie.shows(file, history));
    }

    /// The conversation kept in `file`, relative to the genie's home.
    private Optional<LampConversation> conversationIn(String file) {
        if (file.isEmpty()) return Optional.empty();
        return Lamp.conversations(directory).stream().filter(c -> c.file().equals(file)).findFirst();
    }

    /// The next message's place: after the entry the chat shows, in the conversation it shows.
    private LampPrompt questionWhereTheChatIs(String text) {
        Conversations.Here here = where;
        return questionAt(here, conversationIn(here.file()), text);
    }

    private static final LampConversationTags A_CHAT_IN_GENIES = LampConversationTags.none()
        .with(LampConversationTags.SOURCE, LampConversationTags.SOURCE_CHAT).with(LampConversationTags.CLIENT, "genies");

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
        work.execute(() -> {
            if (lamp().isPresent() || !lighter.isLit(directory)) return;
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
        lampState.set(new LampState.Waking(Following.NOTHING, wake, Lighting.Asked.NOTHING, new Lighting.Off()));
        catchUp.set(new CatchUp.Holding(new Conversations.Here(conversation, leaf), Tuple.of(LampEvent.class)));
        changes.accept(genie -> genie.waking().withActivity(fromElsewhere ? new Genie.Activity.JoiningLitElsewhere()
                                                                          : new Genie.Activity.JoiningLeftRunning()));
        try {
            Optional<LampLighter.Lit> lit = lighter.join(directory, heardFromThisLamp(wake));
            if (lit.isEmpty()) {
                catchUp.set(new CatchUp.Over());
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
            catchUp.set(new CatchUp.Over());
            // Let go of, never put out: its session goes on, whoever started it.
            forgetLamp(LampLighter.Lit::leaveRunning);
            changes.accept(genie -> genie.broken(new Genie.Broke.JoinFailed(why(failed))));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /// The state and its sentence of the last [LampEvent.SessionStateChanged] logged.
    private volatile String sessionStateSaid = "";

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
                boolean news = !said.equals(sessionStateSaid);
                sessionStateSaid = said;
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
        } else {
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
        where = conversation.isPresent() ? new Conversations.Here(file, before) : Conversations.Here.UNKNOWN;
        conversationOfRuns = where.file();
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
        if (work.isShutdown()) return;
        if (askWhileLighting(Lighting.Asked.LEAVE_RUNNING, () -> { })) {
            work.shutdown();
            awaitHandover(seconds);
            return;
        }
        work.execute(() -> {
            var lit = lamp();
            lampState.updateAndGet(state -> new LampState.LeftRunning(wakeOf(state).orElseGet(WakeId::next)));
            cancelAttachmentUpload();
            lit.ifPresent(LampLighter.Lit::leaveRunning);
        });
        work.shutdown();
        work.awaitTermination(seconds, TimeUnit.SECONDS);
    }

    /// Waits until the lighter handed over the lamp being lit, and what was asked of it was done,
    /// or lighting ended, or `seconds` passed. The lighter hands it over moments after it starts
    /// the lamp; an app that closed before then would leave a lamp that heard nothing.
    private void awaitHandover(long seconds) throws InterruptedException {
        if (!(lampState.get() instanceof LampState.Waking waking)) return;
        var handover = waking.lighting().pendingHandover();
        if (handover.isEmpty()) return;
        try {
            handover.get().get(seconds, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException notYet) {
            // The app closes without waiting longer.
        }
    }

    /// Hands a question to the lamp's session, on a thread of its own: it starts a short-lived
    /// engine process, which takes a moment.
    private void sendQuestion(Supplier<LampPrompt> makeQuestion, CompletableFuture<Void> done) {
        boolean started = false;
        try {
            LampPrompt question = makeQuestion.get();
            if (question == null) return;
            if (!(lampState.get() instanceof LampState.Awake awake)) {
                showProblem(new Notice.AsleepWakeItFirst());
                return;
            }
            LampLighter.Lit lit = awake.lit();
            conversationOfRuns = where.file();
            WakeId wake = awake.wake();
            Thread.ofVirtual().name("send").start(() -> {
                boolean following = false;
                try {
                    // Where the question goes is settled by now, so the user can look at another
                    // conversation, or press Stop, while the model service starts.
                    if (!modelRunsBeforeStop() || !isFollowing(wake)) {
                        showProblem(new Notice.NotDelivered());
                        changes.accept(genie -> genie.hear(new PiEvent.Settled()).withConversations(genie.conversations().withAside(Optional.empty())));
                        return;
                    }
                    // A message that joined the run in progress hears nothing here: the chat
                    // follows that run already.
                    var handle = lit.prompt(question, event -> {
                        if (chatHears(wake)) heardOfThisChatsRun(event);
                    });
                    handle.completion().whenComplete((_, _) -> done.complete(null));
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
            if (!isFollowing(wake)) return;
            logged(event);
            onLampEvent(event);
        };
    }

    /// Every event of the lamp's session, on the thread that reads them.
    private void onLampEvent(LampEvent event) {
        if (isLeftRunning(Objects.requireNonNull(lampState.get()))) return;
        if (catchUp.get() instanceof CatchUp.Holding holding) {
            if (event instanceof LampEvent.AgentStatus status) {
                catchUp.set(new CatchUp.Over());
                caughtUp(status, holding);
            } else {
                catchUp.set(new CatchUp.Holding(holding.rejoinAt(), holding.held().add(event)));
            }
            return;
        }
        // Whichever run it is, the agent asks its model again in a moment, and then finds it.
        if (event instanceof LampEvent.RunProgress progress && progress.progress() instanceof LampAgentProgress.Retrying)
            Thread.ofVirtual().name("keep model running").start(() -> {
                try {
                    keepModelRunning();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
        schedule.onLampEvent(event, Instant.now());
        history.onLampEvent(event);
        hostAccess.onLampEvent(event, Instant.now());
        Association<LampId.Run, CompletableFuture<Void>> followed = following().runsOfThisChat();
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
                    && started.run().conversation().filter(id -> currentConversation.map(id::equals).orElse(false)).isPresent() -> {
                var adopted = new CompletableFuture<Void>();
                changeFollowing(following -> following.withRunOfThisChat(started.run().id(), adopted));
                var _ = trackChatTurn(adopted);
                chatRunStarted(started.run().id());
                changes.accept(genie -> genie.withPhase(Genie.Phase.WORKING).withActivity(new Genie.Activity.Thinking()));
            }
            // Another run, such as a scheduled job's, may have added to the conversations.
            case LampEvent.RunFinished _ -> reloadConversations();
            case LampEvent.LookAtDesktop look -> changes.accept(genie -> genie.shows(look.what()));
            // How the session ends, as oillamp tells it while the lamp is put out.
            case LampEvent.Info info when sleeping() ->
                changes.accept(genie -> genie.lampSays(new Genie.Activity.LampSays(info.text())));
            case LampEvent.StepStarted step when sleeping() ->
                changes.accept(genie -> genie.lampSays(new Genie.Activity.LampSays(step.step().describe())));
            // Its session ended by itself, and the engine's process ends with it: nothing is left
            // to put out, and closing the lamp here, on the thread that reads its events, would
            // wait for that very thread. It is forgotten as one put out is, so that what it still
            // reports, late, cannot reach the genie once it woke again.
            case LampEvent.SessionStateChanged changed when changed.status().state().equals("stopped") && !sleeping() -> {
                forgetLamp(_ -> { });
                changes.accept(genie -> genie.broken(new Genie.Broke.SandboxStopped(changed.status().detail())));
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
            currentConversation = Optional.of(opened.conversationId());
        // A run's observer hears it start before it hears its progress: see LampRunHandle.
        var said = switch (changeFollowing(following -> following.chatRun() instanceof ChatRun.Answering answering
                ? following.withChatRun(new ChatRun.Answering(answering.run(), LampApiConversionUtil.saidAfter(progress.progress(), answering.saidSoFar()),
                        answering.answered() || progress.progress() instanceof LampAgentProgress.MessageFromAgentEnded))
                : following).chatRun()) {
            case ChatRun.Answering answering -> answering.saidSoFar();
            case ChatRun.Idle _ -> LampApiConversionUtil.NOTHING_SAID;
        };
        LampApiConversionUtil.chatEventFor(progress.progress(), said).ifPresent(heard -> changes.accept(genie -> genie.hear(heard)));
    }

    /// A run of this chat ended: the chat learns where the conversation now stands, and pi's ids
    /// for what was said, and the genie is ready.
    private void chatRunFinished(LampEvent.RunFinished finished) {
        LampId.Run run = finished.run().id();
        boolean answered = changeFollowing(following -> following.withChatRun(new ChatRun.Idle())).chatRun() instanceof ChatRun.Answering answering
                && answering.run().equals(run) && answering.answered();
        if (!answered && finished.outcome() != LampRunOutcome.FINISHED && !finished.answer().isBlank())
            showProblem(new Notice.Said(finished.answer()));
        Optional<LampConversation> conversation = finished.conversation().flatMap(id -> Lamp.conversation(directory, id));
        if (!answered && finished.outcome() != LampRunOutcome.FINISHED && !holdsAsLastQuestion(conversation, finished.run().prompt()))
            showProblem(new Notice.NotDelivered());
        changes.accept(genie -> genie.hear(new PiEvent.Settled()));
        if (conversation.isPresent()) {
            String file = conversation.get().file();
            String leaf = conversation.get().leaf().map(LampId.Message::value).orElse("");
            currentConversation = Optional.of(conversation.get().id());
            // The user may be reading another conversation; they stay there.
            if (where.file().equals(conversationOfRuns)) where = new Conversations.Here(file, leaf);
            PiEvent.History history = LampApiConversionUtil.history(directory, conversation.get(), leaf);
            changes.accept(genie -> genie.finishedIn(file, history));
        } else {
            changes.accept(genie -> genie.withConversations(genie.conversations().withAside(Optional.empty())));
        }
        checkOutbox();
        reloadConversations();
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

    /// What a lamp was lit with: the model service, the key and the model. The key stays in
    /// memory, as it does in the lamp's engine, and is never shown.
    private record LitWith(String service, String key, String model) {
        @Override public String toString() { return "LitWith[service=" + service + ", model=" + model + "]"; }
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
        work.execute(() -> {
            String wanted = settings.model().strip();
            Optional<LampLighter.Lit> lit = lamp();
            Optional<LitWith> was = litWith();
            Optional<WakeId> wake = wakeOf(Objects.requireNonNull(lampState.get()));
            // A lamp from elsewhere answers with the model its own configuration names.
            if (fromElsewhere || lit.isEmpty() || was.isEmpty() || wanted.isEmpty()) return;
            if (!was.get().service().equals(settings.service().strip())) return;
            // Without a key there is nothing to send: the lamp keeps the one it has.
            boolean newKey = !key.isBlank() && !was.get().key().equals(key);
            if (!newKey && wanted.equals(was.get().model())) return;
            try {
                lit.get().useModel(wanted, newKey ? Optional.of(key) : Optional.empty());
                var now = Optional.of(new LitWith(was.get().service(), newKey ? key : was.get().key(), wanted));
                lampState.updateAndGet(state -> state instanceof LampState.Awake awake && wake.equals(Optional.of(awake.wake()))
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
        work.execute(() -> tell(name, lang));
    }

    /// [#useLanguage], on the worker's thread.
    private void tell(String name, Lang lang) {
        Optional<LampLighter.Lit> lit = lamp();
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
        askWhileLighting(Lighting.Asked.PUT_OUT, () -> changes.accept(Genie::fallingAsleep));
        work.execute(() -> {
            if (lamp().isPresent())
                changes.accept(Genie::fallingAsleep);
            putOutLamp();
            changes.accept(Genie::asleep);
            reloadConversations();
        });
    }

    /// Sleeps and waits until the lamp is out, as when the app closes. Once is enough: after
    /// that, and after [#leaveRunningAndWait], it does nothing.
    public void sleepAndWait(long seconds) throws InterruptedException {
        if (work.isShutdown()) return;
        sleep();
        work.shutdown();
        work.awaitTermination(seconds, TimeUnit.SECONDS);
    }

    public boolean isAwake() { return lamp().isPresent(); }

    /// The address of the model service the genie's lamp was lit with, which it uses until it is
    /// put out; nothing while it is not lit, and for a lamp that was joined, whose service is not known.
    public Optional<String> litWithService() { return litWith().map(LitWith::service); }

    /// The desktop, while the lamp is lit.
    public Optional<Desktop> desktop() { return lamp().map(LampLighter.Lit::desktop); }

    private void putOutLamp() {
        forgetLamp(LampLighter.Lit::close);
    }

    /// Ends the lamp with `ending`, then forgets it: nothing it reports from then on is heard,
    /// and the schedule, the history and the host access learn that it is out. For a lamp put
    /// out, let go of, or gone out by itself.
    ///
    /// The genie is sleeping before the lamp is told to end: its session reports how it ends,
    /// stopped at last, while `ending` waits, and that is heard as falling asleep, not as the
    /// sandbox stopping under the genie.
    private void forgetLamp(Consumer<LampLighter.Lit> ending) {
        forgetLamp(lamp(), ending);
    }

    /// [#forgetLamp(Consumer)] for `lamp`, which may not yet be the state's, as it just ran.
    private void forgetLamp(Optional<LampLighter.Lit> lamp, Consumer<LampLighter.Lit> ending) {
        schedule.wentOut();
        var litWith = litWith();
        lampState.updateAndGet(state -> isLeftRunning(state) ? new LampState.LeftRunning(wakeOf(state).orElseGet(WakeId::next))
                : new LampState.FallingAsleep(lamp, litWith, followingIn(state), wakeOf(state).orElseGet(WakeId::next)));
        cancelAttachmentUpload();
        stopWaitingForTheModel();
        chatTurns.set(CompletableFuture.completedFuture(null));
        lamp.ifPresent(ending);
        var before = lampState.getAndUpdate(state -> state instanceof LampState.LeftRunning ? new LampState.LeftRunning(WakeId.next()) : new LampState.Asleep());
        // Messages waiting for these runs must not wait for ever: they find the genie asleep.
        var waitedFor = followingIn(Objects.requireNonNull(before)).runsOfThisChat().values();
        waitedFor.forEach(done -> done.complete(null));
        history.wentOut();
        hostAccess.wentOut();
    }

    // ─── going back in time, and other branches ───────────────────────────────────────────

    /// Brings the genie's home back to how it was at `moment`, conversations included. oillamp
    /// refuses while the sandbox runs, so a lit lamp is put out first, and the genie is left
    /// asleep. oillamp saves the home before it goes back, so this can be undone. The chat stays
    /// in its conversation if that is still there, and goes to the most recent one otherwise.
    public void goBackTo(History.Moment moment) {
        work.execute(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.GoingBack()).noNote().noProblem()));
            if (lamp().isPresent()) {
                putOutLamp();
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
        work.execute(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.MovingTo(branch))
                    .noNote().noProblem().withPlan(Optional.empty())));
            changeHome(reason -> new History.Problem.CouldNotMoveTo(branch, reason), (client, lamp) -> client.run(new CliCommand.History.Switch(lamp, new LampId.Branch(branch))));
        });
    }

    /// Resets the branch the genie lives on back to `moment`, as the user confirmed: the moments
    /// after it leave the branch, and changes no moment holds are thrown away. Nothing is saved
    /// first, so this cannot be undone. Only while the genie sleeps, as [#switchTo].
    public void reset(String moment) {
        work.execute(() -> {
            changes.accept(genie -> genie.withHistory(genie.history().withBusy(new History.Busy.Resetting())
                    .noNote().noProblem().withPlan(Optional.empty())));
            changeHome(History.Problem.CouldNotReset::new, (client, lamp) -> client.run(new CliCommand.History.Reset.Yes(lamp, new LampId.Save.Full(moment))));
        });
    }

    /// A change to the genie's home, with its lamp out, through the history's keeper.
    @FunctionalInterface
    private interface HomeChange {
        void change(LampClient client, Path lamp) throws IOException, InterruptedException, LampFailedException;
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
            showConversation(fileOrMostRecent(where.file()), where.leaf());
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
        lamp().ifPresent(lit -> Thread.ofVirtual().name("outbox").start(() -> {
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
        Optional<LampLighter.Lit> lit = lamp();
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

    private interface Transfer { void run(LampLighter.Lit lit) throws IOException, InterruptedException; }

    private void transfer(Optional<Notice> done, Transfer transfer) {
        Optional<LampLighter.Lit> lit = lamp();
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
