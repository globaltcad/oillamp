package dev.gui.view;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.gui.Genies;
import dev.gui.model.*;
import sprouts.*;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.UIForButton;
import swingtree.UIForLabel;
import swingtree.UIForPanel;
import swingtree.animation.Animation;
import swingtree.animation.AnimationStatus;
import swingtree.animation.LifeTime;
import swingtree.components.JBox;
import swingtree.components.JScrollPanels;
import swingtree.api.Layout;
import swingtree.api.Painter;
import swingtree.dialogs.ConfirmAnswer;
import swingtree.input.Keyboard;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;
import swingtree.layout.Size;
import swingtree.style.ComponentStyleDelegate;
import swingtree.style.SvgIcon;

import javax.swing.*;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.geom.RoundRectangle2D;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntSupplier;

import static swingtree.UI.*;

/// The Genies window: the genies on the left, the conversation with the selected one in the
/// middle, and its desktop next to it when the user wants to watch. In a narrow window, as on a
/// phone, everything is one column: the genies on top, the selected one below.
///
/// Everything shown is a function of one [GeniesState], reached through lenses. Typing, picking
/// and toggling change that state directly; anything that starts, stops or moves something goes
/// through [Genies]. The view keeps no state of its own, except the connection of the
/// [DesktopScreen], and whether files are dragged over the conversation ([FileDrop]).
public final class GeniesView extends JPanel {
    private static final Logger LOG = LoggerFactory.getLogger(GeniesView.class);

    /// How long one wave of the flame's light is, in units, as it runs through the status of a
    /// genie that wakes or falls asleep. It runs its length in one loop of the pulse.
    private static final int WAVE_LENGTH = 160;
    /// How long the conversation takes to show that it would take the files dragged over it,
    /// and to stop showing it.
    private static final LifeTime CATCHING = LifeTime.of(0.28, TimeUnit.SECONDS);
    /// How long an outbox file's place takes to show that it is being dragged away, and to
    /// show the file again once it was let go of.
    private static final LifeTime DEPARTING = LifeTime.of(0.22, TimeUnit.SECONDS);
    /// How tall a row of a genie's tree of conversations is, in units: a few more than its text.
    private static final int ROW_HEIGHT = 23;
    /// How far the highlight of the row under the pointer stays from the rows above and below it.
    private static final int ROW_GAP = 1;
    /// Below this width of the chat, in the window's units, as on a phone, the composer's buttons
    /// stand in a row above its text, which then has the whole width. A tablet has room for them
    /// beside it.
    private static final int BUTTONS_BESIDE_TEXT_FROM = 480;
    /// Below this height of the chat, the outbox keeps to one row, which leaves room to write.
    private static final int TWO_OUTBOX_ROWS_FROM = 450;
    /// The least and the most height of the composer's text; a longer one scrolls.
    private static final int LEAST_TEXT = 36, MOST_TEXT = 160;

    private final Var<GeniesState> state;
    private final Genies app;
    /// The colours and the fonts of the state, and the colours alone.
    private final Val<Theme> theme;
    private final Val<Palette> palette;
    /// The words of the state, and those of the window around the genies.
    private final Val<Lang> lang;
    /// Whether the technical tone hides the genie mascot and skips the waking animation.
    private final Val<Boolean> technical;
    private final Val<Lang.Window> windowWords;
    /// The words of the header above a genie's pages.
    private final Val<Lang.Header> headerWords;
    /// The words of a genie's desktop.
    private final Val<Lang.Desktop> desktopWords;
    /// The words of a genie's chat.
    private final Val<Lang.Chat> chatWords;
    private final Look look;
    private final DesktopScreen desktop;

    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    private final Var<Genie> genie;
    private final Var<String> draft;
    /// The outbox file the user is dragging away, or nothing while they drag none.
    private final Var<String> departing = Var.of("");
    private final Var<String> name;
    private final Var<Boolean> desktopShown;
    private final Var<GeniesState.Page> page;
    private final Var<Fold> genieList;
    private final Var<Boolean> settingsShown;
    private final Var<Tuple<Genie>> genies;
    private final Var<Tuple<Entry>> entries;
    private final Val<Tuple<Handout>> handouts;
    private final Val<Genie.Phase> phase;
    /// Whether the user can write to the genie, and give it files: it is awake, and a
    /// conversation is open rather than the lamp's overview.
    private final Val<Boolean> composing;
    private final FileDrop fileDrop;
    private final Val<UUID> selected;
    private final Val<UUID> watched;
    private final Var<DesktopZoom> zoom;
    /// Loops from 0 to 1 while any genie works or wakes: it moves the thinking bars, the genies
    /// that think or work, and the wave through the status of a genie that wakes.
    private final Var<Double> pulse = Var.of(0.0);
    /// Since when each genie that works does so.
    private final Map<UUID, Instant> workingSince = new HashMap<>();
    /// Whether the pulse loops, so that only one loop ever sets it.
    private boolean breathing = false;
    private final ChatRows rows;
    private final GenieStepGroups stepGroups;
    /// Ctrl+F in the chat: the magnifying glass over it, and the marks in its rows.
    private final SearchOverlay search;
    private final SchedulePage schedulePage;
    private final HistoryPage historyPage;
    private final HostAccessPage hostAccessPage;
    private final ActionsPage actionsPage;
    private final NotificationsPage notificationsPage;
    /// The page and genie shown last, to know what the user leaves.
    private GeniesState.Page lastPage;
    private UUID lastSelected;
    private final WakePicture wakePicture;
    /// Whether the draft is setting the composer's text, which then is not written back into it.
    private boolean settingDraft = false;
    /// Set once the conversation's scroll pane exists.
    private Optional<FollowTheEnd> follow = Optional.empty();

    public GeniesView(Genies app) {
        this.state = app.state();
        this.app = app;
        theme   = Theme.of(state);
        palette = Theme.paletteOf(state);
        lang        = Theme.langOf(state);
        technical   = lang.viewAs(Boolean.class, it -> it.tone() == Lang.Tone.TECHNICAL);
        windowWords = lang.viewAs(Lang.Window.class, Lang::WINDOW);
        headerWords = Theme.langOf(state).viewAs(Lang.Header.class, Lang::HEADER);
        desktopWords = Theme.langOf(state).viewAs(Lang.Desktop.class, Lang::DESKTOP);
        chatWords = Theme.langOf(state).viewAs(Lang.Chat.class, Lang::CHAT);
        look    = new Look(theme);
        desktop = new DesktopScreen(palette, desktopWords);
        // What the style sheet does not paint follows the theme too: the look-and-feel is set up
        // in it anew, and every window takes it.
        Viewable.cast(theme).onChange(From.ALL, it -> it.currentValue().ifPresent(now -> {
            lookAndFeelIn(now.palette(), now.fonts());
            com.formdev.flatlaf.FlatLaf.updateUI();
        }));
        genie        = state.zoomTo(GeniesState::genie, GeniesState::withGenie);
        draft        = genie.zoomTo(Genie::draft, Genie::withDraft);
        name         = genie.zoomTo(Genie::name, Genie::withName);
        desktopShown = genie.zoomTo(Genie::desktopShown, Genie::withDesktopShown);
        page         = state.zoomTo(GeniesState::page, GeniesState::withPage);
        genieList    = state.zoomTo(GeniesState::genieList, GeniesState::withGenieList);
        // Leaving the settings goes back to the page they were opened over, as their Done does.
        settingsShown = state.zoomTo(it -> it.page() == GeniesState.Page.SETTINGS, GeniesState::withSettingsShown);
        // Genies and entries keep their id while they change, so their rows are bound through a
        // lens onto each one: a row built from a plain value would never be redrawn.
        genies       = state.zoomTo(GeniesState::genies, GeniesState::withGenies);
        entries      = genie.zoomTo(it -> it.transcript().entries(), (it, changed) -> it.withTranscript(new Transcript(changed)));
        handouts     = genie.viewAs(Tuple.classTyped(Handout.class), Genie::handouts);
        phase        = genie.viewAs(Genie.Phase.class, Genie::phase);
        composing    = genie.viewAs(Boolean.class, it -> it.phase().isAwake() && !it.conversations().overview());
        fileDrop     = new FileDrop(composing, departing.viewAs(Boolean.class, it -> !it.isEmpty()), file -> app.giveFile(genie.get().id(), file));
        selected     = state.viewAs(UUID.class, GeniesState::selected);
        // The genie whose desktop is on screen: the selected one, while it is awake and asked
        // for; nobody otherwise.
        watched      = genie.viewAs(UUID.class, it -> it.phase().isAwake() && it.desktopShown() ? it.id() : GeniesState.NONE);
        Viewable.cast(watched).onChange(From.ALL, it -> {
            UUID id = it.currentValue().orElse(GeniesState.NONE);
            desktop.show(id.equals(GeniesState.NONE) ? Optional.empty() : app.desktopOf(id));
        });
        zoom = state.zoomTo(GeniesState::zoom, GeniesState::withZoom);
        Viewable.cast(zoom).onChange(From.ALL, it -> desktop.zoom(it.currentValue().orElse(DesktopZoom.FIXED).scale()));
        desktop.zoom(zoom.get().scale());
        desktop.onZoomSteps(steps -> zoom.update(From.VIEW, it -> steps > 0 ? it.in(desktop.fitScale()) : it.out(desktop.fitScale())));
        Viewable.cast(genies).onChange(From.ALL, _ -> {
            noteWhoWorks();
            if (anyWorksOrWakes()) breathe();
        });
        stepGroups = new GenieStepGroups(genie, () -> follow.filter(it -> !it.isAtEnd()).isPresent());
        search = new SearchOverlay(theme, lang, entries);
        rows = new ChatRows(
            look,
            theme,
            lang,
            genie,
            this::saveHandout,
            pulse,
            this::askInstead,
            this::showLeaf,
            search
        );
        schedulePage = new SchedulePage(state, app, look);
        historyPage = new HistoryPage(state, app, look);
        hostAccessPage = new HostAccessPage(state, app, look);
        actionsPage = new ActionsPage(state, app, () -> historyPage.save(this), this::confirmDelete);
        notificationsPage = new NotificationsPage(state, app, look);
        // A genie's notifications count as seen when the user opens them, and once more as they
        // leave them, for what came while they looked.
        lastPage = page.get();
        lastSelected = selected.get();
        Viewable.cast(page).onChange(From.ALL, it -> {
            rows.cancelEdit();
            GeniesState.Page now = it.currentValue().orElse(GeniesState.Page.CHAT);
            if (now == GeniesState.Page.NOTIFICATIONS || lastPage == GeniesState.Page.NOTIFICATIONS) seen(selected.get());
            lastPage = now;
        });
        Viewable.cast(selected).onChange(From.ALL, it -> {
            rows.cancelEdit();
            UUID now = it.currentValue().orElse(GeniesState.NONE);
            if (page.get() == GeniesState.Page.NOTIFICATIONS) {
                seen(lastSelected);
                seen(now);
            }
            lastSelected = now;
        });
        wakePicture = new WakePicture(genie, palette, technical);

        UI.use(look, () ->
            of(this).group(Skin.WINDOW)
            .withLayout(state.viewAs(Layout.class, it -> it.narrow() ? ONE_COLUMN : sideBySide(it.sidebar())))
            .withPrefSize(1280, 820)
            .withMinSize(0, 0)
            .onResize(it -> state.update(From.VIEW, s -> s.withViewWidth(it.getWidth())))
            .add(sidebar())
            .add(sidebarGrip())
            .add(mainArea())
        );
    }

    /// The genies beside the selected one, as wide as the user dragged them, with the grip
    /// between the two, which is the sea between them; or, in a narrow window, above it, the sea
    /// between them and the grip hidden. The genie keeps some height whatever the list's, so the
    /// list cannot push it out of the window.
    private static Layout sideBySide(Sidebar sidebar) {
        return Layout.mig(
            "fill, ins 0, gap 0, hidemode 3",
            MigAddConstraint.of("growy, width " + sidebar.width() + "!"),
            MigAddConstraint.of("growy, width " + Sidebar.GRIP + "!"),
            MigAddConstraint.of("grow, push, wmin 0")
        );
    }
    private static final Layout ONE_COLUMN = Layout.mig(
        "fill, wrap 1, ins 0, gap 0, hidemode 3",
        MigAddConstraint.of("growx, wmin 0"),
        MigAddConstraint.of("growx"),
        MigAddConstraint.of("grow, push, wmin 0, hmin 160")
    );

    // ─── the sidebar: every genie ──────────────────────────────────────────────────────────

    /// Lets go of the desktop on show, which gets its own size back if it had the panel's. The
    /// thread doing that, for an application that is about to end and must wait for it.
    public Optional<Thread> letGoOfTheDesktop() {
        return desktop.letGo();
    }

    /*
     *  The list of genies has two arrangements of the same parts, chosen by the window's width:
     *
     *      beside the genie                    above it, in a narrow window
     *
     *      ┌──────────────────┐                ┌──────────────────────────────────────┐
     *      │ [+ New genie]    │                │ [+ New genie                 ]  [⚙]  │
     *      │ YOUR GENIES      │                │ ┌──────────────────────────────────┐ │
     *      │ ┌──────────────┐ │                │ │ the genies' cards, scrolling,    │ │
     *      │ │ the genies'  │ │                │ │ as tall as the user dragged      │ │
     *      │ │ cards        │ │                │ └──────────────────────────────────┘ │
     *      │ │              │ │                │ ────────────── grip ──────────────── │
     *      │ └──────────────┘ │                │ what went wrong, if anything         │
     *      │ what went wrong  │                └──────────────────────────────────────┘
     *      │ [⚙ Settings]     │
     *      └──────────────────┘
     *
     *  Each part is placed in a cell of the grid, so the parts are made once, and moving between
     *  the two is a change of the layout's value. The height above is the list's fold: dragging
     *  the grip to the top folds the list away, as does ☰.
     *
     *  ☰ shows and hides the list. It is in the window's title bar, above both, with the lamp and
     *  "Genies" ([#titleBar]). So it stays under the pointer, and a second press undoes the first.
     */
    private static final Layout BESIDE_THE_GENIE = Layout.mig(
        "fill, ins 0, gap 10, hidemode 3",
        MigAddConstraint.of("cell 0 0, growx"),                      // a new genie
        MigAddConstraint.of("cell 0 5, growx"),                      // the settings
        MigAddConstraint.of("cell 0 1, growx, gaptop 6"),            // "YOUR GENIES"
        MigAddConstraint.of("cell 0 2, grow, push, wmin 0, hmin 0"), // the cards
        MigAddConstraint.of("cell 0 3"),                             // the grip, hidden
        MigAddConstraint.of("cell 0 4, growx, wmin 0")               // what went wrong
    );

    /// The same parts, in the same order, as [#BESIDE_THE_GENIE].
    ///
    /// @param height the most the cards' area takes: the list's fold
    private static Layout aboveTheGenie(int height) {
        return
            Layout.mig(
                LayoutConstraint.of("fill, ins 0, gap 8 6, hidemode 3"),
                LayoutConstraint.of("[grow][]"),
                LayoutConstraint.of("")
            )
            .withChildConstraints(
                MigAddConstraint.of("cell 0 0, growx, wmin 0"),
                MigAddConstraint.of("cell 1 0"),
                MigAddConstraint.of("cell 0 4"),
                MigAddConstraint.of("cell 0 1, span 2, growx, wmin 0, h 0:pref:" + height),
                MigAddConstraint.of("cell 0 2, span 2, growx, h 9!"),
                MigAddConstraint.of("cell 0 3, span 2, growx, wmin 0")
            );
    }

