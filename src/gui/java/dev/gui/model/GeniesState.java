package dev.gui.model;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

import sprouts.Tuple;

/// Everything the Genies window shows, as one value.
///
/// The window is a function of this value. Every change, whether the user clicked something or
/// a genie said something, is a method that returns a new one, and the window follows.
///
/// @param genies   every genie, in the order they were made
/// @param selected the genie the chat shows. Refers to no genie while there are none
/// @param settings the model settings every genie uses when it wakes
/// @param page     what the main area shows
/// @param environmentKey the key in `EDENAI_API_KEY` where Genies started, if any; kept here so
///                 the settings can say whether it is there, and never shown
/// @param genieList whether the list of genies is shown, hidden to make room in a narrow window;
///                 and how tall it is in a narrow window, where it is above the genie
/// @param sidebar  how wide the list of genies is beside the genie, in a window that is not narrow
/// @param narrow   whether the window is too narrow for the list and a conversation side by side
/// @param lookUps  the models each service in use offered when last asked
/// @param zoom     how large a genie's desktop is shown
/// @param split    how the chat and a genie's desktop share the area
/// @param area     the room the conversation, and the desktop beside it, have in the window
/// @param now      the time the window shows things relative to, such as the schedule's timeline;
///                 moved on every half minute
/// @param troubles what went wrong unexpectedly since the user last looked, oldest first; at most
///                 [#MOST_TROUBLES], the rest is in the error log
/// @param ollama   Ollama on this computer, as Genies found it, and setting it up
/// @param advanced whether the settings show the advanced way to a model: Eden AI, a server
///                 elsewhere, or any model server on this computer. Otherwise they show the simple
///                 way, Ollama set up by Genies
/// @param palette  the colours the window paints with, always those of the tone of `lang`: given
///                 others, the state takes the ones as dark or as light in that tone
/// @param fonts    the font families the window writes in
/// @param lang     the words the window shows
/// @param accessTab which part of a genie's lamp its access page shows; the same for every genie,
///                 as the page is
/// @param behind   the pages the settings and the notifications go back to
public record GeniesState(
    Tuple<Genie> genies,
    UUID selected,
    Settings settings,
    Page page,
    Optional<String> environmentKey,
    Fold genieList,
    Sidebar sidebar,
    boolean narrow,
    ModelLookUps lookUps,
    DesktopZoom zoom,
    Split split,
    Area area,
    Instant now,
    Tuple<Trouble> troubles,
    OllamaSetup ollama,
    boolean advanced,
    Palette palette,
    Fonts fonts,
    Lang lang,
    AccessTab accessTab,
    Behind behind
) {

    public GeniesState {
        palette = palette.in(lang.tone());
    }

    /// A width and a height, in developer units and NOT the window's own units.
    public record Area(int width, int height) {}

    /// The selected genie's chat, its schedule, its history, its host access, what can be done
    /// with it or its notifications, or the settings every genie shares.
    public enum Page {
        CHAT, ACTIONS, SCHEDULE, HISTORY, HOST_ACCESS, NOTIFICATIONS, SETTINGS;

        /// Whether this is one of a genie's pages beside its chat, which a narrow header gathers
        /// behind its Manage button.
        public boolean managing() {
            return this == ACTIONS || this == SCHEDULE || this == HISTORY || this == HOST_ACCESS;
        }
    }

    /// The pages under the two that a button shows over whichever page the user is on, and that
    /// the same button takes away again: the settings and the notifications. Each may be opened
    /// over the other.
    ///
    /// @param settings      the page the settings were opened over
    /// @param notifications the page the notifications were opened over, never the settings: their
    ///                      bell is on a genie's pages only
    public record Behind(Page settings, Page notifications) {

        static final Behind THE_CHAT = new Behind(Page.CHAT, Page.CHAT);

        /// As the window goes from the page `from` to the page `to`.
        Behind going(Page from, Page to) {
            if (from == to) return this;
            return switch (to) {
                case SETTINGS -> new Behind(from, notifications);
                case NOTIFICATIONS -> {
                    if (from != Page.SETTINGS) yield new Behind(settings, from);
                    // Back to the notifications, or on to them from the settings: under them is
                    // the genie's page that was there before both.
                    yield settings == Page.NOTIFICATIONS ? this : new Behind(settings, settings);
                }
                default -> this;
            };
        }
    }

    /// The parts of a genie's access page, each a tab of its own, in the order of their buttons:
    /// each shows, and saves, its own tables of the genie's lamp's `oillamp.toml`. The page opens
    /// on [#HOST], and then shows the part the user chose last, for every genie, until they
    /// choose another.
    public enum AccessTab {
        /// What its agent may do on this computer: `[host_access]`.
        HOST,
        /// Where its sandbox may connect to, `[network]`, and which web servers in it this
        /// computer's browser may open, `[web]`.
        WEB,
        /// The MCP servers of its lamp, `[[network.mcp]]`, with the tokens the user pasted for
        /// them, which Genies keeps itself.
        MCP,
        /// Whether other chat apps may talk to it while it is awake: `[agui]`.
        AGUI,
        /// What an editor that works with it over ACP may do: `[acp]`.
        ACP,
        /// The model it answers with: the one every genie shares, or one of its own. Genies keeps
        /// this itself, and not in the lamp's `oillamp.toml`.
        MODEL
    }

    /// The selection when there is no genie.
    public static final UUID NONE = new UUID(0, 0);

    /// Without genies, the window starts with the settings, which welcome the user then. The
    /// settings show the advanced way at first when that is what the genies use.
    public static GeniesState of(Tuple<Genie> genies, Settings settings, Optional<String> environmentKey) {
        return new GeniesState(
            genies,
            genies.isEmpty() ? NONE : genies.first().id(),
            settings,
            genies.isEmpty() ? Page.SETTINGS : Page.CHAT,
            environmentKey,
            new Fold(true, Fold.CLOSED.height()),
            Sidebar.PICKED,
            false,
            ModelLookUps.NONE,
            DesktopZoom.FIT,
            Split.PICKED,
            new Area(1030, 760),
            Instant.now(),
            Tuple.of(Trouble.class),
            OllamaSetup.NOT_YET,
            !settings.usesOllama(),
            Palette.DARK,
            Fonts.DEFAULT,
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL),
            AccessTab.HOST,
            Behind.THE_CHAT
        );
    }

    public GeniesState withGenies(Tuple<Genie> genies) { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind).withoutUnusedLookUps(); }
    public GeniesState withSelected(UUID selected)     { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withSettings(Settings settings) { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind).withoutUnusedLookUps(); }
    public GeniesState withPage(Page page)             { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind.going(this.page, page)); }
    public GeniesState withSidebar(Sidebar sidebar)    { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withGenieList(Fold genieList)   { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withZoom(DesktopZoom zoom)      { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withSplit(Split split)          { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withLookUps(ModelLookUps lookUps) { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withNow(Instant now)            { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withOllama(OllamaSetup ollama)  { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withAdvanced(boolean advanced)  { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withPalette(Palette palette)    { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withFonts(Fonts fonts)          { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withLang(Lang lang)             { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }
    public GeniesState withAccessTab(AccessTab accessTab) { return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind); }

    /// How many troubles the window keeps.
    public static final int MOST_TROUBLES = 20;

    /// With `trouble` added, and the oldest gone once there are more than [#MOST_TROUBLES].
    public GeniesState withTrouble(Trouble trouble) {
        Tuple<Trouble> more = troubles.add(trouble);
        Tuple<Trouble> kept = more.size() > MOST_TROUBLES ? more.removeFirst(more.size() - MOST_TROUBLES) : more;
        return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, kept, ollama, advanced, palette, fonts, lang, accessTab, behind);
    }

    /// Without the troubles the user has `seen`; the error log still has them. One that came
    /// while they looked stays.
    public GeniesState withoutTroubles(Tuple<Trouble> seen) {
        return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, area, now, troubles.removeAll(seen), ollama, advanced, palette, fonts, lang, accessTab, behind);
    }

    /// Below this width, in developer units and NOT the window's own units, the list of genies and a conversation do not
    /// both fit.
    static final int NARROW = 820;

    /// Folds the window's width into the state, the only place a pixel enters it. Crossing into
    /// narrow hides the list of genies, crossing back shows it; in between, the user shows and
    /// hides it as they like. Leaving a width takes a margin of a tenth, so that dragging the
    /// window's edge across the line does not flicker.
    public GeniesState withViewWidth(int width) {
        boolean nowNarrow = narrow ? width < NARROW * 1.1 : width < NARROW / 1.1;
        if (nowNarrow == narrow) return this;
        return new GeniesState(genies, selected, settings, page, environmentKey, genieList.withShown(!nowNarrow), sidebar, nowNarrow, lookUps, zoom, split, area, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind);
    }

    /// The user let go of the grip at the edge of the list of genies beside the genie. With less
    /// than half the width it needs, the list hides, and shows again as wide as it was before that
    /// drag. Otherwise it keeps the width the drag gave it, at least the width it needs.
    ///
    /// @param before the list's width when the drag began
    public GeniesState sidebarReleased(Sidebar before) {
        if (sidebar.hides()) return withSidebar(before).withGenieList(genieList.withShown(false));
        return withSidebar(sidebar.released());
    }

    /// From this width of the conversation's area, a genie's desktop is shown beside the chat;
    /// below it, under the chat.
    public static final int SIDE_BY_SIDE_FROM = 660;

    /// Folds the size of the conversation's area into the state, the only place a pixel of it
    /// enters. Rounded to tens, so that dragging a window edge is a handful of changes, not one
    /// per pixel.
    public GeniesState withArea(int width, int height) {
        Area rounded = new Area(width / 10 * 10, height / 10 * 10);
        if (rounded.equals(area)) return this;
        return new GeniesState(genies, selected, settings, page, environmentKey, genieList, sidebar, narrow, lookUps, zoom, split, rounded, now, troubles, ollama, advanced, palette, fonts, lang, accessTab, behind);
    }

    /// Below this width of the conversation's area, the header's buttons do not fit with their
    /// words, and show only their signs.
    static final int HEADER_WITH_WORDS_FROM = 900;

    /// Below this width of the conversation's area, the header has no room for the switch between
    /// a genie's pages, even with signs alone. It nests them then: Chat, and Manage for the rest,
    /// which are in a row of their own under the header.
    static final int HEADER_WITH_PAGES_FROM = 580;

    /// From this width of the conversation's area, the row under a narrow header has room for
    /// the words of its pages, beside their signs.
    static final int PAGES_BELOW_WITH_WORDS_FROM = 460;

    /// Whether the header shows its buttons with words, which needs more room than a narrow
    /// window: the list of genies may take part of a window that is not narrow yet.
    public boolean roomForWords() { return !narrow && area.width() >= HEADER_WITH_WORDS_FROM; }

    /// Whether the header shows the switch between a genie's pages in one row.
    public boolean roomForPages() { return area.width() >= HEADER_WITH_PAGES_FROM; }

    /// Whether a genie's pages beside its chat are in a row under the header: it has no room for
    /// them in its own, and the user went to one of them through Manage.
    public boolean pagesBelow() { return !roomForPages() && page.managing(); }

    /// Whether the row under the header shows the words of its pages beside their signs.
    public boolean roomForWordsBelow() { return area.width() >= PAGES_BELOW_WITH_WORDS_FROM; }

    /// Whether the chat and the desktop fit side by side.
    public boolean sideBySide() { return area.width() >= SIDE_BY_SIDE_FROM; }

    /// Whether the selected genie's desktop is on screen: it is awake, and the user asked for it.
    public boolean desktopOnScreen() { return genie().phase().isAwake() && genie().desktopShown(); }

    /// How tall the chat is, and the desktop beside it: the area's height, but at least what the
    /// chat needs, below which the area scrolls.
    public int height() { return Math.max(Split.LEAST_CHAT, area.height()); }

    /// How long the area is along the split between the chat and the desktop: its width with the
    /// two side by side, its height with one under the other. A shorter area scrolls.
    private int splitLength() { return Math.max(Split.SHORTEST, sideBySide() ? area.width() : area.height()); }

    /// How long the chat is along the split: its width beside the desktop, its height above it.
    public int chatPart() { return split.chat(splitLength(), sideBySide()); }

    /// How long the desktop is along the split: what the chat and the grip leave of the area.
    public int desktopPart() { return splitLength() - Split.GRIP - chatPart(); }

    /// How wide the chat is: the area's width, or its part of it beside the desktop.
    public int chatWidth() { return desktopOnScreen() && sideBySide() ? chatPart() : area.width(); }

    /// How tall the chat is: the area's height, or its part of it above the desktop.
    public int chatHeight() { return desktopOnScreen() && !sideBySide() ? chatPart() : height(); }

    /// The user drags the grip between the chat and the desktop, to give the chat `part` of the
    /// area's length. While they hold it, the desktop may get less than it needs.
    public GeniesState withChatPart(int part) {
        double share = part / (double) splitLength();
        return withSplit(sideBySide() ? new Split(share, split.aboveShare(), true) : new Split(split.besideShare(), share, true));
    }

    /// The user let go of the grip between the chat and the desktop. With less than half the room
    /// it needs, the desktop closes, and opens again as large as it was before that drag.
    /// Otherwise the chat keeps the share the drag gave it, and Genies no longer picks one; a
    /// desktop with less than it needs gets that much.
    ///
    /// @param before the split when the drag began
    public GeniesState splitReleased(Split before) {
        if (desktopPart() < Split.LEAST_DESKTOP / 2) return withSplit(before).withGenie(genie().withDesktopShown(false));
        return withSplit(new Split(split.besideShare(), split.aboveShare(), false));
    }

    /// The genie the chat shows, or an empty stand-in when there is none, so the window always
    /// has something to bind to.
    public Genie genie() {
        return find(selected).orElse(STAND_IN);
    }

    /// Writes the selected genie back. For the window's lenses; changes to a genie by id go
    /// through [#update].
    public GeniesState withGenie(Genie changed) {
        return find(changed.id()).isPresent() ? update(changed.id(), _ -> changed) : this;
    }

    public boolean hasGenies() { return !genies.isEmpty(); }

    public Optional<Genie> find(UUID id) {
        for (Genie genie : genies) if (genie.id().equals(id)) return Optional.of(genie);
        return Optional.empty();
    }

    /// Changes one genie, if it still exists. Events from a genie's lamp arrive by id, and may
    /// arrive after the user deleted it.
    public GeniesState update(UUID id, UnaryOperator<Genie> change) {
        return withGenies(genies.map(genie -> genie.id().equals(id) ? change.apply(genie) : genie));
    }

    /// Adds a genie and shows its chat.
    public GeniesState add(Genie genie) {
        return withListed(genie).withSelected(genie.id()).withPage(Page.CHAT);
    }

    /// With `genie` in the list, but what the window shows unchanged: a lamp Genies found lit
    /// elsewhere, which the user did not ask for at that moment. The first genie selects itself,
    /// so that the window does not stay on the welcome.
    public GeniesState found(Genie genie) {
        return genies.isEmpty() ? add(genie) : withListed(genie);
    }

    /// With `genie` in the list: Genies' own genies first, in the order they were made, then the
    /// lamps from elsewhere, in the order they were found.
    private GeniesState withListed(Genie genie) {
        if (genie.fromElsewhere()) return withGenies(genies.add(genie));
        int firstFromElsewhere = 0;
        while (firstFromElsewhere < genies.size() && !genies.get(firstFromElsewhere).fromElsewhere()) firstFromElsewhere++;
        return withGenies(genies.addAt(firstFromElsewhere, genie));
    }

    /// Removes a genie. The chat then shows the one before it; after the last, the settings
    /// welcome the user again.
    public GeniesState remove(UUID id) {
        int index = indexOf(id);
        if (index < 0) return this;
        Tuple<Genie> rest = genies.removeAt(index);
        UUID next =
            !selected.equals(id) ? selected
            : rest.isEmpty() ? NONE
            : rest.get(Math.max(0, index - 1)).id();
        return withGenies(rest).withSelected(next).withPage(rest.isEmpty() ? Page.SETTINGS : page);
    }

    /// Shows genie `id`: its schedule, its history, its host access, its actions or its
    /// notifications when another genie's is on show, and its chat otherwise.
    public GeniesState select(UUID id) {
        boolean kept = page.managing() || page == Page.NOTIFICATIONS;
        return find(id).isPresent() ? withSelected(id).withPage(kept ? page : Page.CHAT) : this;
    }

    /// Shows the settings, or goes back to the page they were opened over. Does nothing when they
    /// are shown, or hidden, already.
    public GeniesState withSettingsShown(boolean shown) {
        return shown ? withPage(Page.SETTINGS) : page == Page.SETTINGS ? withPage(behind.settings()) : this;
    }

    /// Shows the selected genie's notifications, or goes back to the page they were opened over.
    /// Does nothing when they are shown, or hidden, already.
    public GeniesState withNotificationsShown(boolean shown) {
        return shown ? withPage(Page.NOTIFICATIONS) : page == Page.NOTIFICATIONS ? withPage(behind.notifications()) : this;
    }

    /// The selected genie's schedule, laid out around [#now].
    public Timeline timeline() {
        return Timeline.of(genie().schedule(), now, lang);
    }

    /// [#now] on the clock of the selected genie's schedule.
    public LocalDateTime localNow() {
        return LocalDateTime.ofInstant(now, genie().schedule().zone());
    }

    /// What the settings say while genies are awake: which of their changes reach those genies
    /// now, and which only when they next wake. Nothing when every genie sleeps.
    public Optional<String> noteForAwakeGenies() {
        if (!genies.any(genie -> genie.phase().isAwake() || genie.phase() == Genie.Phase.WAKING)) return Optional.empty();
        return Optional.of(lang.SETTINGS_PAGE().GENIES_THAT_ARE_AWAKE_ANSWER_WITH_A_NEW_MODEL_FROM_THEIR_NEXT_MESSAGE_ON());
    }

    /// What the genies use until the user has set up the model the settings offer, or nothing
    /// when they use that one already, or cannot reach any yet.
    public Optional<String> usedUntilThen() {
        if (settings.usesOllama() && !ollama.offersToSetUp(settings) || settingsProblem().isPresent()) return Optional.empty();
        Lang.SettingsPage words = lang.SETTINGS_PAGE();
        return Optional.of(switch (settings.place()) {
            case EDEN_AI -> words.UNTIL_THEN_YOUR_GENIES_USE_EDEN_AI();
            case ELSEWHERE -> words.UNTIL_THEN_YOUR_GENIES_USE_THE_MODEL_SERVER_AT(settings.elsewhere().address().strip());
            case THIS_MACHINE -> settings.usesOllama()
                ? words.UNTIL_THEN_YOUR_GENIES_USE(OllamaSetup.withoutPrefix(settings.local().model().strip()))
                : words.UNTIL_THEN_YOUR_GENIES_USE_THE_MODEL_SERVER_AT(settings.local().address().strip());
        });
    }

    /// Whether updating Ollama would break off genies: some are awake or waking, and use Ollama.
    /// Only then does the user confirm the update.
    public boolean updatingOllamaInterrupts() {
        return genies.any(genie -> settingsFor(genie).usesOllama() && (genie.phase().isAwake() || genie.phase() == Genie.Phase.WAKING));
    }

    /// The model settings `genie` uses: its own, if it has any, and otherwise the ones every
    /// genie shares. A lamp from elsewhere answers with the model its own configuration names;
    /// the shared settings are the ones that say nothing of it.
    public Settings settingsFor(Genie genie) {
        return genie.ownModel().orElse(settings);
    }

    /// The model settings the genie `id` uses, as [#settingsFor(Genie)] says; the shared ones for
    /// a genie there is not.
    public Settings settingsFor(UUID id) {
        return find(id).map(this::settingsFor).orElse(settings);
    }

    /// The settings every genie shares and the settings of each genie's own model: the ones whose
    /// services' answers are worth keeping.
    public List<Settings> settingsInUse() {
        List<Settings> inUse = new ArrayList<>();
        inUse.add(settings);
        for (Genie genie : genies) genie.ownModel().ifPresent(inUse::add);
        return inUse;
    }

    /// Whether any genie uses Ollama on this computer, by the model settings it uses.
    public boolean usesOllama() {
        return settingsInUse().stream().anyMatch(Settings::usesOllama);
    }

    /// Gives the genie `id` the model settings `own` instead of the shared ones, or takes them
    /// from it again when empty. A genie there is not, and a lamp from elsewhere, are left as
    /// they are.
    public GeniesState withOwnModel(UUID id, Optional<Settings> own) {
        return find(id).filter(genie -> !genie.fromElsewhere()).isPresent()
            ? update(id, genie -> genie.withOwnModel(own))
            : this;
    }

    /// The genie `id` goes by a model of its own, which starts as a copy of the shared settings,
    /// and the model page shows the way that fits them: the advanced one, unless they use Ollama.
    public GeniesState givingAnOwnModel(UUID id) {
        return find(id).filter(genie -> !genie.fromElsewhere() && genie.ownModel().isEmpty()).isPresent()
            ? withOwnModel(id, Optional.of(settings)).withAdvanced(!settings.usesOllama())
            : this;
    }

    /// Why the genie `id` cannot reach its model with the settings it uses, or nothing.
    public Optional<String> settingsProblem(UUID id) {
        return settingsFor(id).problem(environmentKey, lang.SETTINGS_PAGE());
    }

    /// With only the answers of the services some settings name now kept.
    private GeniesState withoutUnusedLookUps() {
        ModelLookUps kept = lookUps.keeping(settingsInUse());
        return kept == lookUps ? this : withLookUps(kept);
    }

    /// The service `asked` names is being asked for its models.
    public GeniesState askingForModels(Settings asked) {
        return withLookUps(lookUps.asking(asked)).withoutUnusedLookUps();
    }

    /// The models the service at `service`, for `place`, offered, filed under that service. If it
    /// is still the service the settings name, and no model was chosen there yet, the first one
    /// is. An answer for a service no settings name any more is not kept.
    public GeniesState modelsFound(Settings.Place place, String service, Tuple<String> found) {
        Tuple<String> models = found.sort(String.CASE_INSENSITIVE_ORDER);
        ModelLookUp answer = new ModelLookUp(place, service, models, Optional.of(new ModelLookUp.State.Answered()));
        Settings chosen = answer.isFor(settings) && settings.model().isBlank() && !models.isEmpty()
            ? settings.withModel(models.first())
            : settings;
        GeniesState chosenHere = withSettings(chosen);
        // So does a genie's own model that names this service and has no model yet.
        for (Genie genie : genies) {
            Optional<Settings> own = genie.ownModel();
            if (own.isPresent() && answer.isFor(own.get()) && own.get().model().isBlank() && !models.isEmpty())
                chosenHere = chosenHere.update(genie.id(), it -> it.withOwnModel(Optional.of(own.get().withModel(models.first()))));
        }
        return chosenHere.withLookUps(lookUps.with(answer)).withoutUnusedLookUps();
    }

    /// Asking the service at `service`, for `place`, for its models failed, for the reason given.
    public GeniesState modelsNotFound(Settings.Place place, String service, String why) {
        ModelLookUp failure = new ModelLookUp(place, service, Tuple.of(String.class), Optional.of(new ModelLookUp.State.Failed(why)));
        return withLookUps(lookUps.with(failure)).withoutUnusedLookUps();
    }

    /// Ollama is set up with the model `model`, as Ollama names it, and the genies use it from
    /// now on, as Genies prepared it for them.
    public GeniesState usingOllama(String model) {
        return
            withSettings(
                settings.withPlace(Settings.Place.THIS_MACHINE)
                .withLocal(new Settings.OnThisMachine(Settings.OLLAMA, OllamaSetup.PREFIX + model))
            )
            .withOllama(ollama.at(OllamaSetup.Step.IDLE, 0));
    }

    /// Ollama is set up with the model `model`, and the genie `id` uses it from now on, as its
    /// own model, as Genies prepared it for it.
    public GeniesState usingOllama(UUID id, String model) {
        Settings own = settingsFor(id)
            .withPlace(Settings.Place.THIS_MACHINE)
            .withLocal(new Settings.OnThisMachine(Settings.OLLAMA, OllamaSetup.PREFIX + model));
        return withOwnModel(id, Optional.of(own)).withOllama(ollama.at(OllamaSetup.Step.IDLE, 0));
    }

    /// Why genies cannot reach their model with the current settings, or nothing.
    public Optional<String> settingsProblem() {
        return settings.problem(environmentKey, lang.SETTINGS_PAGE());
    }

    /// A name for a new genie that no other genie has yet, such as "Genie 2", in the language
    /// and tone Genies speaks now. It is the genie's name from then on, whatever language or
    /// tone Genies speaks.
    public String freshName() {
        for (int number = genies.size() + 1; ; number++) {
            String name = lang.WINDOW().GENIE_NUMBERED(number);
            if (genies.stream().noneMatch(genie -> genie.name().equals(name))) return name;
        }
    }

    private int indexOf(UUID id) {
        for (int i = 0; i < genies.size(); i++) if (genies.get(i).id().equals(id)) return i;
        return -1;
    }

    private static final Genie STAND_IN = Genie.asleep(NONE, "");
}
