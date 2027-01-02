package dev.gui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.swing.SwingUtilities;

import dev.gui.desktop.Desktop;
import dev.gui.genie.GenieHomeUtil;
import dev.gui.genie.GenieRunner;
import dev.gui.genie.LampLighter;
import dev.gui.genie.OllamaCatalogue;
import dev.gui.genie.OllamaKeeper;
import dev.gui.genie.Shelf;
import dev.gui.genie.SystemLook;
import dev.gui.model.Conversation;
import dev.gui.model.Conversations;
import dev.gui.model.Genie;
import dev.gui.model.GeniesState;
import dev.gui.model.Notice;
import dev.gui.model.History;
import dev.gui.model.Home;
import dev.gui.model.HostAccess;
import dev.gui.model.LampWindow;
import dev.gui.model.Lang;
import dev.gui.model.OllamaLibrary;
import dev.gui.model.OllamaSetup;
import dev.gui.model.Palette;
import dev.gui.model.Settings;
import dev.cli.LampExitStatus;
import dev.cli.CliCommand;
import dev.lamp.Lamp;
import dev.lamp.LampFailedException;
import dev.cli.LampAguiToken;
import dev.cli.LampEvent;
import dev.cli.LampWallpaper;

import sprouts.From;
import sprouts.Tuple;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;

/// Genies: a chat app whose every conversation partner is an AI agent with a sandboxed Linux
/// desktop of its own, a "genie" living in an oillamp lamp.
///
/// It is also what oillamp's embedding API, [Lamp], was made for, used the way any application
/// would use it: this package imports `dev.lamp` and never `dev.oillamp`.
///
/// This class holds the app together, without a window; [Main] gives it one. The window draws
/// one [GeniesState] and asks for everything else through [Genies]; each genie's [GenieRunner]
/// reports what happens as changes to its genie, which are applied here, on Swing's event
/// thread, one at a time.
public final class GeniesBackend implements Genies {

    private static final Logger LOG = LoggerFactory.getLogger(GeniesBackend.class);

    /// How long closing or deleting waits for a genie's lamp to go out or be let go.
    private static final long SECONDS_TO_LET_GO_OF_A_LAMP = 180;

    /// What setting up Ollama says once the user stopped it.

    private final Var<GeniesState> state;
    private final Shelf shelf;
    private final LampLighter lighter;
    private final OllamaKeeper ollama;
    /// Asks ollama.com, Ollama's registry and GitHub about Ollama's models and Ollama itself.
    private final OllamaCatalogue catalogue;
    /// Whether ollama.com was asked for its models since Genies started.
    private boolean askedOllamaCom = false;
    /// The models Genies asked Ollama's registry about, and those it asked ollama.com for the
    /// variants of: each once. Only touched on Swing's event thread.
    private final Set<String> learnedAbout = new HashSet<>();
    private final Set<String> variantsAsked = new HashSet<>();
    /// How many models Ollama's registry is asked about at once.
    private final java.util.concurrent.Semaphore askingTheRegistry = new java.util.concurrent.Semaphore(3);
    /// The model the simple settings on show want, or nothing while they are not on show. Kept
    /// as a field for the same reason as the page: a model wanted is asked about, a moment after
    /// the user stopped typing its name.
    private final Val<String> wantedShown;
    private final javax.swing.Timer learning;
    private final Map<UUID, GenieRunner> runners = new ConcurrentHashMap<>();
    /// The threads that remove, or let go of, the lamps of genies deleted from the list. Quitting
    /// waits for them: once Genies has ended, no one would finish it.
    private final Set<Thread> partingWithLamps = ConcurrentHashMap.newKeySet();
    /// The thread setting up Ollama, while one does; only touched on Swing's event thread.
    private Optional<Thread> settingUp = Optional.empty();
    /// Whether the user stopped setting up Ollama. A download that is cut short may fail rather
    /// than notice that it was interrupted, and is no failure then.
    private volatile boolean stopping = false;
    /// Each genie's id and name. Kept as a field: when it changes, the genies are put on the
    /// shelf, and a view nobody holds would be forgotten.
    private final Val<Tuple<String>> names;
    /// The window's palette. Kept as a field for the same reason: another one is kept on the shelf.
    private final Val<Boolean> dark;
    /// The window's language and tone, kept as a field as the palette is.
    private final Val<Lang> lang;
    /// The page on show. Kept as a field for the same reason: leaving the settings keeps them.
    private final Val<GeniesState.Page> page;
    /// The place the settings on show name, or nothing while they are not on show. Kept as a
    /// field for the same reason: opening the settings, or choosing another place, asks that
    /// place for its models.
    private final Val<String> placeShown;
    /// The genie whose own model is on show and the place it names, or nothing. Kept as a field for
    /// the same reason: leaving it keeps it and has the genie answer with it, and choosing
    /// another place asks that place for its models.
    private final Val<String> modelShown;
    /// The genie whose own model was on show when it last changed, or [GeniesState#NONE]. Only
    /// touched on Swing's event thread.
    private UUID modelLeft = GeniesState.NONE;
    /// The genie whose schedule is on show, or [GeniesState#NONE]. Kept as a field for the same
    /// reason: a schedule is read from its lamp when it comes on show.
    private final Val<UUID> scheduleShown;
    /// The genie whose history is on show, or [GeniesState#NONE]. Kept as a field for the same
    /// reason: a history is read from its lamp when it comes on show.
    private final Val<UUID> historyShown;
    /// The genie whose host access is on show, or [GeniesState#NONE]. Kept as a field for the
    /// same reason: the host access is read from its lamp when it comes on show.
    private final Val<UUID> hostAccessShown;
    /// The genie whose Actions page is on show and its phase, or nothing. Kept as a field for the
    /// same reason: its home is looked for when the page comes on show, and again as the genie
    /// wakes, which makes it the first time.
    private final Val<String> actionsShown;
    /// Where the user's documents are, where a genie's folders are linked unless they pick another.
    private final Path documents;
    /// The lamps from elsewhere the user removed, which Genies does not take in again when it
    /// finds them lit. Only touched on Swing's event thread.
    private Tuple<Path> removedLamps;
    /// How often Genies looks for lamps lit elsewhere. Each look starts oillamp's engine once,
    /// which asks podman, so not more often than this.
    private static final Duration LOOKING_FOR_LAMPS_EVERY = Duration.ofMinutes(1);
    /// The thread that looks for lamps now and then, until Genies quits.
    private volatile Optional<Thread> lookingForLamps = Optional.empty();

    GeniesBackend(Var<GeniesState> state, Shelf shelf, LampLighter lighter, OllamaKeeper ollama) {
        this(state, shelf, lighter, ollama, GenieHomeUtil.documents(name -> Optional.ofNullable(System.getenv(name))));
    }