    private UIForAnySwing<?, ?> sidebar() {
        Val<Boolean> narrow = state.viewAs(Boolean.class, GeniesState::narrow);
        Val<Boolean> wide = narrow.viewAs(Boolean.class, it -> !it);
        JScrollPane[] cards = new JScrollPane[1];
        return
            panel().group(Skin.SIDEBAR)
            .withLayout(state.viewAs(Layout.class, it -> it.narrow() ? aboveTheGenie(it.genieList().height()) : BESIDE_THE_GENIE))
            // Its sea is taken from its padding. Beside the genie, the grip after it paints the
            // last of the island, square here, and the sea after that. Above the genie, under
            // the title bar, it keeps what little room there is under the grip of its cards.
            .withStyle(narrow, (on, it) -> on
                ? it.margin(0, Look.CANAL, Look.SEA_BELOW, 0).padding(12, 12 - Look.CANAL, 3 - Look.SEA_BELOW, 12)
                : it.margin(0, 0, Look.SEA_BELOW, 0).padding(12, 3, 12 - Look.SEA_BELOW, 12)
                    .borderRadiusAt(UI.Corner.TOP_RIGHT, 0).borderRadiusAt(UI.Corner.BOTTOM_RIGHT, 0)
            )
            // Without genies, the window is the settings alone, which welcome the user.
            .isVisibleIf(state.viewAs(Boolean.class, it -> it.genieList().shown() && it.hasGenies()))
            .add(
                button(windowWords.viewAsString(Lang.Window::NEW_GENIE)).group(Skin.FLAME_BUTTON).withIconTextGap(6)
                .withStyle(palette, (p, it) -> it.icon(SignSvgUtil.sign(SignSvgUtil.NEW, p.ON_FLAME(), p)))
                .withTooltip(windowWords.viewAsString(Lang.Window::A_NEW_GENIE_WITH_A_SANDBOXED_DESKTOP_OF_ITS_OWN))
                .onClick(_ -> app.newGenie())
            )
            .add(
                toggleButton(Viewable.of(String.class, narrow, windowWords, (it, words) -> it ? "" : words.SETTINGS()), settingsShown)
                .group(Skin.QUIET_BUTTON).withIconTextGap(6)
                .withStyle(Themed.of(settingsShown, theme), (themed, it) -> keptPressed(themed, SignSvgUtil.SETTINGS, themed.palette().TEXT(), it))
                .withTooltip(windowWords.viewAsString(Lang.Window::SETTINGS_THE_MODEL_EVERY_GENIE_USES))
            )
            .add(label(windowWords.viewAsString(Lang.Window::YOUR_GENIES)).group(Skin.SECTION).isVisibleIf(wide))
            .add(
                // As tall as the cards, so that above the genie a few of them take only their room.
                scrollPanels(conf -> conf
                    .fitWidth(true).unitIncrement(16).prefSize(Size.of(conf.view().getPreferredSize()))
                )
                .group(Skin.PAGE_SCROLL).withMinSize(0, 0).withEmptyBorder(0)
                .peek(it -> cards[0] = it)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .addAll(genies, this::genieChip)
            )
            .add(
                grip(
                    genieList,
                    () -> UI.unscale(cards[0].getHeight()),
                    narrow,
                    windowWords.viewAsString(Lang.Window::DRAG_TO_SEE_MORE_OF_YOUR_GENIES)
                )
            )
            .add(
                box("fill, wrap 1, ins 0, gap 6, hidemode 3")
                .add("left",
                    ViewPartsUtil.link(theme, windowWords.viewAsString(Lang.Window::ADD_A_LAMP_FROM_ELSEWHERE))
                    .withTooltip(windowWords.viewAsString(Lang.Window::SHOW_A_LAMP_YOU_MADE_WITH_OILLAMP_AT_HERE_TOO))
                    .onClick(_ -> addLamp())
                )
                .add("growx",
                    button(state.viewAsString(it -> "⚠  " + it.lang().WINDOW().THINGS_WENT_WRONG(it.troubles().size()))).group(Skin.QUIET_BUTTON)
                    .withStyle(palette, (p, it) -> it
                        .backgroundColor(p.TROUBLE_WASH())
                        .border(1, p.TROUBLE())
                        .componentFont(f -> f.color(p.TROUBLE()))
                    )
                    .isVisibleIf(state.viewAs(Boolean.class, it -> !it.troubles().isEmpty()))
                    .withTooltip(windowWords.viewAsString(Lang.Window::GENIES_CARRIED_ON_CLICK_TO_SEE_WHAT_HAPPENED))
                    .onClick(_ -> showTroublesOrNotifications())
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        state.viewAsString(it -> it.settingsProblem().orElse("")),
                        Palette::TROUBLE,
                        state.viewAs(Boolean.class, it -> it.settingsProblem().isPresent())
                    )
                )
            );
    }

    /// The grip between the list of genies and the genie beside it: the sea between them, with a
    /// short raised handle in its middle. The user drags it to make the list wider or narrower,
    /// and all the way to the left to hide it. A double click lets Genies pick the width again.
    private UIForAnySwing<?, ?> sidebarGrip() {
        // Where a drag began: the pointer's place across the window on the screen, and the width.
        int[] dragFrom = new int[2];
        Sidebar[] before = { Sidebar.PICKED };
        return
            panel()
            .isVisibleIf(state.viewAs(Boolean.class, it -> !it.narrow() && it.genieList().shown() && it.hasGenies()))
            .withCursor(UI.Cursor.RESIZE_RIGHT)
            .withTooltip(windowWords.viewAsString(Lang.Window::DRAG_TO_MAKE_THE_LIST_OF_GENIES_WIDER_OR_NARROWER))
            .withStyle(palette, (p, it) -> {
                int width = it.componentWidth(), height = it.componentHeight();
                return it.backgroundColor(p.TRANSPARENT()).painter(UI.Layer.CONTENT, g -> {
                    // The list's island ends here, and the sea between it and the genie follows.
                    int sea = Look.CANAL;
                    shore(g, p.SIDEBAR(), -Look.ARC, 0, width - sea + Look.ARC, height - Look.SEA_BELOW);
                    g.translate(width - sea, 0);
                    handle(p, g, sea, height);
                });
            })
            .onMousePress(it -> {
                dragFrom[0] = UI.unscale(it.mouseXOnScreen());
                dragFrom[1] = state.get().sidebar().width();
                before[0] = state.get().sidebar();
            })
            .onMouseDrag(it -> {
                int along = UI.unscale(it.mouseXOnScreen());
                state.update(From.VIEW, s -> s.withSidebar(s.sidebar().withWidth(dragFrom[1] + along - dragFrom[0])));
            })
            .onMouseRelease(_ -> state.update(From.VIEW, s -> s.sidebarReleased(before[0])))
            .onMouseClick(it -> { if (it.clickCount() == 2) state.update(From.VIEW, s -> s.withSidebar(Sidebar.PICKED)); });
    }

    /// Built later than the constructor, so it enters the style sheet again.
    ///
    /// The lamps from elsewhere follow Genies' own genies, under a heading of their own, which
    /// stands above the first of them.
    private UIForAnySwing<?, ?> genieChip(Var<Genie> shown) {
        UUID id = shown.get().id();
        Val<Boolean> firstFromElsewhere = state.viewAs(Boolean.class, it ->
            it.genies().stream()
            .filter(Genie::fromElsewhere)
            .findFirst()
            .map(first -> first.id().equals(id))
            .orElse(false)
        );
        return UI.of(UI.use(look, () ->
            panel("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add("growx, wmin 0, gaptop 14, gapbottom 4",
                label(windowWords.viewAsString(Lang.Window::LAMPS_FROM_ELSEWHERE)).group(Skin.SECTION)
                .isVisibleIf(firstFromElsewhere)
                .withTooltip(windowWords.viewAsString(Lang.Window::LAMPS_SOMEONE_LIT_WITH_OILLAMP_AT_OUTSIDE_GENIES))
            )
            .add("growx, wmin 0", genieChipBody(shown))
            .get(JPanel.class)
        ));
    }

    /// Where a lamp from elsewhere is, with `~` for the user's home, as a person types it.
    private static String whereFrom(Genie genie) {
        String home = System.getProperty("user.home");
        return
            genie.elsewhere()
            .map(Path::toString)
            .map(it -> it.startsWith(home + "/") ? "~" + it.substring(home.length()) : it)
            .orElse("");
    }

    /// [#whereFrom], short enough for a card: a long path keeps its end, such as `…/lamps/west`,
    /// which tells lamps apart, where its start would say the same for each.
    private static String whereFromInShort(Genie genie) {
        String where = whereFrom(genie);
        if (where.length() <= 28) return where;
        Path path = Path.of(where);
        int parts = path.getNameCount();
        return parts < 2 ? where : "…/" + path.subpath(parts - 2, parts);
    }

    private UIForPanel<JPanel> genieChipBody(Var<Genie> shown) {
        UUID id = shown.get().id();
        // A lamp from elsewhere is marked in brass, the colour of the lamp, rather than the flame.
        Function<Palette, Color> accent = shown.get().fromElsewhere() ? Palette::BRASS : Palette::FLAME;
        Val<Boolean> isSelected = selected.viewAs(Boolean.class, it -> it.equals(id));
        // What the genie shows on its desktop, said here until the user is at its chat to see it.
        Val<Boolean> atItsChat = state.viewAs(Boolean.class, it -> it.selected().equals(id) && it.page() == GeniesState.Page.CHAT);
        Val<Boolean> showsElsewhere = Viewable.of(Boolean.class, shown, atItsChat, (it, there) -> !it.showing().isEmpty() && !there);
        // Awake, the genie is out of its lamp, in the card's top right corner beside its name,
        // twice its twenty pixels. Asleep, waking or broken, it is in the lamp, so not shown, and
        // that corner has an arrow that folds the genie's conversations away, or shows them again.
        Val<Boolean> awakeAndOut = Viewable.of(Boolean.class, shown, technical, (it, tech) -> !tech && it.phase().isAwake());
        Var<Boolean> folded =
            shown.zoomTo(Genie::conversations, Genie::withConversations)
            .zoomTo(Conversations::folded, Conversations::withFolded);
        Var<Boolean> hovered = Var.of(false);
        record ChipGenie(Genie genie, boolean technical) {}
        Val<ChipGenie> chipGenie = Viewable.of(ChipGenie.class, shown, technical, (g, tech) -> new ChipGenie(g, tech));
        Val<GenieSvgUtil.Picture> picture = Viewable.of(GenieSvgUtil.Picture.class, chipGenie, pulse, (it, progress) -> {
            if (it.technical() || !it.genie().phase().isAwake()) return GenieSvgUtil.Picture.NOBODY;
            Genie genie = it.genie();
            GenieSvgUtil.Pose pose = GenieSvgUtil.poseOf(genie);
            return GenieSvgUtil.Picture.of(GenieSvgUtil.appearanceOf(genie.id()), pose, GenieSvgUtil.frameAt(pose, progress));
        });
        return
            panel("fill, ins 7 8 7 8, gap 8, hidemode 3", "[grow][]")
            .withStyle(Themed.of(isSelected, theme), (themed, it) -> {
                var on = themed.item();
                Palette p = themed.palette();
                return it
                    .backgroundColor(on ? p.RAISED() : p.TRANSPARENT())
                    .border(1, on ? p.BORDER() : p.TRANSPARENT())
                    // Always there, lit when selected, so selecting a genie moves nothing.
                    .borderAt(UI.Edge.LEFT, 3, on ? accent.apply(p) : p.TRANSPARENT())
                    .borderRadius(10)
                    // A thin gap between one card's border and the next.
                    .margin(2, 0, 2, 0);
            })
            // Under the pointer, a card that is not selected yet lights halfway to selected. A
            // transitional style follows no item: it reads the palette as it is gathered, which it
            // is anew whenever the palette changes, as every style the style sheet reaches.
            .withTransitionalStyle(hovered, LifeTime.of(0.14, TimeUnit.SECONDS), (status, it) ->
                isSelected.get()
                    ? it
                    : it.backgroundColor(ViewPartsUtil.withAlpha(palette.get().RAISED(), (int) Math.round(150 * status.progress())))
                      .border(1, ViewPartsUtil.withAlpha(palette.get().BORDER(), (int) Math.round(255 * status.progress())))
            )
            .onMouseEnter(_ -> hovered.set(true))
            .onMouseExit(_ -> hovered.set(false))
            // Painted on the card rather than added to it, so it moves none of the card's parts.
            // Outlined for the sidebar, which a card's own ground hardly differs from.
            .withStyle(Themed.of(picture, theme), (themed, it) -> it
                .image(img -> img
                    .image(themed.item().on(themed.palette().SIDEBAR()))
                    .placement(UI.Placement.TOP_RIGHT)
                    .size(46, 46)
                    .padding(5, 6, 1, 0)
                )
            )
            .withCursor(UI.Cursor.HAND)
            .withTooltip(
                Viewable.of(String.class, shown, lang, (it, words) ->
                    words.WINDOW().GENIE_STATUS_AND_WHAT_IT_SHOWS_RIGHT_CLICK_FOR_MORE(it.name(), it.status(words), it.showing())
                )
            )
            .onMousePress(it -> {
                state.update(From.VIEW, s -> s.select(id));
                if ( it.isRightMouseButton() )
                    genieMenu(id).show(it.getComponent(), it.getEvent().getX(), it.getEvent().getY());
            })
            .add("growx, wmin 0",
                box("fill, wrap 1, ins 0, gap 0, hidemode 3")
                // Room for the genie, while it is out, so a long name ends before it.
                .withStyle(awakeAndOut, (room, it) -> it
                    .padding(0, room ? 42 : 0, 0, 0)
                )
                .add("growx, wmin 0",
                    label(shown.viewAsString(Genie::name))
                    .withStyle(theme, (now, it) -> it
                        .componentFont(f -> f
                            .family(now.fonts().FONT())
                            .size(13)
                            .weight(2f)
                            .color(now.palette().TEXT())
                        )
                    )
                )
                .add("growx, wmin 0",
                    waving(
                        label(Viewable.of(String.class, shown, lang, Genie::status)).group(Skin.META),
                        shown
                    )
                )
                .add("growx, wmin 0",
                    label(shown.viewAsString(GeniesView::whereFromInShort))
                    .isVisibleIf(shown.viewAs(Boolean.class, Genie::fromElsewhere))
                    .withTooltip(shown.viewAsString(it -> it.elsewhere().map(Path::toString).orElse("")))
                    .withStyle(theme, (now, it) -> it
                        .componentFont(f -> f
                            .family(now.fonts().MONO())
                            .size(11)
                            .color(now.palette().BRASS())
                        )
                    )
                )
                .add("growx, wmin 0",
                    html(
                        Viewable.of(String.class, shown, state, (it, s) ->
                            "⌂  " + (
                                !it.notifications().waitingAt(s.now()).isEmpty()
                                    ? s.lang().WINDOW().ASKS_YOU_TO_ALLOW_SOMETHING()
                                    : s.lang().WINDOW().MAY_REACH_THIS_COMPUTER()
                            )
                        )
                    )
                    .isVisibleIf(Viewable.of(Boolean.class, shown, state, (it, s) ->
                        it.hostAccess().saved().on() || !it.notifications().waitingAt(s.now()).isEmpty()
                    ))
                    .withStyle(theme, (now, it) -> it
                        .componentFont(f -> f
                            .family(now.fonts().FONT())
                            .size(11)
                            .color(now.palette().BRASS())
                        )
                    )
                )
                .add("growx, wmin 0",
                    label(Viewable.of(String.class, shown, windowWords, (it, words) -> "▣  " + words.SHOWS_YOU(it.showing())))
                    .isVisibleIf(showsElsewhere)
                    .withStyle(theme, (now, it) -> it
                        .componentFont(f -> f
                            .family(now.fonts().FONT())
                            .size(11)
                            .color(now.palette().FLAME())
                        )
                    )
                )
            )
            .add("top",
                button("").group(Skin.ICON_BUTTON)
                .isVisibleIf(awakeAndOut.viewAs(Boolean.class, it -> !it))
                .withStyle(Themed.of(folded, theme), (themed, it) -> {
                    var on = themed.item();
                    Palette p = themed.palette();
                    return it
                        .icon(SignSvgUtil.sign(on ? SignSvgUtil.UNFOLD : SignSvgUtil.FOLD, p.SUBTEXT(), p))
                        .padding(3, 5, 3, 5);
                })
                .withTooltip(Viewable.of(String.class, folded, windowWords, (on, words) ->
                    on ? words.SHOW_THIS_GENIES_CONVERSATIONS() : words.FOLD_THIS_GENIES_CONVERSATIONS_AWAY()
                ))
                .onClick(_ -> folded.update(From.VIEW, on -> !on))
            )
            // On a line of its own, whether the arrow is there or not.
            .add("newline, span 2, growx, wmin 0",
                conversationsOf(shown)
            );
    }

    // ─── a genie's conversations ───────────────────────────────────────────────────────────

    /// The genie's conversations, under its card, as two trees: those the runs of its scheduled
    /// jobs had, and the user's own, with ＋ on its line for a new one. Each opens from a line
    /// saying how many. A conversation is a row, and below it are its branches, one for each
    /// question asked differently. Clicking a row goes there; the row the genie is on is
    /// selected. Left of ＋, while there is one, the conversation it is on can be deleted.
    /// While the genie is not awake, the user can fold all of this away into its card.
    private UIForAnySwing<?, ?> conversationsOf(Var<Genie> shown) {
        UUID id = shown.get().id();
        Var<Conversations> conversations = shown.zoomTo(Genie::conversations, Genie::withConversations);
        Var<Fold> chats = conversations.zoomTo(Conversations::chatsFold, Conversations::withChatsFold);
        Var<Fold> jobs = conversations.zoomTo(Conversations::jobsFold, Conversations::withJobsFold);
        // The trees can be gone through while the genie answers; a new conversation waits for the answer.
        Val<Boolean> browsable = shown.viewAs(Boolean.class, it -> !it.phase().isBetween());
        // A new conversation needs the genie awake; while it answers, the new one waits.
        Val<Boolean> awake = shown.viewAs(Boolean.class, it -> it.phase().isAwake());
        Val<Boolean> idle = shown.viewAs(Boolean.class, it -> it.phase() != Genie.Phase.WORKING);
        // Delete is there only while a conversation is selected, and steps back while the genie
        // answers or wakes, rather than coming and going with it. A selection the user cleared
        // shows the overview, while the genie stays in its conversation: then it goes too.
        Val<Boolean> selected = shown.viewAs(Boolean.class, it ->
            !it.conversations().overview() && it.conversations().current().isPresent()
        );
        Val<Boolean> canForget = shown.viewAs(Boolean.class, it ->
            it.phase() != Genie.Phase.WORKING && !it.phase().isBetween()
        );
        return
            box("fill, wrap 1, ins 0, gap 2, hidemode 3", "[grow]")
            .isVisibleIf(shown.viewAs(Boolean.class, Genie::showsConversations))
            .add("growx, wmin 0",
                tree(
                    id,
                    jobs,
                    Viewable.of(String.class, conversations, windowWords, (it, words) -> words.SCHEDULED_RUNS(it.jobCount())),
                    windowWords.viewAsString(Lang.Window::SHOW_OR_HIDE_THE_CONVERSATIONS_OF_SCHEDULED_JOBS),
                    conversations.viewAs(Boolean.class, it -> it.jobCount() > 0),
                    Viewable.of(Tuple.classTyped(Talk.class), conversations, lang, Conversations::jobRuns),
                    browsable,
                    Optional.empty()
                )
            )
            .add("growx, wmin 0, gaptop 4",
                tree(
                    id,
                    chats,
                    Viewable.of(String.class, conversations, windowWords, (it, words) -> words.CONVERSATIONS(it.chatCount())),
                    windowWords.viewAsString(Lang.Window::SHOW_OR_HIDE_YOUR_CONVERSATIONS_WITH_THIS_GENIE),
                    Val.of(true),
                    Viewable.of(Tuple.classTyped(Talk.class), conversations, lang, Conversations::chats),
                    browsable,
                    Optional.of(
                        box("ins 0, gap 0, hidemode 3")
                        .add(
                            button("").group(Skin.ICON_BUTTON).isVisibleIf(selected).isEnabledIf(canForget)
                            .withStyle(palette, (p, it) -> it
                                .icon(SignSvgUtil.sign(SignSvgUtil.DELETE, p.SUBTEXT(), p))
                                .padding(1, 6, 1, 6)
                            )
                            .withTooltip(windowWords.viewAsString(Lang.Window::DELETE_THE_CONVERSATION_THIS_GENIE_IS_IN))
                            .onClick(_ -> confirmForget(id))
                        )
                        .add(
                            button("").group(Skin.ICON_BUTTON).isVisibleIf(awake).isEnabledIf(idle)
                            .withStyle(palette, (p, it) -> it
                                .icon(SignSvgUtil.sign(SignSvgUtil.NEW, p.SUBTEXT(), p))
                                .padding(1, 6, 1, 6)
                            )
                            .withTooltip(windowWords.viewAsString(Lang.Window::START_A_NEW_CONVERSATION_WITH_THIS_GENIE))
                            .onClick(_ -> app.startAfresh(id))
                        )
                    )
                )
            );
    }

    /// One tree of conversations: the line that opens it, then the tree in an area of the fold's
    /// height, which scrolls when the tree is taller, and a grip under it that the user drags to
    /// make the area taller or shorter.
    ///
    /// @param beside at the end of the line that opens it, such as a button that adds a row
    private UIForAnySwing<?, ?> tree(
        final UUID id,
        final Var<Fold> fold,
        final Val<String> count,
        final Val<String> tip,
        final Val<Boolean> present,
        final Val<Tuple<Talk>> rows,
        final Val<Boolean> browsable,
        final Optional<UIForAnySwing<?, ?>> beside
    ) {
        Val<Boolean> open = fold.viewAs(Boolean.class, Fold::shown);
        Val<Tuple<String>> here = Viewable.of(
            Tuple.classTyped(String.class),
            rows,
            state.viewAs(Conversations.class, it -> it.find(id).map(Genie::conversations).orElse(Conversations.NONE)),
            (shownRows, conversations) -> conversations.selectionIn(shownRows)
        );
        // The line that opens the tree brightens under the pointer, and so does the tree's row
        // under it, across the tree's width: the number of that row, or -1 for none.
        Var<Boolean> lineHovered = Var.of(false);
        Var<Integer> pointed = Var.of(-1);
        JScrollPane[] area = new JScrollPane[1];
        // A scroll pane lays out only what is inside it: when the tree grows, shrinks or is shown
        // or hidden, Swing marks the card as needing a new layout but never gives it one. A later
        // layout may then still reserve the tree's old room. Told here, the card is laid out anew.
        ComponentAdapter relayout = new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { area[0].getParent().revalidate(); }
            @Override public void componentShown(ComponentEvent event)   { area[0].getParent().revalidate(); }
            @Override public void componentHidden(ComponentEvent event)  { area[0].getParent().revalidate(); }
        };
        var treeFoldSymbolText = Viewable.of(String.class, open, count, (on, words) -> (on ? "▾  " : "▸  ") + words);
        return
            box("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .isVisibleIf(present)
            .add("growx, wmin 0",
                box("fill, ins 0, gap 0", "[grow][]")
                .add("growx, wmin 0",
                    label(treeFoldSymbolText)
                    .group(Skin.META).withCursor(UI.Cursor.HAND)
                    .withStyle(Themed.of(lineHovered, theme), (themed, it) -> {
                        var on = themed.item();
                        Palette p = themed.palette();
                        return on ? it.componentFont(f -> f.color(p.TEXT())) : it;
                    })
                    .withTooltip(tip)
                    .onMouseEnter(_ -> lineHovered.set(true))
                    .onMouseExit(_ -> lineHovered.set(false))
                    .onMouseClick(_ -> fold.update(From.VIEW, Fold::toggled))
                )
                .applyIfPresent(beside.map(it -> line -> line.add(it)))
            )
            .add("growx, wmin 0, hmin 0",
                scrollPane(conf -> conf.fitWidth(true))
                .withEmptyBorder(0).withMinSize(0, 0)
                .peek(it -> area[0] = it)
                .peek(it -> it.addComponentListener(relayout))
                .isVisibleIf(open)
                .withHorizontalScrollBarPolicy(UI.Active.NEVER)
                .withVerticalScrollIncrement(16)
                // At most the fold's height; a tree of a few rows takes only what it needs.
                .withMaxHeight(fold.viewAs(Integer.class, Fold::height))
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add(
                    // In a panel of its own: on its own, a tree asks its scroll pane for room for
                    // twenty rows, however many it has.
                    panel("fill, ins 0").withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                    .peek(it -> it.addComponentListener(relayout))
                    .add("grow, wmin 0",
                        // A row's tooltip is shown over the row, as its text running on: see RowReveal.
                        UI.trees(rows, conf -> conf
                            .nodesOf(Talk.Chat.class, it -> it
                                .children(Talk.Chat::branches)
                                .text(Talk.Chat::title)
                                .toolTip(chat ->
                                    chat.title() + " — " + (
                                        chat.turns() == 0
                                            ? windowWords.get().ITS_FIRST_QUESTION_WAS_ASKED_DIFFERENTLY()
                                            : questions(chat.turns(), chat.branches())
                                    )
                                )
                            )
                            .nodesOf(Talk.Branch.class, it -> it
                                .children(Talk.Branch::forks)
                                .text(Talk.Branch::title)
                                .toolTip(branch -> branch.title() + " — " + questions(branch.turns(), branch.forks()))
                            )
                            .leafWhenEmpty(true)
                        )
                        // A little taller than the text, so the rows breathe. Plain Swing, which
                        // any look-and-feel keeps; the text is centred in the row. SwingTree scales it.
                        .withRowHeight(ROW_HEIGHT)
                        .peek(it -> RowReveal.on(it, palette))
                        .isEnabledIf(browsable)
                        .withSelection(here)
                        .onSelection(it -> {
                            if (it.selection().isEmpty()) {
                                // The other tree is also cleared by the selection binding. Only
                                // clearing this tree's current selection asks for the overview.
                                if (!here.get().isEmpty())
                                    state.update(From.VIEW, s ->
                                        s.update(id, g -> g.withConversations(g.conversations().withOverview(true)))
                                    );
                            }
                            else
                                goTo(id, it.leadPath(), it.lead());
                        })
                        .onMouseMove(it -> {
                            JTree tree = it.getComponent();
                            // In the tree's own pixels, as its rows are: mouseX() and mouseY() are unscaled.
                            int row = RowReveal.rowAt(tree, it.getEvent().getX(), it.getEvent().getY());
                            pointed.set(row);
                            boolean clickable = row >= 0 && tree.isEnabled();
                            tree.setCursor(Cursor.getPredefinedCursor(clickable ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                        })
                        .onMouseExit(_ -> pointed.set(-1))
                        .withStyle(Themed.of(pointed, theme), (themed, it) -> {
                            var row = themed.item();
                            Palette p = themed.palette();
                            JTree tree = it.component();
                            return
                                it.backgroundColor(p.TRANSPARENT())
                                .componentFont(f -> f.family(themed.fonts().FONT()).size(12).color(p.TEXT()))
                                .painter(UI.Layer.BACKGROUND, g -> {
                                    Rectangle bounds = row < 0 || !tree.isEnabled() ? null : tree.getRowBounds(row);
                                    if (bounds == null) return;
                                    // SwingTree scales a painter's units to pixels; the tree's rows are in pixels.
                                    g.scale(1 / UI.scale(), 1 / UI.scale());
                                    g.setColor(ViewPartsUtil.withAlpha(p.BORDER(), 170));
                                    // Inset a little, so neighbouring rows keep a gap between them.
                                    int gap = UI.scale(ROW_GAP);
                                    g.fillRoundRect(0, bounds.y + gap, tree.getWidth(), bounds.height - 2 * gap, UI.scale(8), UI.scale(8));
                                });
                        })
                    )
                )
            )
            .add("growx, wmin 0, h 9!",
                grip(
                    fold,
                    () -> UI.unscale(area[0].getHeight()),
                    open,
                    windowWords.viewAsString(Lang.Window::DRAG_TO_MAKE_THIS_LIST_TALLER_OR_SHORTER)
                )
            );
    }

    /// The grip under a list that folds: the user drags it to make the list's area taller or
    /// shorter, and all the way up to fold the list away.
    ///
    /// @param areaHeight how tall the list's area is now, which for a short list is less than
    ///                   the fold's height
    private UIForAnySwing<?, ?> grip(
        final Var<Fold> fold,
        final IntSupplier areaHeight,
        final Val<Boolean> shown,
        final Val<String> tip
    ) {
        // Where a drag began: the pointer's height on the screen, the area's, and the fold's.
        int[] dragFrom = new int[3];
        return
            panel().withCursor(UI.Cursor.RESIZE_BOTTOM)
            .isVisibleIf(shown)
            .withTooltip(tip)
            .withStyle(palette, (p, it) -> {
                int width = it.componentWidth(), height = it.componentHeight();
                return it.backgroundColor(p.TRANSPARENT()).painter(UI.Layer.CONTENT, g -> grip(p, g, width, height));
            })
            .onMousePress(it -> {
                dragFrom[0] = UI.unscale(it.mouseYOnScreen());
                dragFrom[1] = areaHeight.getAsInt();
                dragFrom[2] = fold.get().height();
            })
            .onMouseDrag(it ->
                fold.update(From.VIEW, f -> f
                    .withHeight(dragFrom[1] + UI.unscale(it.mouseYOnScreen()) - dragFrom[0])
                )
            )
            .onMouseRelease(_ ->
                fold.update(From.VIEW, f -> f.released(dragFrom[2]))
            );
    }

    /// A grip: a thin line along its length, like a split pane's divider, with a short raised
    /// handle in its middle. Across a wide grip, such as one under a tree; down a tall one, such
    /// as the one between the chat and the desktop.
    private static void grip(final Palette p, final Graphics2D g, final int width, final int height) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (width < height) g.rotate(Math.PI / 2, width / 2.0, width / 2.0);
        int length = Math.max(width, height), middle = Math.min(width, height) / 2;
        g.setColor(p.BORDER());
        g.fillRect(0, middle, length, 1);
        g.setColor(p.SUBTEXT());
        g.fillRoundRect(length / 2 - 14, middle - 1, 28, 3, 3, 3);
    }

    /// The end of an island that reaches into a grip beside it: `x, y, width, height` of the
    /// island, of which the grip shows the part inside it, with the island's round corners.
    private static void shore(final Graphics2D g, final Color ground, int x, int y, int width, int height) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(ground);
        g.fill(new RoundRectangle2D.Double(x, y, width, height, Look.ARC, Look.ARC));
    }

    /// A grip between two islands: only a short raised handle in the middle of its sea, `width`
    /// by `height`, which needs no line to say where either island ends.
    private static void handle(final Palette p, final Graphics2D g, final int width, final int height) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(p.BORDER());
        if (width < height) g.fillRoundRect(width / 2 - 1, height / 2 - 14, 3, 28, 3, 3);
        else g.fillRoundRect(width / 2 - 14, height / 2 - 1, 28, 3, 3, 3);
    }

    /// How long a conversation or a branch is, with `forks` the branches it splits into: the
    /// first of them is the one it goes on in, every other one a question asked differently.
    private String questions(int turns, Tuple<Talk.Branch> forks) {
        return windowWords.get().QUESTIONS_THEN_ASKED_DIFFERENTLY(turns, Math.max(0, forks.size() - 1));
    }

    /// The user clicked a row of a genie's tree, and goes to the row's last entry. The row the
    /// genie is on already, which the tree selects by itself, goes nowhere.
    private void goTo(UUID id, Tuple<String> path, Optional<Talk> row) {
        state.get().find(id).ifPresent(genie -> {
            if (path.isEmpty() || row.isEmpty())
                return;
            if (path.equals(genie.conversations().herePath())) {
                state.update(From.VIEW, s ->
                    s.select(id).update(id, g -> g.withConversations(g.conversations().withOverview(false)))
                );
                return;
            }
            genie.conversations().fileOf(path.first()).ifPresent(file -> {
                follow.ifPresent(FollowTheEnd::toEnd);
                app.goTo(id, file, row.get().leaf());
            });
        });
    }

    private void confirmForget(UUID id) {
        state.get().find(id).flatMap(genie -> genie.conversations().current()).ifPresent(doomed -> {
            Lang.Dialogs words = state.get().lang().DIALOGS();
            ConfirmAnswer answer =
                UI.confirmation(words.DELETE_THE_CONVERSATION_FOR_GOOD_WITH_ALL_ITS_BRANCHES(doomed.title(state.get().lang())))
                .titled(words.DELETE_A_CONVERSATION())
                .yesOption(words.DELETE()).noOption(words.KEEP()).cancelOption("").defaultOption(ConfirmAnswer.NO)
                .show();
            if (answer == ConfirmAnswer.YES) app.forget(id, doomed.file());
        });
    }

    // ─── the main area: a conversation, a schedule, a history, or the settings ─────────────

    private UIForAnySwing<?, ?> mainArea() {
        Val<Boolean> onChat = page.viewAs(Boolean.class, it -> it == GeniesState.Page.CHAT);
        Val<Boolean> onSchedule = page.viewAs(Boolean.class, it -> it == GeniesState.Page.SCHEDULE);
        Val<Boolean> onHistory = page.viewAs(Boolean.class, it -> it == GeniesState.Page.HISTORY);
        Val<Boolean> onHostAccess = page.viewAs(Boolean.class, it -> it == GeniesState.Page.HOST_ACCESS);
        Val<Boolean> onActions = page.viewAs(Boolean.class, it -> it == GeniesState.Page.ACTIONS);
        Val<Boolean> onNotifications = page.viewAs(Boolean.class, it -> it == GeniesState.Page.NOTIFICATIONS);
        Val<Boolean> onSettings = page.viewAs(Boolean.class, it -> it == GeniesState.Page.SETTINGS);
        Val<Boolean> hasGenies = state.viewAs(Boolean.class, GeniesState::hasGenies);
        return
            box("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .add("growx, wmin 0", header(Viewable.of(Boolean.class, onSettings, hasGenies, (a, b) -> !a && b)))
            // Not over the notifications: the question is on top of them there.
            .add("growx, wmin 0", requestForPermission(Viewable.of(Boolean.class, page, hasGenies, (it, b) -> it != GeniesState.Page.SETTINGS && it != GeniesState.Page.NOTIFICATIONS && b)))
            .add("grow, push, wmin 0", conversation(Viewable.of(Boolean.class, onChat, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", schedulePage.view(Viewable.of(Boolean.class, onSchedule, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", historyPage.view(Viewable.of(Boolean.class, onHistory, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", hostAccessPage.view(Viewable.of(Boolean.class, onHostAccess, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", actionsPage.view(Viewable.of(Boolean.class, onActions, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", notificationsPage.view(Viewable.of(Boolean.class, onNotifications, hasGenies, (a, b) -> a && b)))
            .add("grow, push, wmin 0", SettingsPage.of(state, app, Viewable.of(Boolean.class, onSettings, hasGenies, (a, b) -> a || !b)));
    }


    private UIForAnySwing<?, ?> header(Val<Boolean> visible) {
        Val<Boolean> onChat = page.viewAs(Boolean.class, it -> it == GeniesState.Page.CHAT);
        Val<Boolean> awake = Viewable.of(Boolean.class, phase, onChat, (it, chat) -> it.isAwake() && chat);
        Val<Boolean> working = phase.viewAs(Boolean.class, it -> it == Genie.Phase.WORKING);
        Val<Boolean> wide = state.viewAs(Boolean.class, GeniesState::roomForWords);
        // A quick way to sleep, while the header has room; in a narrow one, the genie's actions have it.
        // A genie whose lamp is still being lit can be put to sleep too: its lamp stops starting.
        Val<Boolean> canSleepHere = Viewable.of(Boolean.class, genie, state, (it, s) -> it.canSleep() && s.roomForPages());
        // The list of genies says when something went wrong; while it is hidden, the header does.
        Val<Boolean> hiddenTroubles = state.viewAs(Boolean.class, it -> !it.genieList().shown() && !it.troubles().isEmpty());
        return
            panel("fill, ins 0, gap 10, hidemode 3", "[]0[30!][grow][]").group(Skin.HEADER)
            .isVisibleIf(visible)
            // Its sea is taken from its padding. At the top, the title bar is the sea, unless the
            // list of genies is above it.
            .withStyle(state.viewAs(Boolean.class, it -> it.narrow() && it.genieList().shown() && it.hasGenies()), (below, it) -> {
                int top = below ? Look.SEA_ABOVE : 0;
                return it.margin(top, Look.CANAL, Look.SEA_BELOW, 0).padding(10 - top, 16 - Look.CANAL, 11 - Look.SEA_BELOW, 16);
            })
            // Each part has its cell, and the hidden ones' gaps go with them, so the others keep
            // their places.
            // Not this genie's: what went wrong anywhere in Genies, so it stays first, under ☰.
            .add("cell 0 0, gapright 10",
                button(state.viewAsString(it -> "⚠ " + it.troubles().size())).group(Skin.QUIET_BUTTON)
                .isVisibleIf(hiddenTroubles)
                .withStyle(palette, (p, it) -> it
                    .backgroundColor(p.TROUBLE_WASH())
                    .border(1, p.TROUBLE())
                    .padding(3, 8, 3, 8)
                    .componentFont(f -> f.color(p.TROUBLE()))
                )
                .withTooltip(headerWords.viewAsString(Lang.Header::SOMETHING_WENT_WRONG_IN_GENIES_NOT_ONLY_IN_THIS_GENIE))
                .onClick(_ -> showTroublesOrNotifications())
            )
            .add("cell 1 0", ViewPartsUtil.lamp(phase, palette, 30))
            .add("cell 2 0, growx, wmin 0",
                box("fill, wrap 1, ins 0, gap 0")
                .add("growx, wmin 0",
                    label(name).group(Skin.TITLE)
                    .withTooltip(headerWords.viewAsString(Lang.Header::DOUBLE_CLICK_TO_RENAME))
                    .onMouseClick(it -> { if (it.clickCount() == 2) rename(genie.get().id()); })
                )
                .add("growx, wmin 0", waving(label(Viewable.of(String.class, genie, lang, Genie::status)).group(Skin.SUBTITLE), genie))
            )
            // One group on the right, so buttons that are hidden leave no gap behind. The pages
            // come last, at the edge: the buttons before them come and go with the genie's phase
            // and page, and the token count grows, and the name's cell gives or takes that room,
            // so the pages never move.
            .add("cell 3 0",
                box("ins 0, gap 10, hidemode 3, aligny center")
                .add(
                    label(Viewable.of(String.class, genie, headerWords, (it, words) -> words.TOKENS(it.tokens())))
                    .group(Skin.META)
                    .isVisibleIf(wide)
                    .withTooltip(headerWords.viewAsString(Lang.Header::TOKENS_THE_MODEL_COUNTED_FOR_THIS_GENIE_SINCE_GENIES_STARTED))
                )
                .add(
                    toggleButton(worded(Lang.Header::DESKTOP), desktopShown).group(Skin.QUIET_BUTTON).isVisibleIf(awake)
                    .withStyle(Themed.of(desktopShown, theme), (themed, it) -> keptPressed(themed, SignSvgUtil.DESKTOP, themed.palette().TEXT(), it))
                    .withTooltip(headerWords.viewAsString(Lang.Header::DESKTOP_WATCH_THE_GENIES_DESKTOP_AND_USE_IT))
                )
                .add(
                    button(worded(Lang.Header::STOP)).group(Skin.QUIET_BUTTON).isVisibleIf(working)
                    .withStyle(palette, (p, it) -> it.icon(SignSvgUtil.sign(SignSvgUtil.STOP, p.TEXT(), p)))
                    .withTooltip(headerWords.viewAsString(Lang.Header::STOP_WHAT_THE_GENIE_IS_DOING))
                    .onClick(_ -> app.stop(genie.get().id()))
                )
                .add(
                    button(worded(Lang.Header::SLEEP)).group(Skin.QUIET_BUTTON).isVisibleIf(canSleepHere)
                    .withStyle(palette, (p, it) -> it.icon(SignSvgUtil.sign(SignSvgUtil.SLEEP, p.TEXT(), p)))
                    .withTooltip(headerWords.viewAsString(Lang.Header::SLEEP_END_THE_GENIES_SANDBOX))
                    .onClick(_ -> app.sleep(genie.get().id()))
                )
                .add(pages())
                .add("gapleft 2", bell())
            )
            .add("cell 0 1, span 4, growx, wmin 0", pagesBelow());
    }

    /*
     *  The bell, at the right edge of the header, after the switch between the pages and apart
     *  from it: not one of the genie's pages, but what its lamp asked and told the user, which
     *  the bell shows over whichever page the user is on, and goes back to that page from.
     *
     *      [💬 Chat | ⚡ Actions | 📅 Schedule | 🕘 History | 🏠 Access]  (🔔)
     *
     *  Round, as the `?` of the host access page, and pressed in while it shows the
     *  notifications. While something worth a look came since the user last looked, or a
     *  question waits on them, or something went wrong in Genies, a dot of flame sits on it.
     */
    private UIForAnySwing<?, ?> bell() {
        Val<Boolean> open = page.viewAs(Boolean.class, it -> it == GeniesState.Page.NOTIFICATIONS);
        Val<Boolean> needsALook = Viewable.of(Boolean.class, genie, state, (it, s) ->
            it.notifications().needsALook(s.now()) || !s.troubles().isEmpty()
        );
        Val<Bell> looks = Viewable.of(Bell.class, open, needsALook, Bell::new);
        return
            button("").group(Skin.ICON_BUTTON)
            .withTooltip(Viewable.of(String.class, looks, headerWords, (it, words) ->
                it.open() ? words.BACK_FROM_THE_NOTIFICATIONS()
                : it.needsALook() ? words.NOTIFICATIONS_SOMETHING_NEW_NEEDS_A_LOOK()
                : words.NOTIFICATIONS_WHAT_THE_GENIES_LAMP_ASKED_AND_TOLD_YOU()
            ))
            .withStyle(Themed.of(looks, theme), (themed, it) -> {
                Bell bell = themed.item();
                Palette p = themed.palette();
                Color pen = Look.ink(bell.open(), p, bell.needsALook() ? p.TEXT() : p.SUBTEXT());
                return Look.pressedIn(bell.open(), p, Look.outlined(p, it)
                    .prefSize(30, 30).minSize(30, 30).maxSize(30, 30)
                    .padding(0)
                    .borderRadius(15)
                    .border(1, p.BORDER())
                    .icon(SignSvgUtil.sign(SignSvgUtil.bell(bell.needsALook() && !bell.open() ? Optional.of(p.FLAME()) : Optional.empty()), pen, p)));
            })
            .onClick(_ -> toggleNotifications());
    }

    /// How the bell looks: whether it shows the notifications, and whether something needs a look.
    private record Bell(boolean open, boolean needsALook) {}

    /// Shows the selected genie's notifications, or goes back to the page the user was on before.
    private void toggleNotifications() {
        state.update(From.VIEW, it -> it.withNotificationsShown(it.page() != GeniesState.Page.NOTIFICATIONS));
    }

    /// The user looked at genie `id`'s notifications. Later, not while the state tells its views
    /// of a change.
    private void seen(UUID id) {
        if (id == null || id.equals(GeniesState.NONE)) return;
        SwingUtilities.invokeLater(() -> state.update(From.VIEW, s -> s.update(id, it -> it.withNotifications(it.notifications().seenAt(Instant.now())))));
    }

    /// What went wrong: on the notifications page, while there are genies to show it beside, and
    /// in a dialog otherwise.
    private void showTroublesOrNotifications() {
        if (!state.get().hasGenies()) {
            showTroubles();
            return;
        }
        state.update(From.VIEW, it -> it.withNotificationsShown(true));
    }

    /*
     *  The banner's words stand beside its two buttons; on a page narrower than
     *  BANNER_IN_ONE_ROW_FROM, they would be squeezed into a column a few words wide, so the
     *  buttons go under them, to the right:
     *
     *      from BANNER_IN_ONE_ROW_FROM   [what it asks, what the answer means …   Refuse  Allow]
     *      narrower                      [what it asks, what the answer means ………………………………]
     *                                    [                                    Refuse  Allow]
     *
     *  The width is the page's, as the state has it: [GeniesState#area].
     */
    private static final int BANNER_IN_ONE_ROW_FROM = 560;
    /// The words, the quiet button and the flame button, in this order.
    private static final Layout BANNER_IN_ONE_ROW = bannerLayout("[grow][][]", "cell 0 0, growx, wmin 0", "cell 1 0", "cell 2 0");
    private static final Layout BUTTONS_UNDER_THE_WORDS = bannerLayout("[grow][][]", "cell 0 0, span 3, growx, wmin 0", "cell 1 1", "cell 2 1");

    private static Layout bannerLayout(String columns, String words, String quiet, String flame) {
        return
            Layout.mig(LayoutConstraint.of("fill, ins 0, gap 12, hidemode 3"), LayoutConstraint.of(columns), LayoutConstraint.of(""))
            .withChildConstraints(MigAddConstraint.of(words), MigAddConstraint.of(quiet), MigAddConstraint.of(flame));
    }

    /// What the banner under the header shows about the selected genie's lamp: the oldest question
    /// it still waits on the user's answer to, or else the oldest web server it published that
    /// the user did not put away yet, or nothing. Each is one of the genie's [Notifications].
    private sealed interface Banner {
        record Nothing() implements Banner {}
        record Asking(Notifications.Question question) implements Banner {}
        record Link(Notifications.Notification shown, Notifications.Published server) implements Banner {}
    }

    /// What the banner shows of `notifications` at `now`. A question comes first: the lamp waits
    /// only [Notifications#PATIENCE] for an answer, and a link waits as long as the user likes.
    private static Banner banner(Notifications notifications, Instant now) {
        for (Notifications.Notification waiting : notifications.waitingAt(now))
            if (waiting.about() instanceof Notifications.Question question) return new Banner.Asking(question);
        for (Notifications.Notification shown : notifications.links())
            if (shown.about() instanceof Notifications.Published server) return new Banner.Link(shown, server);
        return new Banner.Nothing();
    }

    /// What the banner says, in two lines: what it is about, and what the user's answer means.
    private static String saying(Banner banner, String genie, Lang.Header words) {
        return switch (banner) {
            case Banner.Nothing _ -> "";
            case Banner.Asking asking -> switch (asking.question()) {
                case Notifications.HostTool tool -> words.ASKS_YOU_TO_ALLOW(genie, tool.what());
                case Notifications.WebPort port -> words.ASKS_TO_PUBLISH_THE_WEB_SERVER_IT_STARTED_ON_PORT(genie, port.sandboxPort());
            };
            case Banner.Link link -> words.LISTENS_ON_A_PORT_YOUR_BROWSER_CAN_NOW_REACH(genie, link.server().sandboxPort(), link.server().link().toString());
        };
    }

    private static String meaning(Banner banner, Lang.Header words) {
        return switch (banner) {
            case Banner.Nothing _ -> "";
            case Banner.Asking asking -> switch (asking.question()) {
                case Notifications.HostTool _ -> words.A_MODEL_ALLOWED_IT_ALREADY_THIS_ONE_NEEDS_YOU_TOO();
                case Notifications.WebPort _ -> words.ALLOW_GIVES_IT_A_LINK_ONLY_THIS_COMPUTERS_BROWSER_CAN_OPEN();
            };
            case Banner.Link _ -> words.THE_LINK_IS_AN_OPENING_INTO_THE_SANDBOX();
        };
    }

    /// Under the header on every page of the genie: a request the selected genie's lamp asks the
    /// user to allow, such as running a program or publishing a web server, with Refuse and
    /// Allow; or a web server it published, with its link, Open and Dismiss. The oldest request
    /// first; the next one, if any, takes its place once the user decided. The lamp refuses a
    /// request nobody decided about after [Notifications#PATIENCE], and it goes away then. A link
    /// stays until the user dismisses it, or the lamp goes out.
    private UIForAnySwing<?, ?> requestForPermission(Val<Boolean> visible) {
        Val<Banner> banner = Viewable.of(Banner.class, genie, state, (it, s) -> banner(it.notifications(), s.now()));
        Val<Boolean> shown = Viewable.of(Boolean.class, visible, banner, (on, what) -> on && !(what instanceof Banner.Nothing));
        Val<Boolean> link = banner.viewAs(Boolean.class, it -> it instanceof Banner.Link);
        Val<Layout> layout = state.viewAs(Layout.class, it -> it.area().width() >= BANNER_IN_ONE_ROW_FROM ? BANNER_IN_ONE_ROW : BUTTONS_UNDER_THE_WORDS);
        return
            panel().withLayout(layout)
            .isVisibleIf(shown)
            .group(Skin.BANNER)
            .add(
                box("fill, wrap 1, ins 0, gap 2", "[grow]")
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        Viewable.of(String.class, state, banner, (s, what) -> saying(what, s.genie().name(), s.lang().HEADER())),
                        Palette::TEXT,
                        Val.of(true)
                    )
                )
                .add("growx, wmin 0", ViewPartsUtil.note(theme, Viewable.of(String.class, banner, headerWords, GeniesView::meaning), Val.of(true)))
            )
            .add(
                button(Viewable.of(String.class, link, headerWords, (isLink, words) -> isLink ? words.DISMISS() : words.REFUSE())).group(Skin.QUIET_BUTTON)
                .onClick(_ -> {
                    switch (banner.get()) {
                        case Banner.Asking asking -> app.decidePermission(genie.get().id(), asking.question().id(), false);
                        case Banner.Link shownLink -> genie.update(From.VIEW, it -> it.withNotifications(it.notifications().putAway(shownLink.shown())));
                        case Banner.Nothing _ -> {}
                    }
                })
            )
            .add(
                button(Viewable.of(String.class, link, headerWords, (isLink, words) -> isLink ? words.OPEN() : words.ALLOW())).group(Skin.FLAME_BUTTON)
                .withTooltip(Viewable.of(String.class, link, headerWords, (isLink, words) -> isLink ? words.OPEN_IT_IN_YOUR_BROWSER() : ""))
                .onClick(_ -> {
                    switch (banner.get()) {
                        case Banner.Asking asking -> app.decidePermission(genie.get().id(), asking.question().id(), true);
                        case Banner.Link shownLink -> app.openInBrowser(shownLink.server().link());
                        case Banner.Nothing _ -> {}
                    }
                })
            );
    }

    /*
     *  The pages of a genie as one switch in the header. The header makes room in steps as it
     *  narrows: first the parts drop their words and keep their signs, as its other buttons do;
     *  then the switch nests, into Chat and Manage, and the pages Manage gathers come as a row of
     *  their own under the header, while the user is on one of them:
     *
     *      wide        [💬 Chat | ⚡ Actions | 📅 Schedule 3 | 🕘 History | 🏠 Access]
     *      narrower    [💬 | ⚡ | 📅 3 | 🕘 | 🏠]
     *      narrow      [💬 | ⫶]               on the chat
     *                  [💬 | ⫶]               on any other of its pages, lit on Manage
     *                  [⚡ Actions | 📅 Schedule 3 | 🕘 History | 🏠 Access]
     *
     *  Which of these shows is the state's, [GeniesState#roomForPages] and [GeniesState#pagesBelow];
     *  each is made once, and shown or hidden.
     */
    private UIForAnySwing<?, ?> pages() {
        Val<Boolean> wide = state.viewAs(Boolean.class, GeniesState::roomForWords);
        Val<Boolean> roomForPages = state.viewAs(Boolean.class, GeniesState::roomForPages);
        Val<Boolean> managing = page.viewAs(Boolean.class, GeniesState.Page::managing);
        return
            box("ins 0, gap 0, hidemode 3")
            .add(
                switchOfPages().isVisibleIf(roomForPages)
                .add(part(GeniesState.Page.CHAT, wide))
                .add(part(GeniesState.Page.ACTIONS, wide))
                .add(part(GeniesState.Page.SCHEDULE, wide))
                .add(part(GeniesState.Page.HISTORY, wide))
                .add(part(GeniesState.Page.HOST_ACCESS, wide))
            )
            .add(
                switchOfPages().isVisibleIf(roomForPages.viewAs(Boolean.class, it -> !it))
                .add(part(GeniesState.Page.CHAT, wide))
                .add(
                    half(Val.of(""), SignSvgUtil.MANAGE, managing)
                    .withTooltip(headerWords.viewAsString(Lang.Header::MANAGE_THE_GENIES_ACTIONS_SCHEDULE_HISTORY_AND_HOST_ACCESS))
                    .onClick(_ -> page.update(From.VIEW, it -> it.managing() ? it : GeniesState.Page.ACTIONS))
                )
            );
    }

    /// The row under a narrow header with the pages Manage gathers, each part as wide as the next,
    /// so they reach across the window, easy to hit with a finger.
    private UIForAnySwing<?, ?> pagesBelow() {
        Val<Boolean> words = state.viewAs(Boolean.class, GeniesState::roomForWordsBelow);
        return
            switchOfPages()
            .withLayout("fillx, ins 2, gap 2", "[grow, sg, fill][grow, sg, fill][grow, sg, fill][grow, sg, fill]")
            .isVisibleIf(state.viewAs(Boolean.class, GeniesState::pagesBelow))
            .add(part(GeniesState.Page.ACTIONS, words))
            .add(part(GeniesState.Page.SCHEDULE, words))
            .add(part(GeniesState.Page.HISTORY, words))
            .add(part(GeniesState.Page.HOST_ACCESS, words));
    }

    /// The well a switch between pages stands in, whose lit part stands out of it.
    private UIForBox<JBox> switchOfPages() {
        return ViewPartsUtil.pageSwitch(palette);
    }

    /// The part of a switch that goes to `to`, with its words while `words` holds. The schedule's
    /// says how many jobs it has, once they were read.
    private UIForButton<JButton> part(GeniesState.Page to, Val<Boolean> words) {
        Val<String> text = Viewable.of(String.class, genie, Viewable.of(String.class, words, headerWords, (worded, header) ->
            !worded ? "" : switch (to) {
                case SCHEDULE -> header.SCHEDULE() + "  ";
                case HISTORY -> header.HISTORY();
                case HOST_ACCESS -> header.ACCESS();
                case ACTIONS -> header.ACTIONS();
                default -> header.CHAT();
            }
        ), (shown, worded) -> switch (to) {
            case SCHEDULE -> {
                int jobs = shown.schedule().jobs().size();
                yield worded + (jobs == 0 ? "" : jobs);
            }
            default -> worded;
        });
        String sign = switch (to) {
            case SCHEDULE -> SignSvgUtil.SCHEDULE;
            case HISTORY -> SignSvgUtil.HISTORY;
            case HOST_ACCESS -> SignSvgUtil.HOST_ACCESS;
            case ACTIONS -> SignSvgUtil.ACTIONS;
            default -> SignSvgUtil.CHAT;
        };
        Val<String> tooltip = headerWords.viewAsString(header -> switch (to) {
            case SCHEDULE -> header.SCHEDULE_WHEN_JOBS_WAKE_THE_GENIE_AND_WHAT_THEY_DID();
            case HISTORY -> header.HISTORY_THE_MOMENTS_THE_GENIES_HOME_WAS_SAVED_AT();
            case HOST_ACCESS -> header.HOST_ACCESS_WHETHER_THE_GENIE_MAY_REACH_THIS_COMPUTER();
            case ACTIONS -> header.ACTIONS_RENAME_SAVE_WAKE_OR_SLEEP_LINK_ITS_FOLDERS_OR_DELETE_THE_GENIE();
            default -> header.CHAT_TALK_WITH_THE_GENIE();
        });
        return
            half(text, sign, page.viewAs(Boolean.class, it -> it == to))
            .withTooltip(tooltip)
            .onClick(_ -> page.set(From.VIEW, to));
    }

    /// One part of the switch between pages: its sign, and its words while there is room.
    private UIForButton<JButton> half(Val<String> text, String sign, Val<Boolean> shown) {
        return ViewPartsUtil.pageSwitchButton(theme, text, sign, shown, Val.of(false), false);
    }

    /*
     *  The chat and the genie's desktop share the area, with a grip between them that the user
     *  drags to give one more room and the other less:
     *
     *      side by side, from SIDE_BY_SIDE_FROM wide       one under the other, narrower
     *
     *      ┌────────────┬─┬──────────────────────┐        ┌────────────────────┐
     *      │            │ │                      │        │ the chat           │
     *      │  the chat  │┃│  the desktop         │        ├──────── ━━ ────────┤
     *      │            │ │                      │        │ the desktop        │
     *      └────────────┴─┴──────────────────────┘        └────────────────────┘
     *        chatPart   GRIP  the rest                       chatPart, GRIP, desktopPart
     *
     *  How long each is comes from the state's Split. Nothing is rebuilt when the user drags or
     *  the arrangement changes: the layout is a value, made from the state. Inside a scroll pane,
     *  nothing stretches to the window's height, so the heights are stated too. The state has the
     *  area's height in tens, so the last row may grow by the few units more the area has.
     */
    private static Layout arrangement(GeniesState it) {
        LayoutConstraint fill = LayoutConstraint.of("fill, ins 0, gap 0, hidemode 3");
        if (!it.desktopOnScreen())
            return
                Layout.mig(fill, LayoutConstraint.of("[grow]"), LayoutConstraint.of("[" + it.height() + ", grow]"))
                .withChildConstraints(MigAddConstraint.of("cell 0 0, grow, wmin 0"));
        if (it.sideBySide())
            return
                Layout.mig(
                    fill,
                    LayoutConstraint.of("[" + it.chatPart() + "!][" + Split.GRIP + "!][grow]"),
                    LayoutConstraint.of("[" + it.height() + ", grow]")
                )
                .withChildConstraints(
                    MigAddConstraint.of("cell 0 0, grow, wmin 0"),
                    MigAddConstraint.of("cell 1 0, grow"),
                    MigAddConstraint.of("cell 2 0, grow, wmin 0")
                );
        return
            Layout.mig(
                fill,
                LayoutConstraint.of("[grow]"),
                LayoutConstraint.of("[" + it.chatPart() + "!][" + Split.GRIP + "!][" + it.desktopPart() + ", grow]")
            )
            .withChildConstraints(
                MigAddConstraint.of("cell 0 0, grow, wmin 0"),
                MigAddConstraint.of("cell 0 1, grow"),
                MigAddConstraint.of("cell 0 2, grow, wmin 0")
            );
    }

    /// The sea around the chat, in the window's units: above it, and around it where no desktop is
    /// beside or below it. The chat's parts reach into it, so that they stay where they are.
    private Val<java.awt.Insets> chatSea() {
        return state.viewAs(java.awt.Insets.class, it -> new java.awt.Insets(
            Look.SEA_ABOVE, 0,
            it.desktopOnScreen() && !it.sideBySide() ? 0 : Look.SEA_BELOW,
            it.desktopOnScreen() && it.sideBySide() ? 0 : Look.CANAL
        ));
    }

    /// The chat, and with it the genie's desktop when the user watches.
    private UIForAnySwing<?, ?> conversation(Val<Boolean> visible) {
        Val<Boolean> shown = state.viewAs(Boolean.class, GeniesState::desktopOnScreen);
        return
            scrollPane(conf -> conf.fitWidth(true)).group(Skin.PAGE_SCROLL).withEmptyBorder(0)
            .isVisibleIf(visible)
            .withHorizontalScrollBarPolicy(UI.Active.NEVER)
            .withVerticalScrollIncrement(24)
            // The area measures itself: its width decides the arrangement, its height the heights.
            .onResize(it -> state.update(From.VIEW, s -> s.withArea(it.getWidth(), it.getHeight())))
            .add(
                panel(state.viewAs(Layout.class, GeniesView::arrangement)).withMinSize(0, 0)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add(
                    panel("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]", "[grow, shrinkprio 200][]").group(Skin.PAGE)
                    .withMinSize(0, 0)
                    // The chat keeps its sea in its parts' own room at its edges, so they stay
                    // where they are, rather than giving it up from a scroll bar as a page does.
                    // Toward the desktop, the grip between them is the canal.
                    .withStyle(chatSea(), (sea, it) -> it.margin(sea.top, sea.right, sea.bottom, sea.left).padding(-sea.top, -sea.right, -sea.bottom, -sea.left))
                    // The composer attaches files to the draft; elsewhere they go straight to the inbox.
                    .withDropSite(fileDrop::on)
                    .withRepaintOn(fileDrop.destination())
                    .withTransitionalStyle(fileDrop.destination().viewAs(Boolean.class, it -> it != FileDrop.Destination.NONE), CATCHING, (status, it) -> it
                        .painter(UI.Layer.FOREGROUND, "catching",
                            catching(theme.get(), chatWords.get(), genie.get().name(), fileDrop.destination(), it.componentWidth(), it.componentHeight(), status.progress())
                        )
                    )
                    // Where height is short, the conversation, which scrolls, gives way first, so
                    // that nothing under it is cut off.
                    .add("grow, push, wmin 0, hmin 0", transcript())
                    .add("growx, wmin 0", underTheConversation())
                )
                .add(splitGrip(shown))
                .add(desktopPane(shown))
            );
    }

    /// What the chat shows while files are dragged over it, `progress` of the way in: the
    /// conversation steps back into the night, and a dashed frame in the flame's colour settles
    /// around it, with where the files go in the middle.
    private static Painter catching(Theme theme, Lang.Chat words, String name, Val<FileDrop.Destination> destination, int width, int height, double progress) {
        return g -> {
            if (progress <= 0) return;
            // Eased at both ends, so the frame neither jumps in nor stops short.
            double shown = progress * progress * (3 - 2 * progress);
            Palette p = theme.palette();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(ViewPartsUtil.withAlpha(p.NIGHT(), (int) Math.round(180 * shown)));
            g.fillRect(0, 0, width, height);
            // The frame draws in from a little further inside, onto the edge it rests on.
            double inset = 10 + 10 * (1 - shown);
            var frame = new RoundRectangle2D.Double(inset, inset, width - 2 * inset, height - 2 * inset, 24, 24);
            g.setColor(ViewPartsUtil.withAlpha(p.FLAME(), (int) Math.round(28 * shown)));
            g.fill(frame);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[] { 9f, 8f }, 0f));
            g.setColor(ViewPartsUtil.withAlpha(p.FLAME(), (int) Math.round(230 * shown)));
            g.draw(frame);
            // The words rise a little into place as they appear.
            int middle = height / 2 + (int) Math.round(8 * (1 - shown));
            centred(g, "⤓", new Font(theme.fonts().FONT(), Font.PLAIN, 44), ViewPartsUtil.withAlpha(p.FLAME(), (int) Math.round(255 * shown)), width, middle - 30);
            boolean draft = destination.get() == FileDrop.Destination.DRAFT;
            String title = draft ? words.DROP_TO_ATTACH_TO_YOUR_MESSAGE() : words.DROP_HERE_FOR(name);
            String detail = draft ? words.FILES_STAY_IN_YOUR_DRAFT_UNTIL_YOU_SEND() : words.EACH_FILE_LANDS_IN_INBOX();
            centred(g, title, new Font(theme.fonts().FONT(), Font.BOLD, 20), ViewPartsUtil.withAlpha(p.TEXT(), (int) Math.round(255 * shown)), width, middle + 14);
            centred(g, detail, new Font(theme.fonts().FONT(), Font.PLAIN, 14), ViewPartsUtil.withAlpha(p.SUBTEXT(), (int) Math.round(255 * shown)), width, middle + 40);
        };
    }

    /// Draws `text` across the middle of `width`, its baseline at `baseline`.
    private static void centred(Graphics2D g, String text, Font font, Color colour, int width, int baseline) {
        g.setFont(font);
        g.setColor(colour);
        g.drawString(text, (width - g.getFontMetrics().stringWidth(text)) / 2f, baseline);
    }

    /// The grip between the chat and the desktop: the sea between them, with a handle in it. The user drags it to give one more room and the other less, and all the way toward
    /// the desktop to close it. A double click lets Genies pick the share again.
    private UIForAnySwing<?, ?> splitGrip(Val<Boolean> shown) {
        Val<Boolean> beside = state.viewAs(Boolean.class, GeniesState::sideBySide);
        // Where a drag began: the pointer's place along the split on the screen, and the chat's part.
        int[] dragFrom = new int[2];
        Split[] before = { Split.PICKED };
        return
            panel()
            .isVisibleIf(shown)
            .withCursor(beside.viewAs(UI.Cursor.class, it -> it ? UI.Cursor.RESIZE_RIGHT : UI.Cursor.RESIZE_BOTTOM))
            .withTooltip(desktopWords.viewAsString(Lang.Desktop::DRAG_TO_SHARE_THE_ROOM_BETWEEN_THE_CHAT_AND_THE_DESKTOP))
            .withStyle(palette, (p, it) -> {
                int width = it.componentWidth(), height = it.componentHeight();
                // The chat's sea, then the end of the desktop's island, which reaches into the grip.
                return it.backgroundColor(p.TRANSPARENT()).painter(UI.Layer.CONTENT, g -> {
                    int sea = Look.CANAL;
                    if (width < height) {
                        shore(g, p.NIGHT(), sea, Look.SEA_ABOVE, width + Look.ARC, height - Look.SEA_ABOVE - Look.SEA_BELOW);
                        handle(p, g, sea, height);
                    } else {
                        shore(g, p.NIGHT(), 0, sea, width - Look.CANAL, height + Look.ARC);
                        handle(p, g, width, sea);
                    }
                });
            })
            .onMousePress(it -> {
                dragFrom[0] = UI.unscale(beside.get() ? it.mouseXOnScreen() : it.mouseYOnScreen());
                dragFrom[1] = state.get().chatPart();
                before[0] = state.get().split();
            })
            .onMouseDrag(it -> {
                int along = UI.unscale(beside.get() ? it.mouseXOnScreen() : it.mouseYOnScreen());
                state.update(From.VIEW, s -> s.withChatPart(dragFrom[1] + along - dragFrom[0]));
            })
            .onMouseRelease(_ -> state.update(From.VIEW, s -> s.splitReleased(before[0])))
            .onMouseClick(it -> { if (it.clickCount() == 2) state.update(From.VIEW, s -> s.withSplit(Split.PICKED)); });
    }

    /// The genie's desktop, in a scroll pane so a large desktop never blocks the layout, with
    /// how it is shown above it: at the size of this panel, which the desktop then takes; fitted
    /// into the panel at its own size; or at a scale at which small text is readable. Above that,
    /// what the genie said it shows there.
    private UIForAnySwing<?, ?> desktopPane(Val<Boolean> shown) {
        Val<Boolean> showing = genie.viewAs(Boolean.class, it -> !it.showing().isEmpty());
        Var<Boolean> keysOpen = Var.of(false);
        // A recorded desktop keeps its size; at the panel's size, that needs saying, and it is
        // drawn fitted, as with Fit.
        Val<Boolean> keeps = Viewable.of(Boolean.class, zoom, desktop.keepsItsSize(), (it, kept) -> it.isFit() && kept);
        Val<Boolean> zooms = Viewable.of(Boolean.class, zoom, keeps, (it, kept) -> !it.isFit() || kept);
        // Between the zoom buttons: "fitted" while the desktop is drawn fitted into the panel; its
        // size while it has the panel's; its scale otherwise.
        Val<Boolean> fitted = Viewable.of(Boolean.class, zoom, keeps, (it, kept) -> it.isFixed() || (it.isFit() && kept));
        Val<String> fittedWords = Viewable.of(String.class, fitted, desktopWords, (it, words) -> it ? words.FITTED() : "");
        Val<String> sizeOrScale = Viewable.of(String.class, zoom, desktop.desktopSize(), (it, size) -> it.isFit() ? size : it.label());
        Val<String> scale = Viewable.of(String.class, fittedWords, sizeOrScale, (words, size) -> words.isEmpty() ? size : words);
        Val<String> hint = Viewable.of(String.class, keeps, state, (kept, s) ->
            kept ? s.lang().DESKTOP().RECORDED_SO_IT_KEEPS_ITS_OWN_SIZE() : s.narrow() ? "" : s.lang().DESKTOP().CLICK_THE_DESKTOP_TO_USE_IT()
        );
        return
            // No row constraints: the line on what the genie shows is hidden at times, which moves
            // the rows under it up. Only the desktop's own "push" makes its row grow.
            panel("fill, wrap 1, ins 0, gap 6, hidemode 3", "[grow]").group(Skin.DESKTOP)
            .isVisibleIf(shown)
            .withMinSize(0, 0)
            // Its sea is taken from its padding; toward the chat, the grip between them paints
            // the end of the desktop's island, so its corners are square there.
            .withStyle(state.viewAs(Boolean.class, GeniesState::sideBySide), (beside, it) -> beside
                ? it.margin(Look.SEA_ABOVE, Look.CANAL, Look.SEA_BELOW, 0).padding(8 - Look.SEA_ABOVE, 12 - Look.CANAL, 12 - Look.SEA_BELOW, 12)
                    .borderRadiusAt(UI.Corner.TOP_LEFT, 0).borderRadiusAt(UI.Corner.BOTTOM_LEFT, 0)
                : it.margin(0, Look.CANAL, Look.SEA_BELOW, 0).padding(8, 12 - Look.CANAL, 12 - Look.SEA_BELOW, 12)
                    .borderRadiusAt(UI.Corner.TOP_LEFT, 0).borderRadiusAt(UI.Corner.TOP_RIGHT, 0)
            )
            .add("growx, wmin 0",
                label(Viewable.of(String.class, genie, desktopWords, (it, words) -> "✦  " + words.SHOWS_YOU(it.name(), it.showing())))
                .isVisibleIf(showing)
                .withTooltip(genie.viewAsString(Genie::showing))
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(13).weight(2f).color(now.palette().FLAME())))
            )
            .add("growx, wmin 0",
                box("fill, ins 0, gap 2, hidemode 3")
                .add(
                    modeButton(
                        desktopWords.viewAsString(it -> "⤢  " + it.FIT()),
                        desktopWords.viewAsString(Lang.Desktop::GIVE_THE_DESKTOP_THE_SIZE_OF_THIS_PANEL),
                        zoom.viewAs(Boolean.class, DesktopZoom::isFit)
                    )
                    .onClick(_ -> zoom.set(From.VIEW, DesktopZoom.FIT))
                )
                .add(
                    modeButton(
                        desktopWords.viewAsString(it -> "⊡  " + it.FIXED()),
                        desktopWords.viewAsString(Lang.Desktop::SHOW_THE_WHOLE_DESKTOP_AT_ITS_OWN_SIZE),
                        zoom.viewAs(Boolean.class, DesktopZoom::isFixed)
                    )
                    .onClick(_ -> zoom.set(From.VIEW, DesktopZoom.FIXED))
                )
                // At the panel's size, the desktop is drawn pixel for pixel: there is nothing to
                // zoom, and between these the desktop's size could pass for something they change.
                // A desktop that keeps its own size is drawn fitted, and zooms as from Fit.
                .add(
                    zoomButton("−", desktopWords.viewAsString(Lang.Desktop::SMALLER_OR_CTRL_AND_THE_MOUSE_WHEEL)).isVisibleIf(zooms)
                    .onClick(_ -> zoom.update(From.VIEW, z -> z.out(desktop.fitScale())))
                )
                .add(
                    label(scale).group(Skin.META)
                    .withMinSize(70, 0).withHorizontalAlignment(UI.HorizontalAlignment.CENTER)
                )
                .add(
                    zoomButton("+", desktopWords.viewAsString(Lang.Desktop::LARGER_OR_CTRL_AND_THE_MOUSE_WHEEL)).isVisibleIf(zooms)
                    .onClick(_ -> zoom.update(From.VIEW, z -> z.in(desktop.fitScale())))
                )
                .add("wmin 0, pushx, alignx right", label(hint).group(Skin.META))
                .add(
                    button(state.viewAsString(it -> it.narrow() ? "" : it.lang().DESKTOP().KEYS())).group(Skin.ICON_BUTTON).withIconTextGap(6)
                    .withStyle(Themed.of(keysOpen, theme), (now, it) -> keptPressed(now, SignSvgUtil.KEYS, now.palette().SUBTEXT(), it)
                        .componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().SUBTEXT()))
                    )
                    .withTooltip(desktopWords.viewAsString(Lang.Desktop::THE_KEYS_THAT_MAKE_A_WINDOW_ON_THE_DESKTOP_FULLSCREEN))
                    .onMousePress(it -> ViewPartsUtil.toggleBelow(it.getEvent(), keysOpen, this::desktopKeys))
                    .onPressed(Keyboard.Key.SPACE, it -> ViewPartsUtil.toggleBelow(it.getEvent(), keysOpen, this::desktopKeys))
                )
            )
            .add("grow, push, wmin 0, hmin 0",
                scrollPane()
                .withEmptyBorder(0).withMinSize(0, 0)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.SMOKE()).border(1, p.BORDER()).borderRadius(10))
                .add(UI.of(desktop))
            );
    }

    /// The keys sway answers on the desktop, behind "Keys" above it. sway draws no buttons on a
    /// window's title bar, so these are the only way to close, minimize or fullscreen a window
    /// whose program offers none.
    private JPopupMenu desktopKeys() {
        return UI.use(look, () ->
            UI.popupMenu()
            .add(
                panel("wrap 2, ins 12 14 12 14, gap 14 7", "[][]")
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add("span 2",
                    label(desktopWords.viewAsString(Lang.Desktop::KEYS_FOR_THE_DESKTOP))
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(13).weight(2f).color(now.palette().TEXT())))
                )
                .add("span 2, gapbottom 4", label(desktopWords.viewAsString(Lang.Desktop::CLICK_A_WINDOW_FIRST_SO_THAT_IT_HAS_THE_KEYBOARD)).group(Skin.META))
                .add(keyCaps("F"))
                .add(keyLabel(Lang.Desktop::FULLSCREEN_AND_BACK))
                .add(keyCaps("Q"))
                .add(keyLabel(Lang.Desktop::CLOSE_THE_WINDOW))
                .add(keyCaps("M"))
                .add(keyLabel(Lang.Desktop::MINIMIZE_THE_WINDOW))
                .add(keyCaps("N"))
                .add(keyLabel(Lang.Desktop::BRING_EVERY_MINIMIZED_WINDOW_BACK))
                .add("span 2, gaptop 4", label(desktopWords.viewAsString(Lang.Desktop::SUPER_IS_THE_KEY_WITH_THE_WINDOWS_LOGO)).group(Skin.META))
            )
            .get(JPopupMenu.class)
        );
    }

    /// What a key of the desktop does, beside its [#keyCaps].
    private UIForLabel<JLabel> keyLabel(Function<Lang.Desktop, String> text) {
        return label(desktopWords.viewAsString(text)).withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().TEXT())));
    }

    /// Ctrl + Super + `letter`, each drawn as a key on a keyboard.
    private UIForBox<JBox> keyCaps(String letter) {
        UIForBox<JBox> caps = box("ins 0, gap 4, aligny center");
        List<Val<String>> keys = List.of(
            desktopWords.viewAsString(Lang.Desktop::CTRL),
            desktopWords.viewAsString(Lang.Desktop::SUPER),
            Val.of(letter)
        );
        for (Val<String> key : keys) {
            if (key != keys.getFirst())
                caps = caps.add(label("+").withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(11).color(now.palette().SUBTEXT()))));
            caps = caps.add(
                label(key).withHorizontalAlignment(UI.HorizontalAlignment.CENTER)
                .withStyle(theme, (now, it) -> it
                    .backgroundColor(now.palette().RAISED())
                    .border(1, now.palette().BORDER())
                    .borderRadius(5)
                    .padding(1, 7, 2, 7)
                    .componentFont(f -> f.family(now.fonts().FONT()).size(11).weight(2f).color(now.palette().TEXT()))
                )
            );
        }
        return caps;
    }

    private UIForAnySwing<?, ?> transcript() {
        Val<Boolean> empty = entries.viewAs(Boolean.class, Tuple::isEmpty);
        // The lamp is shown instead of the chat while it is lit or put out, and for as long as
        // the picture still plays how that ended: the genie greeting, or the flame going out.
        Val<Boolean> wakingPicture = Viewable.of(Boolean.class, phase, wakePicture.playing(), (it, playing) ->
            it.isBetween() || playing
        );
        Val<Boolean> wakingAnimation = Viewable.of(Boolean.class, wakingPicture, technical, (waking, tech) -> !tech && waking);
        Val<Boolean> overview = genie.viewAs(Boolean.class, it -> it.conversations().overview());
        Val<Boolean> emptyOrOverview = Viewable.of(Boolean.class, empty, overview, (it, home) -> it || home);
        Val<Boolean> pictureShown = Viewable.of(Boolean.class, emptyOrOverview, wakingAnimation, (it, waking) -> it || waking);
        Val<Boolean> livePicture = Viewable.of(Boolean.class, pictureShown, page, (shown, where) -> shown && where == GeniesState.Page.CHAT);
        // Working, with nothing streaming in: a bar says what the user waits for. The pulse, which
        // moves while the genie works, also moves on the time a job has run.
        Val<Boolean> waiting = genie.viewAs(Boolean.class, it ->
            it.phase() == Genie.Phase.WORKING &&
            it.conversations().aside().isEmpty() &&
            (it.transcript().isEmpty() || !it.transcript().entries().last().isWriting())
        );
        // Read anew with each beat of the pulse, which moves while the bar is shown.
        Val<Genie.Waiting> waitingOn = Viewable.of(Genie.Waiting.class, genie, pulse, (it, _) -> it.waitingOn(Instant.now(), workingOnThisComputerSince(it), lang.get()));
        JScrollPanels chat =
            scrollPanels().group(Skin.PAGE_SCROLL).withMinSize(0, 0).withPrefSize(560, 500).withEmptyBorder(0)
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).padding(12, 18, 12, 18))
            .addAll(stepGroups.blocks(), (Var<GenieStepGroups.Block> block) -> rows.block(block, stepGroups, entries))
            .onView(Viewable.cast(selected), _ -> follow.ifPresent(FollowTheEnd::toEnd))
            // Branches can share the same rows, so removing rows alone does not close an editor.
            .onView(Viewable.cast(genie.viewAs(Conversations.Here.class, it -> it.conversations().here())), _ -> rows.cancelEdit())
            .onView(Viewable.cast(overview), _ -> rows.cancelEdit())
            .onView(Viewable.cast(phase), _ -> rows.cancelEdit())
            .get(JScrollPanels.class);
        // Follows the conversation while the user is at its end, and leaves them be while they
        // scroll back to read. Another genie's conversation starts at its end.
        FollowTheEnd following = FollowTheEnd.on(chat);
        follow = Optional.of(following);
        return
            box("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]", "[grow][]")
            .add("grow, push, wmin 0",
                search.around(chat, following, chatSea()).withMinSize(0, 0)
                .isVisibleIf(pictureShown.viewAs(Boolean.class, it -> !it))
            )
            .add("growx, wmin 0", rows.waiting(waitingOn, waiting))
            .add("grow, push, wmin 0, align center",
                box("wrap 1, ins 30, gap 8, hidemode 3, align center center", "[center, grow, fill]")
                .isVisibleIf(pictureShown)
                .add("growx, wmin 0", wakePicture.view(livePicture).isVisibleIfNot(technical))
                .add("growx, wmin 0",
                    label(Viewable.of(String.class, genie, chatWords, (it, words) -> switch (it.phase()) {
                        case READY, WORKING -> words.IS_LISTENING(it.name());
                        case WAKING -> words.IS_WAKING(it.name());
                        case FALLING_ASLEEP -> words.IS_GOING_BACK_INTO_THE_LAMP(it.name());
                        case ASLEEP -> words.IS_IN_THE_LAMP(it.name());
                        case BROKEN -> words.COULD_NOT_WAKE(it.name());
                    }))
                    .group(Skin.EMPTY_TITLE)
                    .withHorizontalAlignment(UI.HorizontalAlignment.CENTER)
                )
                .add("growx, wmin 0",
                    html(Viewable.of(String.class, phase, chatWords, (it, words) -> switch (it) {
                        case READY, WORKING -> words.ASK_FOR_ANYTHING_IT_HAS_A_DESKTOP_AND_A_SHELL_OF_ITS_OWN();
                        case WAKING -> words.ITS_SANDBOX_IS_STARTING_THE_VERY_FIRST_TIME_IT_IS_MADE();
                        case FALLING_ASLEEP -> words.ITS_SANDBOX_IS_STOPPING_ITS_HOME_AND_CONVERSATIONS_ARE_KEPT();
                        case ASLEEP -> words.WAKE_IT_TO_TALK_IT_KEEPS_ITS_OWN_DESKTOP();
                        case BROKEN -> words.WHAT_WENT_WRONG_IS_SAID_BELOW_TRY_AGAIN_ONCE_THAT_IS_SORTED_OUT();
                    }))
                    .group(Skin.EMPTY_TEXT)
                    .withHorizontalAlignment(UI.HorizontalAlignment.CENTER)
                )
            );
    }

    /*
     *  Under the conversation, in a column as wide as it is, centered as it is:
     *
     *      OUTBOX [file ✕] [file ✕]              the genie's outbox, if anything is in it
     *      Juniper is answering in another…      why nothing can be sent, if so
     *      ┌──────────────────────────────┐
     *      │ the card                     │      the composer; or a sleeping genie's status, with
     *      └──────────────────────────────┘      Wake; or New conversation, in the overview
     *
     *  There is one card, and what is in it follows the genie, so it stays where it is while the
     *  genie wakes and the composer takes the place of its progress.
     */
    private UIForAnySwing<?, ?> underTheConversation() {
        Val<Boolean> answeringElsewhere = genie.viewAs(Boolean.class, it -> it.conversations().aside().isPresent());
        return
            box("fill, ins 4 18 16 18", "[grow, center]")
            .add("growx, wmin 0, wmax " + ChatRows.COLUMN,
                box("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
                .add("growx, wmin 0, gapbottom 4", outbox())
                .add("growx, wmin 0, hmin pref, gapbottom 4",
                    ViewPartsUtil.wrapped(
                        theme,
                        Viewable.of(String.class, name, chatWords, (who, words) -> words.IS_ANSWERING_IN_ANOTHER_CONVERSATION(who)),
                        Palette::SUBTEXT,
                        answeringElsewhere
                    )
                )
                .add("growx, wmin 0, gaptop 6", card())
            );
    }

    /// The files in the genie's outbox, any of which the user can save.
    private UIForAnySwing<?, ?> outbox() {
        Val<Integer> rowsShown = state.viewAs(Integer.class, it -> it.chatHeight() < TWO_OUTBOX_ROWS_FROM ? 1 : 2);
        return
            box("fill, ins 0, gap 8, hidemode 3", "[][grow]")
            .isVisibleIf(handouts.viewAs(Boolean.class, it -> !it.isEmpty()))
            .add("top, gaptop 6", label(chatWords.viewAsString(Lang.Chat::OUTBOX)).group(Skin.SECTION))
            // Many files wrap into a row or two, and the rest is a scroll sideways away, so they
            // never push the composer off the page. The shelf takes the cell's width, however wide
            // its files are in one row, and always the height of its rows and scroll bar.
            .add("growx, w 0, wmin 0, hmin pref",
                scrollPane().withEmptyBorder(0)
                .withVerticalScrollBarPolicy(UI.Active.NEVER)
                .withHorizontalScrollBarPolicy(UI.Active.AS_NEEDED)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add(
                    UI.of(new Shelf(rowsShown.get(), 6))
                    .onView(Viewable.cast(rowsShown), it -> it.getComponent().wrapInto(rowsShown.get()))
                    .addAll(handouts, file -> UI.of(UI.use(look, () -> handout(file).get(JBox.class))))
                )
            );
    }

    /// A file in the outbox: a button that saves it, joined to one that deletes it.
    ///
    /// The user can also drag it away, onto their desktop or into a folder of their file
    /// manager, which copies it there. The chat then shows the file as a picture under the
    /// pointer, and its place on the shelf as a dashed outline, until the user lets go.
    private UIForBox<JBox> handout(Handout file) {
        Val<Boolean> away = departing.viewAs(Boolean.class, it -> it.equals(file.name()));
        return
            box("ins 0, gap 0")
            .withDragAway(conf -> conf
                .payload(new OutboxDrag(app.fetchOutboxFile(genie.get().id(), file.name())))
                .dragAction(UI.DragAction.COPY)
                .opacity(0.85)
                .onDragStart(_ -> departing.set(From.VIEW, file.name()))
                .onDragDropEnd(_ -> departing.set(From.VIEW, ""))
            )
            .withTransitionalStyle(away, DEPARTING, (status, it) -> it
                .painter(UI.Layer.FOREGROUND, "departing", departing(palette.get(), it.componentWidth(), it.componentHeight(), status.progress()))
            )
            .add(
                button(chatWords.viewAsString(it -> "⤓ " + file.name() + "  ·  " + file.readableSize(it.lang()))).group(Skin.QUIET_BUTTON)
                .withStyle(it -> it.borderRadiusAt(UI.Corner.TOP_RIGHT, 0).borderRadiusAt(UI.Corner.BOTTOM_RIGHT, 0))
                .withTooltip(chatWords.viewAsString(it -> it.SAVE_SOMEWHERE_ON_THIS_COMPUTER_OR_DRAG_IT_WHERE_YOU_WANT_IT(file.name())))
                .onClick(_ -> saveHandout(file.name()))
            )
            .add(
                button("✕").group(Skin.QUIET_BUTTON)
                .withStyle(palette, (p, it) -> it
                    .borderRadiusAt(UI.Corner.TOP_LEFT, 0).borderRadiusAt(UI.Corner.BOTTOM_LEFT, 0)
                    .borderWidthAt(UI.Edge.LEFT, 0)
                    .paddingLeft(9).paddingRight(9)
                    .foregroundColor(p.SUBTEXT())
                )
                .withTooltip(chatWords.viewAsString(it -> it.DELETE_FROM_THE_OUTBOX(file.name())))
                .onClick(_ -> confirmRemoveHandout(file.name()))
            );
    }

    /// What an outbox file's place on the shelf shows while it is dragged away, `progress` of
    /// the way: the file fades into the night, and a dashed outline in the flame's colour keeps
    /// its place.
    private static Painter departing(Palette p, int width, int height, double progress) {
        return g -> {
            if (progress <= 0) return;
            // Eased at both ends, as the chat's frame for files dragged onto it is.
            double shown = progress * progress * (3 - 2 * progress);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            var place = new RoundRectangle2D.Double(1, 1, width - 2, height - 2, 20, 20);
            g.setColor(ViewPartsUtil.withAlpha(p.NIGHT(), (int) Math.round(200 * shown)));
            g.fill(place);
            g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[] { 5f, 4f }, 0f));
            g.setColor(ViewPartsUtil.withAlpha(p.FLAME(), (int) Math.round(200 * shown)));
            g.draw(place);
        };
    }

    private void attachFile(java.nio.file.Path file) {
        app.attachFile(genie.get().id(), file);
    }

    private UIForAnySwing<?, ?> draftPreviews() {
        var images = genie.viewAs(Tuple.classTyped(dev.gui.model.ChatAttachment.Draft.class), it -> it.draftImages().items());
        var removable = genie.viewAs(Boolean.class, it -> !it.draftImages().sending());
        return ViewPartsUtil.attachmentStrip()
            .isVisibleIf(images.viewAs(Boolean.class, it -> !it.isEmpty()))
            .add(box("ins 4 8 0 8, gap 8")
                .addAll(images, image -> DraftAttachmentChip.view(
                    theme, image.attachment(), removable, chatWords.viewAsString(Lang.Chat::REMOVE_ATTACHMENT),
                    () -> app.removeAttachment(genie.get().id(), image.id())
                )));
    }

    /// Prefer local clipboard files, then a clipboard image. Swing still pastes ordinary text.
    private void installAttachmentPasteAction(javax.swing.JTextArea area) {
        String key = javax.swing.text.DefaultEditorKit.pasteAction;
        var original = area.getActionMap().get(key);
        area.getActionMap().put(key, new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                try {
                    var clipboard = area.getToolkit().getSystemClipboard();
                    var data = clipboard.getContents(area);
                    var files = data == null ? java.util.List.<java.nio.file.Path>of() : FileDrop.filesIn(data);
                    if (!files.isEmpty()) {
                        files.forEach(GeniesView.this::attachFile);
                        return;
                    }
                    var flavor = java.awt.datatransfer.DataFlavor.imageFlavor;
                    if (data != null && data.isDataFlavorSupported(flavor) && data.getTransferData(flavor) instanceof Image image) {
                        app.attachImage(genie.get().id(), image);
                        return;
                    }
                } catch (java.awt.datatransfer.UnsupportedFlavorException | java.io.IOException | IllegalStateException unavailable) {
                    LOG.debug("Could not read a chat attachment from the clipboard; trying regular paste", unavailable);
                }
                if (original != null) original.actionPerformed(event);
            }
        });
    }

    /// The card under the conversation: the composer while the user can write to the genie;
    /// otherwise what they can do instead, which takes the composer's place in it.
    private UIForAnySwing<?, ?> card() {
        Val<Boolean> awake = phase.viewAs(Boolean.class, Genie.Phase::isAwake);
        Val<Boolean> asleep = awake.viewAs(Boolean.class, it -> !it);
        Val<Boolean> inOverview = genie.viewAs(Boolean.class, it -> it.phase().isAwake() && it.conversations().overview());
        Val<Boolean> canAttach = genie.viewAs(Boolean.class, it -> it.phase().isAwake()
            && !it.conversations().overview() && !it.draftImages().sending());
        return
            // At least as tall as a composer of one line, so it does not jump between the three.
            panel("fill, ins 0, hidemode 3", "[grow]", "[" + LEAST_TEXT + "::, center]").group(Skin.COMPOSER)
            .withDropSite(site -> fileDrop.onDraft(site, canAttach, this::attachFile))
            .add("growx, wmin 0", composer(composing, canAttach))
            .add("growx, wmin 0", lampStatus(asleep))
            .add("alignx center",
                button(chatWords.viewAsString(Lang.Chat::NEW_CONVERSATION)).group(Skin.FLAME_BUTTON)
                .isVisibleIf(inOverview)
                .isEnabledIf(phase.viewAs(Boolean.class, it -> it == Genie.Phase.READY))
                .withTooltip(chatWords.viewAsString(Lang.Chat::START_A_NEW_CONVERSATION_OR_SELECT_ONE_IN_THE_TREE_TO_RETURN_TO_IT))
                .onClick(_ -> app.startAfresh(genie.get().id()))
            );
    }

    /// How the composer's parts stand in it, in the order it adds them: the files of the draft, the
    /// note on too many of them, the button that attaches, the text, and Send.
    ///
    ///     from BUTTONS_BESIDE_TEXT_FROM          narrower, as on a phone
    ///
    ///     [file] [file]                          [file] [file]
    ///     ＋  the text                 [Send]     ＋           [Send]
    ///                                            the text
    ///
    /// The files are never cut off. The text gets about a third of the chat's height at most, so
    /// that in a short window some of the conversation stays in sight.
    private static Layout composerLayout(GeniesState it) {
        String text = "growx, wmin 0, hmin " + LEAST_TEXT + ", hmax " + Math.clamp(it.chatHeight() * 3L / 10, LEAST_TEXT, MOST_TEXT);
        // No gap between the rows: a part has its own under it, which goes with it while it is hidden.
        LayoutConstraint fill = LayoutConstraint.of("fill, ins 0, gap 8 0, hidemode 3");
        LayoutConstraint columns = LayoutConstraint.of("[][grow][]");
        if (it.chatWidth() >= BUTTONS_BESIDE_TEXT_FROM)
            return
                Layout.mig(fill, columns, LayoutConstraint.of("[][bottom]"))
                .withChildConstraints(
                    MigAddConstraint.of("span 3, wrap, growx, wmin 0, hmin pref, gapbottom 8"),
                    MigAddConstraint.of("span 3, wrap, growx, wmin 0, hmin pref, gapbottom 8"),
                    MigAddConstraint.of(""),
                    MigAddConstraint.of(text),
                    MigAddConstraint.of("")
                );
        return
            Layout.mig(fill, columns, LayoutConstraint.of(""))
            .withChildConstraints(
                MigAddConstraint.of("cell 0 0 3 1, growx, wmin 0, hmin pref, gapbottom 8"),
                MigAddConstraint.of("cell 0 1 3 1, growx, wmin 0, hmin pref, gapbottom 8"),
                MigAddConstraint.of("cell 0 2, gapbottom 4"),
                MigAddConstraint.of("cell 0 3 3 1, " + text),
                MigAddConstraint.of("cell 2 2, gapbottom 4")
            );
    }

    /// What the user writes to the genie, with the files that go along.
    private UIForAnySwing<?, ?> composer(Val<Boolean> shown, Val<Boolean> canAttach) {
        Val<Boolean> canSend = genie.viewAs(Boolean.class, Genie::canSend);
        return
            box().withLayout(state.viewAs(Layout.class, GeniesView::composerLayout)).isVisibleIf(shown)
            .add(draftPreviews())
            .add(ViewPartsUtil.note(theme,
                chatWords.viewAsString(words -> words.ATTACHMENT_LIMIT_REACHED(dev.gui.genie.ChatAttachments.MAX_COUNT)),
                genie.viewAs(Boolean.class, it -> it.draftImages().limitReached())))
            .add(
                button("").group(Skin.ICON_BUTTON)
                .withStyle(palette, (p, it) -> it.icon(SignSvgUtil.sign(SignSvgUtil.NEW, p.SUBTEXT(), p)))
                .isEnabledIf(canAttach)
                .withTooltip(chatWords.viewAsString(Lang.Chat::ATTACH_FILES_TO_MESSAGE))
                .onClick(_ -> chooseAttachments())
            )
            .add(
                scrollPane().withEmptyBorder(0).withMinSize(0, LEAST_TEXT)
                .withHorizontalScrollBarPolicy(UI.Active.NEVER)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add(
                    // Bound here rather than with textArea(draft): when the draft changes,
                    // SwingTree 1.0.0 sets the text with Swing's own listeners taken off the
                    // text, so the caret and the drawn lines keep the old text, and letters typed
                    // after sending are not drawn. Here, Swing's listeners stay; only the
                    // writing back into the draft is held off while the draft sets the text.
                    textArea(draft.get()).group(Skin.INPUT).peek(ViewPartsUtil::softWrap)
                    .peek(this::installAttachmentPasteAction)
                    // The text area's own site takes text; this one also stages files.
                    .withDropSite(site -> fileDrop.onDraft(site, canAttach, this::attachFile))
                    .peek(area -> Viewable.cast(draft).onChange(From.ALL, it -> {
                        String text = it.currentValue().orElse("");
                        if (area.getText().equals(text)) return;
                        settingDraft = true;
                        area.setText(text);
                        settingDraft = false;
                    }))
                    .onTextChange(it -> {
                        if (!settingDraft) draft.set(From.VIEW, it.getComponent().getText());
                    })
                    // The composer is the box; the text in it needs no second one.
                    .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).border(0, p.TRANSPARENT()))
                    .withTooltip(chatWords.viewAsString(Lang.Chat::RETURN_SENDS_SHIFT_AND_RETURN_STARTS_A_NEW_LINE))
                    // Swing stops laying out at the scroll pane, so the composer never learns
                    // that the text grew or shrank; told here, it grows up to the most the
                    // composer gives it, then scrolls.
                    .onTextChange(it ->
                        SwingUtilities.getAncestorOfClass(JScrollPane.class, it.getComponent()).getParent().revalidate()
                    )
                    .onKeyPress(it -> {
                        KeyEvent key = it.getEvent();
                        if (key.getKeyCode() != KeyEvent.VK_ENTER) return;
                        key.consume();
                        // Swing makes a new line only of a plain Return, so Shift and Return
                        // would do nothing at all; the line is put in here.
                        if (key.isShiftDown()) it.getComponent().replaceSelection("\n");
                        else send();
                    })
                )
            )
            .add(
                button(chatWords.viewAsString(it -> it.SEND() + "  ➤")).group(Skin.FLAME_BUTTON).isEnabledIf(canSend)
                // With nothing to send, it steps back rather than glowing half-lit.
                .withStyle(Themed.of(canSend, theme), (themed, it) -> {
                    var on = themed.item();
                    Palette p = themed.palette();
                    return on
                        ? it
                        : Look.raised(p, p.RAISED(), it)
                          .foregroundColor(p.SUBTEXT())
                          .componentFont(f -> f.color(p.SUBTEXT()))
                          .cursor(UI.Cursor.DEFAULT);
                })
                .onClick(_ -> send())
            );
    }

    /// How a genie that is not awake is, such as how waking it goes, with the button that wakes it.
    private UIForAnySwing<?, ?> lampStatus(Val<Boolean> shown) {
        // A lamp from elsewhere whose folder is gone has nothing to wake.
        Val<Boolean> canWake = genie.viewAs(Boolean.class, it -> (it.phase() == Genie.Phase.ASLEEP || it.phase() == Genie.Phase.BROKEN) && !it.lampGone());
        return
            box("fill, ins 0 8 0 0, gap 12, hidemode 3", "[grow][]").isVisibleIf(shown)
            .add("growx, wmin 0",
                waving(
                    label(Viewable.of(String.class, genie, chatWords, (it, words) -> it.phase() == Genie.Phase.FALLING_ASLEEP
                        ? words.FALLING_ASLEEP(it.name(), it.activity().words(words.lang()))
                        : words.WAKING(it.name(), it.activity().words(words.lang()))
                    ))
                    .group(Skin.SUBTITLE),
                    genie
                )
                .isVisibleIf(phase.viewAs(Boolean.class, Genie.Phase::isBetween))
            )
            .add("growx, wmin 0",
                ViewPartsUtil.wrapped(
                    theme,
                    Viewable.of(String.class, genie, chatWords, (it, words) -> it.lampGone()
                        ? words.THE_FOLDER_OF_ITS_LAMP_IS_GONE(it.name(), it.elsewhere().map(String::valueOf).orElse(""))
                        : words.IS_ASLEEP_ITS_SANDBOX_IS_OFF(it.name())
                    ),
                    Palette::SUBTEXT,
                    phase.viewAs(Boolean.class, it -> it == Genie.Phase.ASLEEP)
                )
            )
            .add("growx, wmin 0",
                ViewPartsUtil.wrapped(
                    theme,
                    Viewable.of(String.class, genie, chatWords, (it, words) -> words.COULD_NOT_WAKE_BECAUSE(it.name(), it.activity().words(words.lang()))),
                    Palette::TROUBLE,
                    phase.viewAs(Boolean.class, it -> it == Genie.Phase.BROKEN)
                )
            )
            .add(
                button(Viewable.of(String.class, phase, chatWords, (it, words) -> it == Genie.Phase.BROKEN ? words.TRY_AGAIN() : "✦  " + words.WAKE()))
                .group(Skin.FLAME_BUTTON).isVisibleIf(canWake)
                .onClick(_ -> app.wake(genie.get().id()))
            );
    }

    // ─── small parts ───────────────────────────────────────────────────────────────────────

    /// Sets up the look before any window opens: the fonts of `state`, Genies' own unless the
    /// desktop has them, then the look-and-feel in its colours, dark or light as they are. Those also reach what the
    /// style sheet does not paint: dialogs, the tree of conversations, lists of choices, scroll
    /// bars.
    public static void setUpLook(GeniesState state) {
        lookAndFeelIn(state.palette(), state.fonts());
        // On Linux the desktop draws title bars, unless asked not to; FlatLaf then draws them, and
        // the desktop still moves and resizes the window.
        JFrame.setDefaultLookAndFeelDecorated(true);
        JDialog.setDefaultLookAndFeelDecorated(true);
    }

    /// The look-and-feel in the colours `p` and the `fonts`, set up anew.
    private static void lookAndFeelIn(Palette p, Fonts fonts) {
        com.formdev.flatlaf.FlatLaf.setPreferredFontFamily(fonts.FONT());
        com.formdev.flatlaf.FlatLaf.setPreferredMonospacedFontFamily(fonts.MONO());
        com.formdev.flatlaf.FlatLaf.setGlobalExtraDefaults(Map.ofEntries(
            Map.entry("@background", hex(p.CARD())),
            Map.entry("@foreground", hex(p.TEXT())),
            // Halfway between the subtext and the borders, so what cannot be used now steps back.
            Map.entry("@disabledForeground", hex(halfway(p.SUBTEXT(), p.BORDER()))),
            Map.entry("@accentColor", hex(p.FLAME())),
            Map.entry("@selectionBackground", hex(p.YOURS())),
            Map.entry("@selectionForeground", hex(p.TEXT())),
            Map.entry("@selectionInactiveBackground", hex(p.YOURS())),
            Map.entry("@selectionInactiveForeground", hex(p.TEXT())),
            Map.entry("Component.borderColor", hex(p.BORDER())),
            Map.entry("Component.focusColor", hex(p.FLAME())),
            Map.entry("Component.focusedBorderColor", hex(p.BRASS())),
            Map.entry("Component.arc", "10"),
            Map.entry("Button.arc", "10"),
            Map.entry("TextComponent.arc", "10"),
            Map.entry("ComboBox.background", hex(p.RAISED())),
            Map.entry("ComboBox.editableBackground", hex(p.RAISED())),
            Map.entry("ComboBox.buttonBackground", hex(p.RAISED())),
            Map.entry("ComboBox.buttonEditableBackground", hex(p.RAISED())),
            Map.entry("ComboBox.popupBackground", hex(p.CARD())),
            Map.entry("TextField.background", hex(p.RAISED())),
            Map.entry("PasswordField.background", hex(p.RAISED())),
            Map.entry("TextArea.background", hex(p.RAISED())),
            Map.entry("Tree.selectionArc", "6"),
            Map.entry("CheckBox.icon.selectedBackground", hex(p.FLAME())),
            Map.entry("CheckBox.icon.selectedBorderColor", hex(p.FLAME())),
            Map.entry("CheckBox.icon.checkmarkColor", hex(p.ON_FLAME())),
            Map.entry("CheckBox.icon.focusedSelectedBackground", hex(p.FLAME())),
            Map.entry("CheckBox.icon.hoverSelectedBackground", hex(p.FLAME())),
            Map.entry("ScrollBar.width", "10"),
            Map.entry("ScrollBar.showButtons", "false"),
            Map.entry("ScrollBar.track", hex(p.NIGHT())),
            Map.entry("ScrollBar.thumb", hex(p.BORDER())),
            Map.entry("ScrollBar.hoverThumbColor", hex(p.SUBTEXT())),
            Map.entry("ScrollBar.pressedThumbColor", hex(p.BRASS())),
            Map.entry("ScrollBar.thumbArc", "999"),
            Map.entry("ScrollBar.thumbInsets", "2,2,2,2"),
            Map.entry("ToolTip.background", hex(p.RAISED())),
            Map.entry("ToolTip.foreground", hex(p.TEXT())),
            // The title bars Genies draws itself, of its window and its dialogs: the sea the
            // window's islands float in, with no line under them, so the sea goes on below.
            Map.entry("TitlePane.background", hex(p.SEA())),
            Map.entry("TitlePane.inactiveBackground", hex(p.SEA())),
            Map.entry("TitlePane.foreground", hex(p.TEXT())),
            Map.entry("TitlePane.inactiveForeground", hex(p.SUBTEXT())),
            Map.entry("TitlePane.embeddedForeground", hex(p.TEXT())),
            Map.entry("TitlePane.borderColor", hex(p.SEA())),
            Map.entry("TitlePane.buttonHoverBackground", hex(p.RAISED())),
            Map.entry("TitlePane.buttonPressedBackground", hex(p.BORDER())),
            Map.entry("TitlePane.closeHoverBackground", hex(p.TROUBLE())),
            Map.entry("TitlePane.closePressedBackground", hex(p.TROUBLE_WASH())),
            Map.entry("MenuBar.background", hex(p.SEA())),
            Map.entry("MenuBar.borderColor", hex(p.SEA())),
            Map.entry("RootPane.activeBorderColor", hex(p.BORDER())),
            Map.entry("RootPane.inactiveBorderColor", hex(p.BORDER()))
        ));
        if (p.isDark()) com.formdev.flatlaf.FlatDarkLaf.setup();
        else com.formdev.flatlaf.FlatLightLaf.setup();
    }

    private static Color halfway(Color one, Color other) {
        return new Color(
            (one.getRed() + other.getRed()) / 2,
            (one.getGreen() + other.getGreen()) / 2,
            (one.getBlue() + other.getBlue()) / 2
        );
    }

    private static String hex(Color colour) {
        return String.format("#%02x%02x%02x", colour.getRed(), colour.getGreen(), colour.getBlue());
    }

    /// The window's title bar, drawn by Genies rather than the desktop, in its colours: ☰, the
    /// lamp and "Genies" on the left, and the window's own buttons, which FlatLaf draws, on the
    /// right. FlatLaf embeds it as the window's menu bar; where it shows nothing, dragging moves
    /// the window, and a double-click maximizes it.
    ///
    /// ☰ is here so that it stays in the same corner whether the list of genies is shown or not,
    /// and above it in a narrow window. Without genies there is no list, and no ☰.
    ///
    /// @param title the window's title, such as "Genies", which the bar says beside the lamp
    public JMenuBar titleBar(Val<String> title) {
        JMenuBar bar = new JMenuBar();
        UI.use(look, () ->
            UI.of(bar).withLayout("ins 0, gap 8, aligny center")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).border(0, p.TRANSPARENT()))
            .add(
                button("").group(Skin.ICON_BUTTON)
                .isVisibleIf(state.viewAs(Boolean.class, GeniesState::hasGenies))
                .withStyle(Themed.of(genieList.viewAs(Boolean.class, Fold::shown), theme), (themed, it) -> keptPressed(themed, SignSvgUtil.GENIES, themed.palette().SUBTEXT(), it))
                .withTooltip(Viewable.of(String.class, genieList, windowWords, (it, words) -> it.shown() ? words.HIDE_YOUR_GENIES() : words.SHOW_YOUR_GENIES()))
                .onClick(_ -> genieList.update(From.VIEW, Fold::toggled))
            )
            .add(ViewPartsUtil.lamp(Val.of(Genie.Phase.READY), palette, 26))
            .add(label(title).group(Skin.BRAND).withStyle(it -> it.componentFont(f -> f.size(15))))
        );
        return bar;
    }

    /// The window's icon in `tone`: Genies' icon, which the packages also install for the desktop's
    /// menus, or, in the technical tone, Oillamp's, a lamp stamped into a plate of steel.
    public static Image windowIcon(Lang.Tone tone) {
        String icon = switch (tone) {
            case PLAYFUL -> "/dev/gui/genies.svg";
            case TECHNICAL -> "/dev/gui/oillamp.svg";
        };
        return SvgIcon.at(icon).withIconSize(128, 128).getImage();
    }

    /// `it`, a button with `sign` that shows something and hides it again, pressed in while the
    /// item of `themed` holds, which is whether that something is shown. Otherwise its sign is
    /// drawn in `ink`.
    private static <B extends AbstractButton> ComponentStyleDelegate<B> keptPressed(Themed<Boolean> themed, String sign, Color ink, ComponentStyleDelegate<B> it) {
        boolean on = themed.item();
        Palette p = themed.palette();
        return Look.pressedIn(on, p, it).icon(SignSvgUtil.sign(sign, Look.ink(on, p, ink), p));
    }

    /// One of the ways to show the desktop, lit while it is the one in use.
    private UIForButton<JButton> modeButton(Val<String> text, Val<String> tip, Val<Boolean> on) {
        return
            button(text).group(Skin.ICON_BUTTON).withTooltip(tip)
            .withStyle(Themed.of(on, theme), (themed, it) -> {
                var lit = themed.item();
                Palette p = themed.palette();
                return Look.part(lit, p, it)
                    .borderRadius(9)
                    .padding(3, 10, 3, 10)
                    .componentFont(f -> f.family(themed.fonts().FONT()).size(12).weight(lit ? 2f : 1f).color(lit ? p.TEXT() : p.SUBTEXT()));
            });
    }

    private UIForButton<JButton> zoomButton(String text, Val<String> tip) {
        return
            button(text).group(Skin.ICON_BUTTON).withTooltip(tip)
            .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().TEXT())));
    }

    /// A button's words while the header has room for them; its sign alone says it otherwise.
    private Val<String> worded(Function<Lang.Header, String> words) {
        return state.viewAsString(it -> it.roomForWords() ? words.apply(it.lang().HEADER()) : "");
    }

    /// What can be done with a genie beyond its everyday buttons, as on its Actions page: a
    /// right-click on its card, which selects the genie first. Deleting it is last, away from the
    /// rest.
    private JPopupMenu genieMenu(UUID id) {
        return
            UI.popupMenu()
            .applyIfPresent(state.get().find(id).map(shown -> ui -> {
                Genie.Phase now = shown.phase();
                boolean idle = now != Genie.Phase.WORKING && !now.isBetween();
                // The menu is built as it opens, in the words of that moment.
                Lang.Window words = windowWords.get();
                String wake = now == Genie.Phase.BROKEN ? words.TRY_WAKING_AGAIN() : words.WAKE();
                String delete = shown.fromElsewhere() ? words.REMOVE_FROM_GENIES_ELLIPSIS() : words.DELETE_GENIE_ELLIPSIS(shown.name());
                ui
                .add(ViewPartsUtil.item(words.RENAME_ELLIPSIS(), true, () -> rename(id)))
                .add(ViewPartsUtil.item(words.NEW_CONVERSATION(), idle, () -> app.startAfresh(id)))
                .add(ViewPartsUtil.item(chatWords.get().GIVE_FILE_DIRECTLY_TO_INBOX(), now.isAwake(), () -> giveFile(id, shown.name())))
                .add(ViewPartsUtil.item(words.SAVE_NOW_ELLIPSIS(), shown.history().busy().isEmpty(), () -> historyPage.save(this)))
                .add(ViewPartsUtil.item(words.LINK_ITS_WORKSPACE_INTO(String.valueOf(app.documents().getFileName())), true, () -> linkWorkspace(id)))
                .peek(JPopupMenu::addSeparator)
                // A genie whose lamp is still being lit can be put to sleep too: its lamp stops starting.
                .applyIf(shown.canSleep(), ui1 -> ui1
                    .add(ViewPartsUtil.item(words.SLEEP(), true, () -> app.sleep(id)))
                )
                .applyIf(!shown.canSleep(), ui1 -> ui1
                    .add(ViewPartsUtil.item(wake, !now.isBetween() && !shown.lampGone(), () -> app.wake(id)))
                )
                .peek(JPopupMenu::addSeparator)
                .add(
                    // The menu is built as it opens, in the palette of that moment.
                    UI.of(ViewPartsUtil.item(delete, true, () -> confirmDelete(id)))
                    .withForeground(palette.get().TROUBLE())
                );
            }))
            .get(JPopupMenu.class);
    }

    private void rename(UUID id) {
        state.get().find(id).ifPresent(named -> {
            Lang.Dialogs words = state.get().lang().DIALOGS();
            Object answer = JOptionPane.showInputDialog(
                this,
                words.A_NEW_NAME_FOR(named.name()),
                words.RENAME_A_GENIE(),
                JOptionPane.PLAIN_MESSAGE,
                null,
                null,
                named.name()
            );
            if (answer instanceof String text && !text.isBlank())
                state.update(From.VIEW, it -> it.update(id, genie -> genie.withName(text.strip())));
        });
    }

    /// Links the genie's workspace into the user's documents, called as the Actions page calls it
    /// unless the user names it, and says where the link is, or why there is none.
    private void linkWorkspace(UUID id) {
        state.get().find(id).ifPresent(genie -> {
            Lang.Dialogs words = state.get().lang().DIALOGS();
            try {
                Home.Link link = app.link(id, Home.WORKSPACE, app.documents(), Home.linkName(genie.name(), Home.WORKSPACE));
                JOptionPane.showMessageDialog(
                    this,
                    words.WORKSPACE_IS_IN_YOUR_FOLDER_NOW_IT_IS_A_LINK_NOT_A_COPY(
                        genie.name(),
                        link.madeNow(),
                        String.valueOf(app.documents().getFileName()),
                        String.valueOf(link.at().getFileName())
                    ),
                    words.LINKED(),
                    JOptionPane.INFORMATION_MESSAGE
                );
            } catch (IOException failed) {
                JOptionPane.showMessageDialog(this, failed.getMessage(), words.COULD_NOT_LINK(), JOptionPane.WARNING_MESSAGE);
            }
        });
    }

    /// The troubles, newest first, each with its stack trace, which the user can select and copy.
    /// Once seen, they are off the window; the error log keeps them.
    private void showTroubles() {
        Tuple<Trouble> seen = state.get().troubles();
        if (seen.isEmpty()) return;
        StringBuilder details = new StringBuilder();
        for (int i = seen.size() - 1; i >= 0; i--) details.append(seen.get(i).details()).append('\n');
        Lang.Dialogs words = state.get().lang().DIALOGS();
        String what = words.THINGS_WENT_WRONG_THAT_GENIES_DID_NOT_EXPECT(seen.size());
        UI.dialog(SwingUtilities.getWindowAncestor(this), words.WHAT_WENT_WRONG())
            .withOnCloseOperation(UI.OnWindowClose.DISPOSE)
            .onClosed(_ -> state.update(From.VIEW, now -> now.withoutTroubles(seen)))
            .add(UI.use(look, () ->
                panel("fill, wrap 1, ins 16 18 16 18, gap 10", "[grow]", "[][][grow][]").group(Skin.FRAME)
                .add("growx, wmin 0", label(what).group(Skin.TITLE))
                .add("growx, wmin 0",
                    label(words.GENIES_CARRIED_ON_ALL_OF_IT_IS_KEPT_IN(app.errorLog().toString()))
                    .group(Skin.META)
                )
                .add("grow, push, w 760, h 380",
                    scrollPane()
                    .add(
                        textArea(details.toString()).group(Skin.INPUT)
                        .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12)))
                        .peek(area -> { area.setEditable(false); area.setCaretPosition(0); })
                    )
                )
                .add("right",
                    button(words.CLOSE()).group(Skin.QUIET_BUTTON)
                    .onClick(it -> SwingUtilities.getWindowAncestor(it.getComponent()).dispose())
                )
                .get(JPanel.class)
            ))
            .show();
    }

    /// Asks before a genie is deleted for good. A lamp from elsewhere is not deleted, only
    /// removed from Genies, so the question says that instead.
    private void confirmDelete(UUID id) {
        state.get().find(id).ifPresent(doomed -> {
            Lang.Dialogs words = state.get().lang().DIALOGS();
            ConfirmAnswer answer = doomed.fromElsewhere()
                ? UI.confirmation(words.REMOVE_FROM_GENIES_ITS_LAMP_STAYS_WHERE_IT_IS(doomed.name(), whereFrom(doomed)))
                  .titled(words.REMOVE_A_LAMP_FROM_GENIES())
                  .yesOption(words.REMOVE()).noOption(words.KEEP()).cancelOption("").defaultOption(ConfirmAnswer.NO)
                  .show()
                : UI.confirmation(words.DELETE_FOR_GOOD_ITS_HOME_AND_YOUR_CONVERSATIONS_WITH_IT(doomed.name()))
                  .titled(words.DELETE_A_GENIE())
                  .yesOption(words.DELETE()).noOption(words.KEEP()).cancelOption("").defaultOption(ConfirmAnswer.NO)
                  .show();
            if (answer == ConfirmAnswer.YES) app.delete(id);
        });
    }

    /// Asks which lamp to add, and adds it, or says why it cannot.
    private void addLamp() {
        JFileChooser chooser = new JFileChooser(System.getProperty("user.home"));
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        Lang.Dialogs words = state.get().lang().DIALOGS();
        chooser.setDialogTitle(words.ADD_A_LAMP_MADE_WITH_OILLAMP_AT());
        if (chooser.showDialog(this, words.ADD()) != JFileChooser.APPROVE_OPTION) return;
        try {
            app.addLamp(chooser.getSelectedFile().toPath());
        } catch (IOException failed) {
            JOptionPane.showMessageDialog(this, failed.getMessage(), words.NOT_A_LAMP(), JOptionPane.WARNING_MESSAGE);
        }
    }

    /// Sends the revised question on a new branch, and follows that branch to its end.
    private void askInstead(Entry question, String changed) {
        follow.ifPresent(FollowTheEnd::toEnd);
        app.askInstead(question.ref(), changed);
    }

    /// Sends the draft and scrolls the chat to the bottom, where the sent message appears.
    private void send() {
        follow.ifPresent(FollowTheEnd::toEnd);
        app.send();
    }

    /// Shows the current conversation up to the entry `leaf`. The arrows under an edited user
    /// message call this to switch conversation versions.
    private void showLeaf(String leaf) {
        Genie shown = genie.get();
        shown.conversations().current().ifPresent(it -> app.goTo(shown.id(), it.file(), leaf));
    }

    private void chooseAttachments() {
        UUID id = genie.get().id();
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(chatWords.get().ATTACH_FILES_TO_MESSAGE());
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
            for (File file : chooser.getSelectedFiles()) app.attachFile(id, file.toPath());
    }

    private void giveFile(UUID id, String name) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(state.get().lang().DIALOGS().GIVE_A_FILE(name));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
            app.giveFile(id, chooser.getSelectedFile().toPath());
    }

    private void confirmRemoveHandout(String file) {
        Lang.Dialogs words = state.get().lang().DIALOGS();
        Genie shown = genie.get();
        ConfirmAnswer answer =
            UI.confirmation(words.DELETE_FROM_GENIES_OUTBOX_FOR_GOOD_SAVED_COPIES_STAY(file, shown.name()))
            .titled(words.DELETE_A_FILE())
            .yesOption(words.DELETE()).noOption(words.KEEP()).cancelOption("").defaultOption(ConfirmAnswer.NO)
            .show();
        if (answer == ConfirmAnswer.YES) app.removeOutboxFile(shown.id(), file);
    }

    /// Asks where to save the outbox file `file`, and before it replaces a file that is there.
    private void saveHandout(String file) {
        JFileChooser chooser = new SaveFileChooser(this::confirmReplace);
        chooser.setDialogTitle(state.get().lang().DIALOGS().SAVE(file));
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), file));
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path target = chooser.getSelectedFile().toPath();
            app.saveOutboxFile(genie.get().id(), file, target);
        }
    }

    private boolean confirmReplace(SaveFileChooser chooser, File existing) {
        Lang.Dialogs words = state.get().lang().DIALOGS();
        return UI.confirmation(words.IS_THERE_ALREADY_REPLACE_IT(existing.getName()))
            .titled(words.REPLACE_A_FILE())
            .yesOption(words.REPLACE()).noOption(words.KEEP()).cancelOption("").defaultOption(ConfirmAnswer.NO)
            .parent(chooser)
            .show() == ConfirmAnswer.YES;
    }

    /// Since when `it` works on what the user asked, if its model runs on this computer.
    private Optional<Instant> workingOnThisComputerSince(Genie it) {
        return app.usesAModelOnThisComputer(it.id()) ? Optional.ofNullable(workingSince.get(it.id())) : Optional.empty();
    }

    /// Notes since when each genie works, also those whose chat is not shown.
    private void noteWhoWorks() {
        for (Genie it : genies.get())
            if (it.phase() == Genie.Phase.WORKING) workingSince.putIfAbsent(it.id(), Instant.now());
            else workingSince.remove(it.id());
    }

    /// Loops the pulse for as long as any genie works, wakes or falls asleep.
    private void breathe() {
        if (breathing) return;
        breathing = true;
        UI.animateFor(1.2, TimeUnit.SECONDS)
        .asLongAs(_ -> anyWorksOrWakes())
        .go(new Animation() {
            @Override public void run(AnimationStatus status) { pulse.set(status.progress()); }
            @Override public void finish(AnimationStatus status) { breathing = false; }
        });
    }

    private boolean anyWorksOrWakes() {
        return genies.get().stream().anyMatch(it -> it.phase() == Genie.Phase.WORKING || it.phase().isBetween());
    }

    /// `status`, through whose words a wave of the flame's light runs while `genie` wakes or falls
    /// asleep. Making a sandbox, or saving its home, can take minutes with the same words shown;
    /// the wave shows that it goes on.
    ///
    /// The words between the waves are a little dimmer than the status otherwise is, and the
    /// wave's crest is brighter than the flame, by night, and deeper, by day: the subtext and
    /// the flame alone are too alike in brightness for the wave to be seen at a glance. The crest
    /// is a band rather than a point, so that a few letters at a time are lit by it.
    private UIForLabel<JLabel> waving(UIForLabel<JLabel> status, Val<Genie> genie) {
        return status.withStyle(Themed.of(Viewable.of(Wave.class, genie, pulse, (it, at) -> it.phase().isBetween() ? new Wave(true, at) : Wave.NONE), theme), (themed, it) -> {
            var wave = themed.item();
            Palette p = themed.palette();
            if (!wave.on()) return it;
            Color dim = ContrastUtil.mix(p.SUBTEXT(), p.NIGHT(), p.isDark() ? 0.35 : 0.25);
            Color crest = ContrastUtil.mix(p.FLAME(), p.isDark() ? Color.WHITE : Color.BLACK, p.isDark() ? 0.35 : 0.15);
            return it.componentFont(f -> f.gradient(g -> g
                .type(UI.GradientType.LINEAR)
                .span(UI.Span.LEFT_TO_RIGHT)
                .cycle(UI.Cycle.REPEAT)
                .colors(dim, dim, p.FLAME(), crest, p.FLAME(), dim, dim)
                .fractions(0, 0.2, 0.38, 0.5, 0.62, 0.8, 1)
                .size(WAVE_LENGTH)
                .offset(wave.at() * WAVE_LENGTH, 0)
            ));
        });
    }

    /// Whether a wave runs through a status, and where it is, from 0 to 1 of its length.
    private record Wave(boolean on, double at) {
        /// No wave; the same however the pulse goes, so a status that does not wave is not
        /// styled anew at each step of it.
        static final Wave NONE = new Wave(false, 0);
    }
}