    GeniesBackend(Var<GeniesState> state, Shelf shelf, LampLighter lighter, OllamaKeeper ollama, Path documents) {
        this.state = state;
        this.shelf = shelf;
        this.lighter = lighter;
        this.ollama = ollama;
        this.catalogue = new OllamaCatalogue(shelf.ollamaLibrary(), shelf.ollamaHeaders());
        this.documents = documents;
        this.removedLamps = shelf.removedLamps();
        this.names = state.viewAs(Tuple.classTyped(String.class),
                it -> it.genies().mapTo(String.class, genie -> genie.id() + " " + genie.name()));
        Viewable.cast(names).onChange(From.ALL, _ -> keepGenies());
        // The palette is kept as soon as the user picks another: a dark or a light one, for the
        // tone alone says which of either, and changing that picks no palette.
        this.dark = state.viewAs(Boolean.class, it -> it.palette().isDark());
        Viewable.cast(dark).onChange(From.ALL, _ -> keepPalette());
        // So are the language and tone, and the awake genies are told to answer in them.
        this.lang = state.viewAs(Lang.class, GeniesState::lang);
        Viewable.cast(lang).onChange(From.ALL, it -> {
            keepLang(it.oldValue().orElse(state.get().lang()), it.currentValue().orElse(state.get().lang()));
            tellTheGeniesTheLanguage();
        });
        // The settings are kept however the user leaves them: with Done, or by clicking a genie.
        this.page = state.viewAs(GeniesState.Page.class, GeniesState::page);
        // Shown, they look again whether Ollama is there, and what it has.
        Viewable.cast(page).onChange(From.ALL, it -> {
            if (it.currentValue().orElseNull() != GeniesState.Page.SETTINGS) {
                keepSettings();
                useTheSettingsModel();
            }
            else {
                lookForOllama();
                if (!askedOllamaCom) lookForNewModels();
            }
        });
        this.wantedShown = state.viewAsString(it -> it.page() == GeniesState.Page.SETTINGS && !it.advanced() ? it.ollama().wanted().strip() : "");
        // Not every beginning of a name the user pauses on, such as "qw": only a model offered,
        // or one named with its tag.
        this.learning = new javax.swing.Timer(600, _ -> {
            String wanted = wantedShown.get();
            if (wanted.contains(":") || state.get().ollama().offered().any(wanted::equalsIgnoreCase)) learnAbout(wanted);
        });
        learning.setRepeats(false);
        Viewable.cast(wantedShown).onChange(From.ALL, _ -> learning.restart());
        this.placeShown = state.viewAsString(it -> it.page() == GeniesState.Page.SETTINGS ? it.settings().place().name() : "");
        Viewable.cast(placeShown).onChange(From.ALL, it -> {
            if (!it.currentValue().orElse("").isEmpty()) lookUpModels(state.get().settings());
        });
        this.modelShown = state.viewAsString(it ->
            it.page() == GeniesState.Page.HOST_ACCESS && it.accessTab() == GeniesState.AccessTab.MODEL && !it.genie().fromElsewhere()
                ? it.selected() + " " + it.genie().ownModel().map(own -> own.place().name()).orElse("")
                : "");
        Viewable.cast(modelShown).onChange(From.ALL, it -> {
            String shown = it.currentValue().orElse("");
            UUID now = shown.isEmpty() ? GeniesState.NONE : UUID.fromString(shown.substring(0, shown.indexOf(' ')));
            UUID left = modelLeft;
            modelLeft = now;
            if (!left.equals(GeniesState.NONE) && !left.equals(now)) useOwnModel(left);
            // As on the settings page: what Ollama has, and whether it runs, may have changed.
            if (!now.equals(GeniesState.NONE) && !now.equals(left)) lookForOllama();
            if (!shown.endsWith(" ") && !now.equals(GeniesState.NONE)) lookUpModels(state.get().settingsFor(now));
        });
        this.scheduleShown = state.viewAs(UUID.class, it -> it.page() == GeniesState.Page.SCHEDULE ? it.selected() : GeniesState.NONE);
        Viewable.cast(scheduleShown).onChange(From.ALL, it -> {
            UUID shown = it.currentValue().orElse(GeniesState.NONE);
            if (!shown.equals(GeniesState.NONE)) runner(shown).schedule().read();
        });
        this.historyShown = state.viewAs(UUID.class, it -> it.page() == GeniesState.Page.HISTORY ? it.selected() : GeniesState.NONE);
        Viewable.cast(historyShown).onChange(From.ALL, it -> {
            UUID shown = it.currentValue().orElse(GeniesState.NONE);
            // The schedule too, whose jobs give their runs' moments their titles.
            if (!shown.equals(GeniesState.NONE)) {
                // When it saves first: until the moments are read, the page says it is reading.
                runner(shown).history().readSettings();
                runner(shown).history().read();
                runner(shown).schedule().read();
            }
        });
        this.hostAccessShown = state.viewAs(UUID.class, it -> it.page() == GeniesState.Page.HOST_ACCESS ? it.selected() : GeniesState.NONE);
        Viewable.cast(hostAccessShown).onChange(From.ALL, it -> {
            UUID shown = it.currentValue().orElse(GeniesState.NONE);
            if (!shown.equals(GeniesState.NONE)) runner(shown).hostAccess().read();
        });
        this.actionsShown = state.viewAsString(it -> it.page() != GeniesState.Page.ACTIONS ? ""
                : it.find(it.selected()).map(genie -> genie.id() + " " + genie.phase()).orElse(""));
        Viewable.cast(actionsShown).onChange(From.ALL, _ -> {
            GeniesState now = state.get();
            if (now.page() == GeniesState.Page.ACTIONS && now.find(now.selected()).isPresent())
                readHome(now.selected(), Tuple.of(String.class));
        });
    }

    /// The tone Genies starts in when the user has not chosen one: technical when oillamp's
    /// `gui` command asks for it, playful otherwise (as the packaged app starts).
    static Lang.Tone defaultTone(Function<String, Optional<String>> environment) {
        return environment.apply(CliCommand.Gui.TONE_VARIABLE)
                .map(it -> it.strip().toUpperCase(Locale.ROOT))
                .map(it -> it.equals("TECHNICAL") ? Lang.Tone.TECHNICAL : Lang.Tone.PLAYFUL)
                .orElse(Lang.Tone.PLAYFUL);
    }

    /// The app as it is on the shelf, without a window. See [Genies#open].
    ///
    /// @param lighter     lights the genies' lamps
    /// @param environment the environment Genies was started from, by variable
    /// @param desktop     whether the desktop is dark or light, and the language it speaks, for
    ///                    the palette and the language until the user picks them
    /// @param ollama      finds, installs and starts Ollama
    static GeniesBackend open(
        final Shelf shelf,
        final ErrorLog errors,
        final LampLighter lighter,
        final Function<String, Optional<String>> environment,
        final SystemLook desktop,
        final OllamaKeeper ollama
    ) {
        Optional<String> environmentKey = environment.apply(Settings.KEY_VARIABLE).filter(key -> !key.isBlank());
        // The first time, the genies' model is where this computer has one: Ollama, if it is
        // installed; otherwise Eden AI, if a key for it was found; otherwise Ollama, which
        // Genies installs then.
        Settings settings = shelf.hasSettings() ? shelf.settings()
                : shelf.settings().withPlace(ollama.program().isEmpty() && environmentKey.isPresent()
                                             ? Settings.Place.EDEN_AI : Settings.Place.THIS_MACHINE);
        Palette palette = shelf.paletteOr(desktop);
        Lang lang = shelf.langOr(desktop, defaultTone(environment));
        GeniesBackend app = new GeniesBackend(Var.of(GeniesState.of(shelf.genies(), settings, environmentKey).withPalette(palette).withLang(lang)),
                                shelf, lighter, ollama, GenieHomeUtil.documents(environment));
        errors.showIn(trouble -> SwingUtilities.invokeLater(() -> app.state.update(it -> it.withTrouble(trouble))));
        // The tree of conversations under each genie is there before any genie wakes, and so is
        // whether it may reach this computer, which its card says. A genie left running when
        // Genies last closed is awake again.
        app.state.get().genies().forEach(genie -> {
            app.runner(genie.id()).reloadConversations();
            app.runner(genie.id()).hostAccess().read();
            app.rejoin(genie.id());
        });
        app.lookForOllama();
        // Without genies, Genies opens on the settings, which then ask ollama.com at once, as
        // they do whenever they come on show.
        if (app.state.get().page() == GeniesState.Page.SETTINGS) SwingUtilities.invokeLater(app::lookForNewModels);
        // What ollama.com offered when it was last asked, until it is asked again.
        Thread.ofVirtual().name("read the models kept").start(() -> {
            OllamaLibrary kept = app.catalogue.kept(OllamaLibrary.BUILT_IN);
            SwingUtilities.invokeLater(() -> app.state.update(it -> it.ollama().library().source() != OllamaLibrary.Source.BUILT_IN ? it
                : it.withOllama(it.ollama().withLibrary(it.ollama().library().withOffers(kept.offers(), kept.source(), kept.fetched())))));
        });
        // Lamps someone lit elsewhere, now and then, from the first moment on.
        app.lookingForLamps = Optional.of(Thread.ofVirtual().name("look for lamps now and then").start(() -> {
            try {
                while (true) {
                    SwingUtilities.invokeLater(app::lookForLamps);
                    Thread.sleep(LOOKING_FOR_LAMPS_EVERY);
                }
            } catch (InterruptedException quitting) {
                // Genies quits.
            }
        }));
        return app;
    }

    // ─── actions ───────────────────────────────────────────────────────────────────────────

    @Override public Var<GeniesState> state() { return state; }

    @Override public Path errorLog() { return shelf.errorLog(); }

    /// A new genie wakes at once, as a new chat is ready at once elsewhere.
    @Override public void newGenie() {
        Genie genie = Genie.named(state.get().freshName());
        state.update(From.VIEW, it -> it.add(genie));
        wake(genie.id());
    }

    /// A lamp from elsewhere whose directory is gone is not woken: lighting it would make a new,
    /// empty lamp where the user's own was. The genie says that it is gone instead.
    @Override public void wake(UUID id) {
        lookForTheLampOf(id);
        if (state.get().find(id).map(it -> it.lampGone() || it.hostAccess().busy()).orElse(false)) return;
        // It would wake with what its lamp has, not with what its access page shows: the page
        // says so, and the user saves or discards the changes first.
        var unsaved = state.get().find(id).filter(it -> asleep(id) && it.hostAccess().lamp()).map(it -> it.hostAccess().unsaved()).orElse(Tuple.of(GeniesState.AccessTab.class));
        if (!unsaved.isEmpty()) {
            state.update(From.VIEW, it -> it.update(id, genie -> genie.withHostAccess(genie.hostAccess().withWakeWaiting(true)))
                .select(id).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(unsaved.first()));
            return;
        }
        GeniesState now = state.get();
        // The model the genie uses: its own, or the one every genie shares.
        Settings settings = now.settingsFor(id);
        boolean own = now.find(id).flatMap(Genie::ownModel).isPresent();
        Optional<String> problem = now.settingsProblem(id);
        Optional<String> key = settings.keyFrom(now.environmentKey());
        if (problem.isPresent() || key.isEmpty()) {
            // A problem with the settings is worded already, in the language Genies speaks now.
            Notice why = problem.<Notice>map(Notice.Said::new).orElse(new Notice.NoModelKey());
            state.update(From.VIEW, it -> {
                GeniesState noted = it.update(id, genie -> genie.withTranscript(genie.transcript().problem(why)));
                // The problem is in the genie's own model, which its model page sets, or in the shared settings.
                return own ? noted.select(id).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MODEL)
                           : noted.withPage(GeniesState.Page.SETTINGS);
            });
            return;
        }
        // It starts in less time than a lamp does.
        startOllamaFor(id);
        // A new genie's lamp gets the wallpaper of the palette the user picked, the dark waves or
        // the light ones, and keeps it. The lamp on its panel, oillamp's own default, never. Their
        // background colours are the night of Palette.DARK and of Palette.LIGHT, so the desktop
        // fades out into the colour of the window around it.
        LampWallpaper wallpaper = now.palette().isDark()
                                    ? LampWallpaper.WAVES_DARK
                                    : LampWallpaper.WAVES_LIGHT;
        if (asleep(id)) state.update(From.VIEW, it -> it.update(id, Genie::waking));
        now.find(id).ifPresent( genie ->
                    runner(id)
                    .wake(
                        genie.name(),
                        now.lang(),
                        settings,
                        key.get(),
                        wallpaper,
                        conversationShown(genie),
                        leafShown(genie)
                    )
                );
    }

    @Override public void goTo(UUID id, String conversation, String leaf) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty()) return;
        state.update(From.VIEW, it -> it.select(id));
        switch (genie.get().phase()) {
            // Conversations are read from the lamp, so a sleeping or waking genie's can be read too,
            // and a working genie's answer is kept aside while the user reads another.
            case READY, WORKING, ASLEEP, BROKEN, WAKING -> {
                state.update(From.VIEW, it -> it.update(id, g -> g.withConversations(g.conversations().withOverview(false))));
                runner(id).goToConversation(conversation, leaf);
            }
            // The tree does not move while the genie falls asleep.
            case FALLING_ASLEEP -> { }
        }
    }

    @Override public void startAfresh(UUID id) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty()) return;
        // From any of the genie's pages, such as its actions, to the new conversation.
        state.update(From.VIEW, it -> it.select(id).withPage(GeniesState.Page.CHAT));
        if (genie.get().phase() != Genie.Phase.WORKING) {
            state.update(From.VIEW, it -> it.update(id, g -> g.withConversations(g.conversations().withOverview(false))));
            runner(id).startAfresh();
        }
    }

    @Override public void forget(UUID id, String conversation) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty()) return;
        // A sleeping genie that was in it wakes in its newest conversation instead; an awake one
        // is moved to a new conversation by its runner first.
        if (!genie.get().phase().isAwake() && genie.get().conversations().here().file().equals(conversation))
            state.update(From.VIEW, it -> it.update(id, sleeping -> sleeping.withConversations(
                    sleeping.conversations().withHere(Conversations.Here.UNKNOWN))));
        runner(id).forgetConversation(conversation);
    }

    @Override public void askInstead(String question, String text) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> askInstead(question, text));
            return;
        }
        Genie genie = state.get().genie();
        Genie changed = genie.askInstead(question, text);
        if (changed.equals(genie)) return;
        state.update(From.VIEW, it -> it.update(genie.id(), _ -> changed));
        runner(genie.id()).askInstead(question, text.strip());
    }

    @Override public void sleep(UUID id) {
        Optional.ofNullable(runners.get(id)).ifPresent(GenieRunner::sleep);
    }

    @Override public void attachImage(UUID id, java.awt.Image image) {
        prepareAttachment(id, () -> dev.gui.genie.ChatAttachments.prepare(image));
    }

    @Override public void attachFile(UUID id, Path file) {
        prepareAttachment(id, () -> dev.gui.genie.ChatAttachments.prepare(file));
    }

    @FunctionalInterface
    private interface PrepareAttachment {
        dev.gui.model.ChatAttachment.Draft prepare() throws IOException;
    }

    private void prepareAttachment(UUID id, PrepareAttachment source) {
        SwingUtilities.invokeLater(() -> state.get().find(id).ifPresent(genie -> {
            var draft = genie.draftImages();
            if (draft.sending()) return;
            if (draft.items().size() + draft.preparing() >= dev.gui.genie.ChatAttachments.MAX_COUNT) {
                if (!draft.limitReached()) changeDraftImages(id, current -> new Genie.DraftImages(
                    current.items(), current.preparing(), false, true));
                return;
            }
            changeDraftImages(id, current -> new Genie.DraftImages(current.items(), current.preparing() + 1, false, current.limitReached()));
            Thread.ofVirtual().name("prepare chat attachment").start(() -> {
                try {
                    var imageFile = source.prepare();
                    SwingUtilities.invokeLater(() -> changeDraftImages(id, current -> new Genie.DraftImages(
                        current.items().add(imageFile), current.preparing() - 1, current.sending(), current.limitReached())));
                } catch (IOException | RuntimeException failed) {
                    LOG.warn("Could not prepare a chat attachment for genie {}", id, failed);
                    SwingUtilities.invokeLater(() -> state.update(From.VIEW, it -> it.update(id, g -> {
                        var current = g.draftImages();
                        return g.withDraftImages(new Genie.DraftImages(current.items(), current.preparing() - 1, current.sending(), current.limitReached()))
                            .withTranscript(g.transcript().problem(new Notice.ChatAttachmentFailed()));
                    })));
                }
            });
        }));
    }

    @Override public void removeAttachment(UUID id, UUID attachment) {
        SwingUtilities.invokeLater(() -> changeDraftImages(id, draft -> draft.sending() ? draft :
            new Genie.DraftImages(draft.items().removeIf(it -> it.id().equals(attachment)), draft.preparing(), false, false)));
    }

    private void changeDraftImages(UUID id, java.util.function.UnaryOperator<Genie.DraftImages> change) {
        state.update(From.VIEW, it -> it.update(id, genie -> genie.withDraftImages(change.apply(genie.draftImages()))));
    }

    /// Waits one turn of Swing's event thread first: a text field hands its latest text to the
    /// draft on the next turn, so a message sent in the same turn as the last keystroke or a
    /// paste would lose it.
    @Override public void send() {
        SwingUtilities.invokeLater(this::sendDraft);
    }

    private void sendDraft() {
        Genie genie = state.get().genie();
        if (!genie.canSend()) return;
        String text = genie.draft().strip();
        var images = genie.draftImages();
        if (images.items().isEmpty()) {
            state.update(From.VIEW, it -> it.update(genie.id(), Genie::send));
            runner(genie.id()).sendMessage(text);
            return;
        }
        changeDraftImages(genie.id(), current -> new Genie.DraftImages(current.items(), current.preparing(), true, false));
        String question = text.isBlank() ? state.get().lang().CHAT().SENT_ATTACHMENTS() : text;
        runner(genie.id()).sendWithAttachments(genie.draft(), question, images.items());
    }

    @Override public void stop(UUID id) {
        Optional.ofNullable(runners.get(id)).ifPresent(GenieRunner::stopAnswering);
    }

    /// The genie leaves the window at once; its lamp is put out and removed in the background.
    ///
    /// A lamp from elsewhere is not Genies' to remove: Genies lets go of it, leaving it running
    /// if it runs, and it stays where it is, as it is. Genies then does not take it in again when
    /// it finds it lit, unless the user adds it by hand.
    @Override public void delete(UUID id) {
        Path lamp = lampOf(id);
        boolean fromElsewhere = state.get().find(id).map(Genie::fromElsewhere).orElse(false);
        GenieRunner runner = runners.remove(id);
        state.update(From.VIEW, it -> it.remove(id));
        if (fromElsewhere) {
            removedLamps = removedLamps.remove(lamp).add(lamp);
            keepRemovedLamps();
            if (runner != null) partWithALamp("let go of a lamp", () -> {
                try {
                    runner.leaveRunningAndWait(SECONDS_TO_LET_GO_OF_A_LAMP);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            return;
        }
        partWithALamp("delete genie", () -> {
            try {
                if (runner != null) runner.sleepAndWait(SECONDS_TO_LET_GO_OF_A_LAMP);
                if (!Files.exists(lamp)) return;
                lighter.client().run(new CliCommand.Remove.Yes(Tuple.of(Path.class).add(lamp)));
            } catch (LampFailedException refused) {
                report(new IOException("could not remove the lamp at " + lamp + ": " + refused.problem().whatHappened(), refused));
            } catch (IOException | InterruptedException failed) {
                report(new IOException("could not remove the lamp at " + lamp, failed));
            }
        });
    }

    private void partWithALamp(String threadName, Runnable parting) {
        Thread thread = Thread.ofVirtual().name(threadName).unstarted(() -> {
            try {
                parting.run();
            } finally {
                partingWithLamps.remove(Thread.currentThread());
            }
        });
        partingWithLamps.add(thread);
        thread.start();
    }

    // ─── lamps from elsewhere ──────────────────────────────────────────────────────────────

    /// A listed lamp from elsewhere whose directory is gone says so, instead of seeming asleep,
    /// and is asleep again once its directory is back.
    ///
    /// Each lamp found lit that Genies does not know yet joins the list, after Genies' own, and
    /// Genies joins its session. Only the lamps the user removed are left out, and Genies' own
    /// lamps on the shelf. A genie asleep in the list whose lamp runs is joined: one someone lit
    /// since, with `oillamp at`, or one of Genies' own that a Genies left running as it closed
    /// while the lamp was still starting, once that lamp runs. Off Swing's event thread. When it
    /// cannot be found out, as without podman, nothing changes: Genies says so when a genie wakes,
    /// and this is asked again.
    @Override public void lookForLamps() {
        Map<UUID, Path> elsewhere = new HashMap<>();
        for (Genie genie : state.get().genies()) genie.elsewhere().ifPresent(lamp -> elsewhere.put(genie.id(), lamp));
        Thread.ofVirtual().name("look for lamps").start(() -> {
            // Whether each listed lamp from elsewhere is still where it was, or back there.
            Map<UUID, Boolean> gone = new HashMap<>();
            elsewhere.forEach((id, lamp) -> gone.put(id, !Files.isDirectory(lamp)));
            SwingUtilities.invokeLater(() -> gone.forEach(this::lampFound));
            try {
                List<Path> lit = lighter.running();
                SwingUtilities.invokeLater(() -> {
                    for (Path lamp : lit) {
                        Path found = lamp.toAbsolutePath().normalize();
                        Optional<Genie> asleep = listedAt(found).filter(it -> it.phase() == Genie.Phase.ASLEEP);
                        if (asleep.isPresent()) rejoin(asleep.get().id());
                        if (known(found) || removedLamps.contains(found)) continue;
                        take(found, false);
                    }
                });
            } catch (IOException unknown) {
                // Asked again next time.
                LOG.debug("Could not find out which lamps are lit", unknown);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Looks whether the directory of the genie's lamp from elsewhere is there, now, and has the
    /// genie say so. A lamp of Genies' own is on its shelf, and made when the genie first wakes.
    private void lookForTheLampOf(UUID id) {
        state.get().find(id).flatMap(Genie::elsewhere).ifPresent(lamp -> lampFound(id, !Files.isDirectory(lamp)));
    }

    /// The genie's lamp was looked for, and found `gone` or there. Nothing changes for a genie
    /// that says so already.
    private void lampFound(UUID id, boolean gone) {
        if (state.get().find(id).filter(genie -> genie.withLampGone(gone) != genie).isPresent())
            state.update(From.VIEW, it -> it.update(id, genie -> genie.withLampGone(gone)));
    }

    /// A lamp the user picked joins the list, and is shown; Genies joins its session if it is lit.
    /// One already in the list is shown. A removed one is no longer.
    @Override public void addLamp(Path directory) throws IOException {
        Path lamp = directory.toAbsolutePath().normalize();
        Lang words = state.get().lang();
        if (lamp.startsWith(shelf.root().toAbsolutePath().normalize()))
            throw new IOException(words.DIALOGS().IS_ALREADY_A_GENIES_LAMP(lamp.toString()));
        if (!Files.isDirectory(lamp.resolve(".oillamp")) && !Files.isRegularFile(lamp.resolve("oillamp.toml")))
            throw new IOException(words.DIALOGS().IS_NO_LAMP(lamp.toString()));
        removedLamps = removedLamps.remove(lamp);
        keepRemovedLamps();
        Optional<Genie> listed = state.get().genies().stream().filter(it -> lampOf(it.id()).equals(lamp)).findFirst();
        if (listed.isPresent()) state.update(From.VIEW, it -> it.select(listed.get().id()));
        else take(lamp, true);
    }

    /// Whether `lamp` is a genie's lamp already, or one on the shelf, whose genie was deleted
    /// while its lamp went on running.
    private boolean known(Path lamp) {
        if (lamp.startsWith(shelf.root().toAbsolutePath().normalize())) return true;
        return listedAt(lamp).isPresent();
    }

    /// The genie in the list whose lamp is `lamp`, an absolute and normal path.
    private Optional<Genie> listedAt(Path lamp) {
        return state.get().genies().stream().filter(it -> lampOf(it.id()).toAbsolutePath().normalize().equals(lamp)).findFirst();
    }

    /// Takes the lamp in `directory` in as a genie, and reads what a sleeping genie shows; joins
    /// its session if it is lit.
    ///
    /// @param shown whether the window shows it then, as when the user picked it
    private void take(Path directory, boolean shown) {
        Genie genie = Genie.elsewhere(UUID.randomUUID(), directory).withConversations(Conversations.NONE.withFolded(true));
        state.update(From.VIEW, it -> shown ? it.add(genie) : it.found(genie));
        runner(genie.id()).reloadConversations();
        runner(genie.id()).hostAccess().read();
        rejoin(genie.id());
    }

    private void keepRemovedLamps() {
        try {
            shelf.keepRemovedLamps(removedLamps);
        } catch (IOException failed) {
            report(new IOException("could not keep the removed lamps in " + shelf.root(), failed));
        }
    }

    @Override public void giveFile(UUID id, Path file) { runner(id).giveFile(file); }

    @Override public void saveOutboxFile(UUID id, String name, Path target) { runner(id).saveOutboxFile(name, target); }
    @Override public CompletableFuture<Path> fetchOutboxFile(UUID id, String name) { return runner(id).fetchOutboxFile(name); }
    @Override public void removeOutboxFile(UUID id, String name) { runner(id).removeOutboxFile(name); }

    // ─── the home ──────────────────────────────────────────────────────────────────────────

    /// A folder deleted since it was shown leaves the tree as it was, until its parent is read again.
    @Override public void readHome(UUID id, Tuple<String> folder) {
        Path lamp = lampOf(id);
        Thread.ofVirtual().name("read home").start(() -> {
            Optional<Path> where = GenieHomeUtil.home(lamp);
            Optional<Home.Folder> read = Optional.empty();
            try {
                if (where.isPresent()) read = Optional.of(GenieHomeUtil.read(where.get(), folder));
            } catch (IOException gone) {
                // Deleted, or made a link, since it was shown.
                LOG.debug("Could not read the folder {} of a genie's home", folder, gone);
            }
            Optional<Home.Folder> fresh = read;
            SwingUtilities.invokeLater(() -> state.update(it -> it.update(id, genie -> genie.withHome(
                    fresh.map(found -> genie.home().withRead(where, folder, found))
                         .orElseGet(() -> genie.home().read() && genie.home().where().equals(where) ? genie.home() : Home.at(where))))));
        });
    }

    @Override public Optional<Path> folderOf(UUID id, Tuple<String> folder) {
        return GenieHomeUtil.home(lampOf(id)).flatMap(home -> GenieHomeUtil.folder(home, folder));
    }

    @Override public Home.Link link(UUID id, Tuple<String> folder, Path into, String name) throws IOException {
        Lang words = state.get().lang();
        String genie = state.get().find(id).map(Genie::name).orElse(words.HOME_FOLDERS().UNNAMED());
        Path home = GenieHomeUtil.home(lampOf(id))
                .orElseThrow(() -> new IOException(words.HOME_FOLDERS().HAS_NO_HOME_YET(genie)));
        Path target = GenieHomeUtil.folder(home, folder)
                .orElseThrow(() -> new IOException(words.HOME_FOLDERS().ITS_HOME_HAS_NO_FOLDER(genie, String.join("/", folder))));
        return GenieHomeUtil.link(target, into, name);
    }

    @Override public void showInFileManager(UUID id, Tuple<String> folder) {
        folderOf(id, folder).ifPresent(shown -> Thread.ofVirtual().name("show in file manager").start(() -> {
            try {
                GenieHomeUtil.showInFileManager(shown);
            } catch (IOException failed) {
                report(new IOException("could not open " + shown + " in the file manager", failed));
            }
        }));
    }

    @Override public void openInBrowser(URI link) {
        Thread.ofVirtual().name("open in browser").start(() -> {
            try {
                GenieHomeUtil.openInBrowser(link);
            } catch (IOException failed) {
                report(new IOException("could not open " + link + " in the browser", failed));
            }
        });
    }

    @Override public void open(UUID id, LampWindow window, Consumer<String> whenNot) {
        runner(id).open(window, why -> SwingUtilities.invokeLater(() -> whenNot.accept(why)));
    }

    @Override public Path documents() { return documents; }

    // ─── the schedule ──────────────────────────────────────────────────────────────────────

    @Override public void saveJob(UUID id) {
        state.get().find(id).ifPresent(genie -> genie.schedule().draft().ifPresent(draft -> {
            ZoneId zone = genie.schedule().zone();
            runner(id).schedule().save(draft, LocalDateTime.now(zone), zone);
        }));
    }

    @Override public void removeJob(UUID id, String job) { runner(id).schedule().remove(job); }

    @Override public void switchJob(UUID id, String job, boolean on) { runner(id).schedule().switchJob(job, on); }

    @Override public void pauseSchedule(UUID id, boolean paused) { runner(id).schedule().pause(paused); }

    @Override public void stopRun(UUID id, String run) {
        Optional.ofNullable(runners.get(id)).ifPresent(runner -> runner.stopRun(run));
    }

    // ─── the history ───────────────────────────────────────────────────────────────────────

    @Override public void save(UUID id, String message) { runner(id).history().save(message); }

    /// Not while the genie wakes, falls asleep or works, which going back would cut short. Waking it again
    /// afterwards waits until it went back: the runner does one thing after the other.
    @Override public void goBack(UUID id, String moment) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty() || genie.get().phase().isBetween() || genie.get().phase() == Genie.Phase.WORKING) return;
        Optional<History.Moment> target = genie.get().history().find(moment);
        if (target.isEmpty()) return;
        runner(id).goBackTo(target.get());
        if (genie.get().phase().isAwake()) wake(id);
    }

    /// Not while the genie is awake or waking: its lamp read the file as it woke.
    @Override public void autosave(UUID id, History.Autosave wanted) {
        if (asleep(id)) runner(id).history().autosave(wanted);
    }

    /// Not while the genie is awake or waking, as [#autosave].
    @Override public void maxGrowth(UUID id, double gb) {
        if (asleep(id)) runner(id).history().maxGrowth(gb);
    }

    /// Not while the genie is awake or waking: oillamp deletes moments only from a lamp that is out.
    @Override public void planPruning(UUID id) {
        if (asleep(id)) runner(id).history().planPruning();
    }

    @Override public void prune(UUID id) {
        if (asleep(id)) runner(id).history().prune();
    }

    @Override public void startBranch(UUID id, String name, String moment) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty() || genie.get().history().branchNameProblem(name, state.get().lang()).isPresent()) return;
        runner(id).history().startBranch(name, moment);
    }

    /// Not while the genie is awake or waking: moving it changes its home, which oillamp refuses
    /// under a running sandbox. Unlike going back, the app does not put the genie to sleep for
    /// it: the user moves a genie that sleeps, and wakes it on its new branch.
    @Override public void switchBranch(UUID id, String branch) {
        if (asleep(id)) runner(id).switchTo(branch);
    }

    @Override public void planDeletingBranch(UUID id, String branch) { runner(id).history().planDeletingBranch(branch); }

    @Override public void deleteBranch(UUID id, String branch) { runner(id).history().deleteBranch(branch); }

    /// Not while the genie is awake or waking, as [#switchBranch].
    @Override public void planReset(UUID id, String moment) {
        if (asleep(id)) runner(id).history().planReset(moment);
    }

    @Override public void reset(UUID id, String moment) {
        if (asleep(id)) runner(id).reset(moment);
    }

    /// Whether the genie sleeps, or broke: its lamp is out, and its file and home can change.
    private boolean asleep(UUID id) {
        Optional<Genie> genie = state.get().find(id);
        return genie.isPresent() && !genie.get().phase().isAwake() && !genie.get().phase().isBetween();
    }

    // ─── the host access ───────────────────────────────────────────────────────────────────

    /// A save sends only the active tab's edits. The lamp reads the config when it wakes.
    private boolean canSaveAccess(UUID id, HostAccess access) {
        return access.lamp() && !access.busy() && asleep(id);
    }

    /// Saves only the Host tab.
    @Override public void saveHostAccess(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (canSaveAccess(id, access) && access.draft().hostAccessMistake().isEmpty())
            saveAccess(id, access, access.saved().withHostAccessOf(access.draft()));
    }

    /// As [#saveHostAccess], for the tables of the Web part alone: `[web]` and `[network]`.
    @Override public void saveWeb(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (canSaveAccess(id, access) && access.draft().webMistake().isEmpty())
            saveAccess(id, access, access.saved().withWebOf(access.draft()));
    }

    /// As [#saveHostAccess], for the MCP part alone: the lamp's own MCP servers, and the tokens
    /// the user pasted for them, which Genies keeps itself.
    @Override public void saveMcp(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (canSaveAccess(id, access) && access.draft().mcpMistake().isEmpty())
            saveAccess(id, access, access.saved().withMcpServers(access.draft().mcpServers()));
    }

    /// As [#saveHostAccess], for the AG-UI part alone: `[agui]`.
    @Override public void saveAgui(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (canSaveAccess(id, access) && access.draft().aguiMistake().isEmpty())
            saveAccess(id, access, access.saved().withAgui(access.draft().agui()));
    }

    /// As [#saveHostAccess], for the ACP part alone: `[acp]`.
    @Override public void saveAcp(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (canSaveAccess(id, access))
            saveAccess(id, access, access.saved().withAcp(access.draft().acp()));
    }

    @Override public void addAguiLogin(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        HostAccess.AguiLogin form = access.aguiLogin();
        if (!asleep(id) || access.aguiWay() != HostAccess.AguiWay.LOGIN || !form.ready(access.draft().agui())) return;
        state.update(From.VIEW, it -> it.update(id, genie -> genie.withHostAccess(genie.hostAccess().withAguiLogin(form.makingIt()))));
        Thread.ofVirtual().name("make an AG-UI login").start(() -> {
            LampAguiToken.Login login = LampAguiToken.Login.of(form.username(), form.password());
            SwingUtilities.invokeLater(() -> state.update(From.VIEW, it -> it.update(id, genie -> {
                HostAccess now = genie.hostAccess();
                if (!now.aguiLogin().making()) return genie;
                HostAccess.Agui agui = now.draft().agui();
                HostAccess.Rules draft = agui.hasLogin(login.username()) ? now.draft() : now.draft().withAgui(agui.withLogin(login));
                return genie.withHostAccess(now.withDraft(draft).withAguiLogin(HostAccess.AguiLogin.EMPTY));
            })));
        });
    }

    /// Every part at once. A wake that waited for the changes follows once they are saved.
    @Override public void saveAllAccess(UUID id) {
        HostAccess access = state.get().find(id).orElseThrow().hostAccess();
        if (!canSaveAccess(id, access) || access.unsavedMistake().isPresent()) return;
        boolean wakeAfter = access.wakeWaits();
        if (access.saved().equals(access.draft())) return;
        state.update(From.VIEW, it -> it.update(id, genie -> genie.withHostAccess(genie.hostAccess().withBusy(true).noProblem())));
        runner(id).hostAccess().save(access.saved(), access.draft(), saved -> {
            if (saved && wakeAfter) SwingUtilities.invokeLater(() -> wake(id));
        });
    }

    @Override public void discardAndWake(UUID id) {
        state.update(From.VIEW, it -> it.update(id, genie -> genie.withHostAccess(genie.hostAccess().withoutChanges())));
        wake(id);
    }

    /// One part. A wake that waited follows if this saves the last of the changes.
    private void saveAccess(UUID id, HostAccess access, HostAccess.Rules wanted) {
        if (access.saved().equals(wanted)) return;
        boolean wakeAfter = access.wakeWaits() && wanted.equals(access.draft());
        state.update(From.VIEW, it -> it.update(id, genie -> genie.withHostAccess(genie.hostAccess().withBusy(true).noProblem())));
        runner(id).hostAccess().save(access.saved(), wanted, saved -> {
            if (saved && wakeAfter) SwingUtilities.invokeLater(() -> wake(id));
        });
    }

    @Override public void decidePermission(UUID id, String question, boolean allowed) { runner(id).decidePermission(question, allowed); }

    /// While the genie wakes or falls asleep, the chat stays where it is, as the tree does.
    @Override public void openConversation(UUID id, String conversation) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty()) return;
        state.update(From.VIEW, it -> it.select(id).withPage(GeniesState.Page.CHAT));
        if (!genie.get().phase().isBetween()) runner(id).openConversation(conversation);
    }

    /// Leaving the page keeps the settings.
    @Override public void settingsDone() {
        state.update(From.VIEW, it -> it.withSettingsShown(false));
    }

    /// Asks the service `settings` name for its models, off Swing's event thread, the way the
    /// genies' lamps will ask it, with the same key.
    @Override public void lookUpModels(Settings settings) {
        Settings.Place place = settings.place();
        String service = settings.service();
        Optional<String> key = settings.listingKeyFrom(state.get().environmentKey());
        state.update(From.VIEW, it -> it.askingForModels(settings));
        Thread.ofVirtual().name("look up models").start(() -> {
            try {
                List<String> found = key.isPresent() ? Lamp.models(URI.create(service), key.get())
                                                     : Lamp.models(URI.create(service));
                SwingUtilities.invokeLater(() -> state.update(it -> it.modelsFound(place, service, Tuple.of(String.class, found))));
            } catch (IOException | IllegalArgumentException failed) {
                String why = Optional.ofNullable(failed.getMessage()).orElse(failed.toString());
                SwingUtilities.invokeLater(() -> state.update(it -> it.modelsNotFound(place, service, why)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Sets up Ollama with the model wanted, off Swing's event thread: whatever is left of
    /// installing Ollama, starting it, downloading the model, preparing it for genies and trying
    /// it. Then the genies use it, and the settings are kept.
    @Override public void setUpOllama() {
        setUpOllama(Optional.empty());
    }

    /// Sets up Ollama, and has the genie `id` use it as its own model.
    @Override public void setUpOllama(UUID genie) {
        setUpOllama(Optional.of(genie));
    }

    /// `genie`, when the model is for one genie's own, and the genies' shared one otherwise.
    private void setUpOllama(Optional<UUID> genie) {
        String model = state.get().ollama().wanted().strip();
        if (model.isEmpty() || state.get().ollama().step().isBusy()) return;
        stopping = false;
        state.update(From.VIEW, it -> it.withOllama(it.ollama().at(OllamaSetup.Step.STARTING, 0, new OllamaSetup.Says.LookingAtWhatIsLeft())));
        settingUp = Optional.of(Thread.ofVirtual().name("set up ollama").start(() -> {
            try {
                OllamaSetup.Found found = ollama.look();
                if (!found.isInstalled() && !found.isRunning()) {
                    step(OllamaSetup.Step.INSTALLING, 0, new OllamaSetup.Says.DownloadingOllama(0, 0));
                    ollama.install((done, all) -> step(OllamaSetup.Step.INSTALLING, part(done, all), new OllamaSetup.Says.DownloadingOllama(done, all)),
                                   (done, all) -> step(OllamaSetup.Step.INSTALLING, part(done, all), new OllamaSetup.Says.DownloadingAmdSupport(done, all)));
                }
                if (!found.isRunning()) {
                    step(OllamaSetup.Step.STARTING, 0, new OllamaSetup.Says.StartingOllama());
                    ollama.start();
                }
                if (!found.has(model)) {
                    step(OllamaSetup.Step.DOWNLOADING, 0, new OllamaSetup.Says.DownloadingModel(model, 0, 0));
                    Instant began = Instant.now();
                    // What an earlier download left counts as done at the first report.
                    long[] before = { -1 };
                    ollama.pull(model, nowAndThen((done, all) -> {
                        if (before[0] < 0) before[0] = done;
                        var left = OllamaSetup.left(done - before[0], all - done, Duration.between(began, Instant.now()));
                        step(OllamaSetup.Step.DOWNLOADING, part(done, all), new OllamaSetup.Says.DownloadingModel(model, done, all, left));
                    }));
                }
                step(OllamaSetup.Step.PREPARING, 0, new OllamaSetup.Says.Preparing(model));
                ollama.prepare(model);
                step(OllamaSetup.Step.TRYING, 0, new OllamaSetup.Says.Trying(model));
                ollama.tryOut(OllamaSetup.PREFIX + model);
                SwingUtilities.invokeLater(() -> {
                    state.update(it -> genie.map(id -> it.usingOllama(id, model)).orElseGet(() -> it.usingOllama(model)));
                    keepSettings();
                    genie.ifPresent(this::useOwnModel);
                });
            } catch (IOException failed) {
                if (stopping) step(OllamaSetup.Step.IDLE, 0, new OllamaSetup.Says.Stopped());
                else step(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(failed instanceof OllamaKeeper.Failed known ? known.failure()
                        : new OllamaSetup.Failure.Other(Optional.ofNullable(failed.getMessage()).orElse(failed.toString()))));
            } catch (InterruptedException stopped) {
                step(OllamaSetup.Step.IDLE, 0, new OllamaSetup.Says.Stopped());
            } catch (RuntimeException unexpected) {
                // Whatever it was, the settings must not stay busy for good.
                LOG.warn("Setting up Ollama failed unexpectedly", unexpected);
                step(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(
                    new OllamaSetup.Failure.Other(Optional.ofNullable(unexpected.getMessage()).orElse(unexpected.toString()))));
            }
            SwingUtilities.invokeLater(() -> {
                settingUp = Optional.empty();
                lookForOllama();
            });
        }));
    }

    @Override public void lookForNewModels() {
        if (state.get().ollama().library().asking()) return;
        askedOllamaCom = true;
        learnedAbout.clear();
        variantsAsked.clear();
        state.update(From.VIEW, it -> it.withOllama(it.ollama().withLibrary(it.ollama().library().asking(true))));
        Thread.ofVirtual().name("look for new models").start(() -> {
            try {
                OllamaLibrary found = catalogue.offers(OllamaLibrary.BUILT_IN);
                String newest = catalogue.newestOllama();
                SwingUtilities.invokeLater(() -> {
                    state.update(it -> {
                        OllamaLibrary had = it.ollama().library();
                        OllamaLibrary now = had.withOffers(found.offers(), found.source(), found.fetched())
                                               .withNewest(newest.isEmpty() ? had.newest() : newest).asking(false);
                        return it.withOllama(it.ollama().withLibrary(now));
                    });
                    learning.restart();
                });
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException unexpected) {
                LOG.warn("Looking for new models failed", unexpected);
            } finally {
                SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().withLibrary(it.ollama().library().asking(false)))));
            }
        });
    }

    @Override public void lookUpVariants(String model) {
        String name = OllamaLibrary.nameOf(model);
        if (name.isBlank() || !variantsAsked.add(name)) return;
        Thread.ofVirtual().name("look up variants").start(() -> {
            try {
                Tuple<OllamaLibrary.Variant> found = catalogue.variants(name);
                if (!found.isEmpty())
                    SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().withLibrary(it.ollama().library().withVariants(name, found)))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException unexpected) {
                LOG.warn("Looking up the variants of {} failed", name, unexpected);
            }
        });
    }

    /// Asks Ollama's registry what `model` is made of, once, so that the settings can tell how
    /// well it runs here by what it is, rather than by its name. A few at a time.
    @Override public void learnAbout(String model) {
        String name = model.strip();
        if (name.isEmpty() || name.startsWith(OllamaSetup.PREFIX) || !learnedAbout.add(name.toLowerCase(java.util.Locale.ROOT))) return;
        Thread.ofVirtual().name("learn about a model").start(() -> {
            try {
                askingTheRegistry.acquire();
            } catch (InterruptedException interrupted) {
                return;
            }
            try {
                catalogue.facts(name).ifPresent(facts ->
                    SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().withLibrary(it.ollama().library().withFacts(facts)))))
                );
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException unexpected) {
                LOG.warn("Learning what {} is made of failed", name, unexpected);
            } finally {
                askingTheRegistry.release();
            }
        });
    }

    /// Updates the Ollama Genies installed, off Swing's event thread, as setting it up goes:
    /// one step at a time, which the user can stop.
    @Override public void updateOllama() {
        if (!state.get().ollama().canUpdate()) return;
        stopping = false;
        // At once, not later on Swing's event thread: until then, a second click would update twice.
        state.update(From.VIEW, it -> it.withOllama(it.ollama().at(OllamaSetup.Step.UPDATING, 0, new OllamaSetup.Says.DownloadingOllama(0, 0))));
        settingUp = Optional.of(Thread.ofVirtual().name("update ollama").start(() -> {
            try {
                ollama.update(() -> step(OllamaSetup.Step.UPDATING, 0, new OllamaSetup.Says.StoppingOllama()),
                              (done, all) -> step(OllamaSetup.Step.UPDATING, part(done, all), new OllamaSetup.Says.DownloadingOllama(done, all)),
                              (done, all) -> step(OllamaSetup.Step.UPDATING, part(done, all), new OllamaSetup.Says.DownloadingAmdSupport(done, all)));
                SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().at(OllamaSetup.Step.IDLE, 0))));
            } catch (IOException failed) {
                if (stopping) step(OllamaSetup.Step.IDLE, 0, new OllamaSetup.Says.Stopped());
                else step(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(failed instanceof OllamaKeeper.Failed known ? known.failure()
                        : new OllamaSetup.Failure.Other(Optional.ofNullable(failed.getMessage()).orElse(failed.toString()))));
            } catch (InterruptedException stopped) {
                step(OllamaSetup.Step.IDLE, 0, new OllamaSetup.Says.Stopped());
            } catch (RuntimeException unexpected) {
                // Whatever it was, the settings must not stay busy for good.
                LOG.warn("Setting up Ollama failed unexpectedly", unexpected);
                step(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(
                    new OllamaSetup.Failure.Other(Optional.ofNullable(unexpected.getMessage()).orElse(unexpected.toString()))));
            }
            SwingUtilities.invokeLater(() -> {
                settingUp = Optional.empty();
                lookForOllama();
            });
        }));
    }

    @Override public void stopSettingUp() {
        stopping = true;
        settingUp.ifPresent(Thread::interrupt);
    }

    @Override public Optional<Desktop> desktopOf(UUID id) {
        return Optional.ofNullable(runners.get(id)).flatMap(GenieRunner::desktop);
    }

    /// A lamp from elsewhere is where it was found; any other is on the shelf.
    @Override public boolean usesAModelOnThisComputer(UUID id) {
        Optional<Genie> genie = state.get().find(id);
        if (genie.isEmpty() || genie.get().fromElsewhere()) return false;
        return Optional.ofNullable(runners.get(id)).flatMap(GenieRunner::litWithService).map(Settings::isOnThisMachine)
                       .orElseGet(() -> state.get().settingsFor(genie.get()).place() == Settings.Place.THIS_MACHINE);
    }

    @Override public Path lampOf(UUID id) {
        return state.get().find(id).flatMap(Genie::elsewhere).orElseGet(() -> shelf.lampOf(id));
    }

    // ─── the rest ──────────────────────────────────────────────────────────────────────────

    /// Looks, off Swing's event thread, whether Ollama is installed and runs, and what it and the
    /// computer have.
    private void lookForOllama() {
        Thread.ofVirtual().name("look for ollama").start(() -> {
            try {
                OllamaSetup.Found found = ollama.look();
                SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().found(found, it.settings()))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Shows how far setting up Ollama is.
    private void step(OllamaSetup.Step step, double done, OllamaSetup.Says says) {
        SwingUtilities.invokeLater(() -> state.update(it -> it.withOllama(it.ollama().at(step, done, says))));
    }

    /// Hands on how far a download is at most five times a second, which looks smooth. Ollama
    /// reports it far more often, and the whole settings page follows each report.
    private static OllamaKeeper.Progress nowAndThen(OllamaKeeper.Progress progress) {
        long[] last = { System.nanoTime() - TimeUnit.SECONDS.toNanos(1) };
        return (done, all) -> {
            long now = System.nanoTime();
            if (now - last[0] < TimeUnit.MILLISECONDS.toNanos(200) && done < all) return;
            last[0] = now;
            progress.at(done, all);
        };
    }

    /// How far a download is, from 0 to 1: `done` bytes of `all`, which is 0 while unknown.
    private static double part(long done, long all) {
        return all > 0 ? (double) done / all : 0;
    }

    private GenieRunner runner(UUID id) {
        return runners.computeIfAbsent(id, genie -> new GenieRunner(lampOf(genie), state.get().find(genie).map(Genie::fromElsewhere).orElse(false), lighter,
                change -> SwingUtilities.invokeLater(() -> state.update(it -> it.update(genie, change))),
                litWith -> keepOllamaRunningFor(genie, litWith)));
    }

    /// Does [#keepOllamaRunningFor] on a thread of its own, for a genie whose lamp is not lit yet
    /// or was left running: with the settings it is lit with now, or was most likely lit with.
    private void startOllamaFor(UUID id) {
        Thread.ofVirtual().name("start ollama").start(() -> {
            try {
                keepOllamaRunningFor(id, Optional.empty());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Starts Ollama, if the genie `id` answers with one of its models and it does not run, and
    /// waits until it answers. It may have ended since the genie last needed it, as when the
    /// computer restarted. When it cannot be started, the error log says so.
    ///
    /// @param litWith the address of the model service the genie's lamp was lit with; without it,
    ///                the settings say whether the genie uses Ollama
    private void keepOllamaRunningFor(UUID id, Optional<String> litWith) throws InterruptedException {
        if (!litWith.map(Settings.OLLAMA::equals).orElseGet(() -> state.get().settingsFor(id).usesOllama())) return;
        try {
            boolean ran = state.get().ollama().found().isRunning();
            ollama.start();
            // The settings show that it runs.
            if (!ran) lookForOllama();
        } catch (IOException failed) {
            report(new IOException("could not start Ollama", failed));
        }
    }

    /// Hands `failed` to the error log, which is this thread's uncaught exception handler, so the
    /// user sees it, and goes on.
    private static void report(Exception failed) {
        Thread thread = Thread.currentThread();
        thread.getUncaughtExceptionHandler().uncaughtException(thread, failed);
    }

    private void keepSettings() {
        try {
            shelf.keep(state.get().settings());
        } catch (IOException failed) {
            report(new IOException("could not keep the settings in " + shelf.root(), failed));
        }
    }

    private void keepPalette() {
        try {
            shelf.keep(state.get().palette());
        } catch (IOException failed) {
            report(new IOException("could not keep the palette in " + shelf.root(), failed));
        }
    }

    /// Keeps what the user picked, the language or the tone, and not the other: that one may be
    /// the desktop's, or the one Genies was started in, and goes on following it.
    private void keepLang(Lang before, Lang now) {
        try {
            if (now.spoken() != before.spoken()) shelf.keep(now.spoken());
            if (now.tone() != before.tone()) shelf.keep(now.tone());
        } catch (IOException failed) {
            report(new IOException("could not keep the language and tone in " + shelf.root(), failed));
        }
    }

    private void keepGenies() {
        try {
            shelf.keep(state.get().genies());
        } catch (IOException failed) {
            report(new IOException("could not keep the sandbox list in " + shelf.root(), failed));
        }
    }

    /// Joins the genie's lamp if it was left running, and shows it where it was. The lamp keeps
    /// the model it was lit with until the genie next wakes: Genies cannot know which service
    /// and key it was lit with, and a model from another place would fail there. It is told the
    /// language and tone Genies speaks now, which may not be those it was lit in.
    private void rejoin(UUID id) {
        // One from elsewhere answers with the model service its own configuration names.
        if (lighter.isLit(lampOf(id)) && !state.get().find(id).map(Genie::fromElsewhere).orElse(false)) startOllamaFor(id);
        state.get().find(id).ifPresent(genie -> runner(id).rejoin(genie.name(), state.get().lang(), conversationShown(genie), leafShown(genie)));
    }

    /// Every awake genie whose lamp reaches the settings' service with their key answers with
    /// the settings' model from its next message on, in whatever conversation, without its lamp
    /// going out. Any other awake genie gets all the new settings when it next wakes; the
    /// settings say so.
    private void useTheSettingsModel() {
        GeniesState now = state.get();
        String key = now.settings().keyFrom(now.environmentKey()).orElse("");
        // A genie with a model of its own is not asked to change it for these.
        runners.forEach((id, runner) -> {
            if (now.find(id).map(genie -> genie.ownModel().isEmpty()).orElse(false)) runner.useModel(now.settings(), key);
        });
    }

    /// Keeps the model of the genie `id` as it is now, whether it has one of its own or uses the
    /// shared one since the user gave its own up, and has it answer with it from its next message
    /// on, as [#useTheSettingsModel] does for every other genie. No other genie is touched.
    private void useOwnModel(UUID id) {
        keepGenies();
        GeniesState now = state.get();
        GenieRunner runner = runners.get(id);
        if (runner == null || now.find(id).isEmpty()) return;
        Settings settings = now.settingsFor(id);
        runner.useModel(settings, settings.keyFrom(now.environmentKey()).orElse(""));
    }

    /// Every awake genie answers in the language and tone Genies is shown in from its next
    /// message on, without its lamp going out. A sleeping genie is told when it next wakes.
    private void tellTheGeniesTheLanguage() {
        GeniesState now = state.get();
        runners.forEach((id, runner) -> now.find(id).ifPresent(genie -> runner.useLanguage(genie.name(), now.lang())));
    }

    /// The file of the conversation the genie was last in, or empty for its most recent one.
    private static String conversationShown(Genie genie) {
        return genie.conversations().current().map(Conversation::file).orElse("");
    }

    /// The entry the genie's chat was last at, or empty for where its conversation stands.
    private static String leafShown(Genie genie) {
        return genie.conversations().current().isPresent() ? genie.conversations().here().leaf() : "";
    }

    /// A lamp from elsewhere is left running whatever the user chose: whoever lit it decides
    /// when it goes out.
    @Override public void quit(boolean leaveRunning, Optional<Thread> first, Runnable whenDone) {
        keepGenies();
        keepSettings();
        lookingForLamps.ifPresent(Thread::interrupt);
        Map<UUID, Boolean> fromElsewhere = new ConcurrentHashMap<>();
        for (Genie genie : state.get().genies()) fromElsewhere.put(genie.id(), genie.fromElsewhere());
        Thread.ofVirtual().name("quit").start(() -> {
            try {
                if (first.isPresent()) first.get().join();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            for (Map.Entry<UUID, GenieRunner> each : runners.entrySet()) {
                GenieRunner runner = each.getValue();
                try {
                    runner.hostAccess().awaitPending(SECONDS_TO_LET_GO_OF_A_LAMP);
                    if (leaveRunning || fromElsewhere.getOrDefault(each.getKey(), false))
                        runner.leaveRunningAndWait(SECONDS_TO_LET_GO_OF_A_LAMP);
                    else runner.sleepAndWait(SECONDS_TO_LET_GO_OF_A_LAMP);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            try {
                for (Thread parting : partingWithLamps) parting.join(Duration.ofSeconds(SECONDS_TO_LET_GO_OF_A_LAMP));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            SwingUtilities.invokeLater(whenDone);
        });
    }
}
