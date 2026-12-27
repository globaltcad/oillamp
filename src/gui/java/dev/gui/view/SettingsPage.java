package dev.gui.view;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.event.MouseEvent;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.jspecify.annotations.Nullable;

import dev.gui.Genies;
import dev.gui.model.GeniesState;
import dev.gui.model.Lang;
import dev.gui.model.Palette;
import dev.gui.model.Settings;

import sprouts.From;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForButton;
import swingtree.UIForPanel;
import swingtree.animation.Animation;
import swingtree.animation.AnimationStatus;
import swingtree.animation.LifeTime;
import swingtree.api.Layout;
import swingtree.layout.FlowCell;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;
import swingtree.style.StyledString;

import static swingtree.UI.*;

/// The settings: where the genies' model runs, and how they reach it.
///
/// They offer two ways to a model. The simple one comes first: Genies sets up Ollama on this
/// computer, with a model suggested for it. The advanced one is folded away: Eden AI, a model
/// server elsewhere, or any model server on this computer.
///
/// Without genies, the page is the first thing the user sees, and welcomes them: the lamp lights,
/// Pip takes form from its flame ([WelcomeScene]), and a few lines say what genies are and what
/// they need.
///
/// Every field is a lens onto one value of the [GeniesState], so the page keeps nothing of its
/// own but its welcome's animation. The app keeps the settings when the page is left, by Done or
/// otherwise.
final class SettingsPage {

    private SettingsPage() {}

    /*
     *  A form on a responsive grid. The card's settings come in two halves, side by side once
     *  the card is wider than its reference width, one above the other otherwise:
     *
     *                 very small  small  medium  large  very large  oversize
     *      half            12       12     12     12       12          6
     *
     *  Each half is a grid of its own, as a pair of cells per setting, a label and its field:
     *
     *      label           12       12     12     12        4          3
     *      field           12       12     12     12        8          9
     *
     *  So in a wide half the labels stand left of their fields, and in a narrow one above them,
     *  where a long label is never cut short. The card itself is a cell of the page's grid,
     *  narrower on a wide page so lines stay short.
     */
    private static final int PAGE_REFERENCE = 900;
    private static final int CARD_REFERENCE = ModelPart.CARD_REFERENCE;
    private static final FlowCell CARD = AUTO_SPAN(it ->
        it.fill(true)
        .verySmall(12).small(12).medium(12).large(10).veryLarge(8).oversize(8)
    );
    private static final FlowCell WHOLE = AUTO_SPAN(it ->
        it.verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12)
    );

    /// The palette's switch, the language's box and the tone's box: side by side, or one under
    /// the other on a card too narrow for them, as [#fitInARow] says.
    private static final Layout CONTROLS_IN_A_ROW =
        Layout.mig(
            LayoutConstraint.of("ins 0, gap 12"),
            LayoutConstraint.of(""),
            LayoutConstraint.of("[center]")
        );
    private static final Layout CONTROLS_IN_A_COLUMN =
        Layout.mig(
            LayoutConstraint.of("ins 0, wrap 1, gap 0 12"),
            LayoutConstraint.of(""),
            LayoutConstraint.of("")
        );

    /*
     *  The welcome on a grid of its own, its words and the room for its picture:
     *
     *                 very small  small  medium  large  very large  oversize
     *      words           12       12     12     12        7          7
     *      picture         12       12     12     12        5          5
     *
     *  So in a wide welcome the words stand left of the picture, and in a narrow one below it.
     *  The picture is painted on the whole welcome, so that it can move from the middle to its
     *  room beside the words.
     */
    private static final int WELCOME_REFERENCE = 760;

    /// How much larger the welcome's words grow, at most, as it grows wider than its reference
    /// width: as much larger as it is wider.
    private static final double MOST_LARGER = 1.35;
    private static final int BESIDE_SPAN = 5;
    private static final FlowCell WORDS = AUTO_SPAN(it ->
        it.align(UI.VerticalAlignment.CENTER)
        .verySmall(12).small(12).medium(12).large(12).veryLarge(12 - BESIDE_SPAN).oversize(12 - BESIDE_SPAN)
    );
    private static final FlowCell BESIDE = AUTO_SPAN(it ->
        it.verySmall(12).small(12).medium(12).large(12).veryLarge(BESIDE_SPAN).oversize(BESIDE_SPAN)
    );

    /// When the welcome's words fade in, and how long they take, in seconds of its play.
    private static final double WORDS_FROM = 7.4;
    private static final double WORDS_TAKE = 0.8;

    /// How tall the welcome's picture is. The genie's hat is some 140 units below its top, so the
    /// top of the picture is cut away, leaving room above the hat for the genie to float and
    /// sparkle in: `LEAST_CUT` while the welcome is `UNCUT_WIDTH` wide or wider, `PICTURE_CUT`
    /// once it is `CUT_WIDTH` or narrower, where the empty top would look tall beside the
    /// picture's narrow sides, and in between, an even share. The lamp and the genie stay their
    /// size, at the bottom.
    private static final int PICTURE_HEIGHT = 360;
    private static final int LEAST_CUT = 90;
    private static final int PICTURE_CUT = 115;
    private static final int UNCUT_WIDTH = 760;
    private static final int CUT_WIDTH = 360;

    /// In a wide welcome, when the genie, once it has taken form, moves aside, and how long that
    /// takes; then when the words fade in on its left, and how long they take, in seconds of its
    /// play. When the settings' cards appear, [WelcomeCards] says.
    private static final double ASIDE_FROM = 8.0;
    private static final double ASIDE_TAKES = 1.0;
    private static final double WORDS_BESIDE_FROM = 8.8;
    private static final double WORDS_BESIDE_TAKE = 1.2;

    static UIForAnySwing<?, ?> of(Var<GeniesState> state, Genies app, Val<Boolean> visible) {
        Val<Theme> theme = Theme.of(state);
        Val<Lang.SettingsPage> words = Theme.langOf(state).viewAs(Lang.SettingsPage.class, Lang::SETTINGS_PAGE);
        // The window in the light palette, or the dark one.
        Var<Boolean> light = state.zoomTo(
            it -> !it.palette().isDark(),
            (it, on) -> it.withPalette(on ? Palette.LIGHT : Palette.DARK)
        );
        // The language and tone every text of the window is said in.
        Var<Lang> lang = state.zoomTo(GeniesState::lang, GeniesState::withLang);
        Val<Boolean> technical = lang.viewAs(Boolean.class, it -> it.tone() == Lang.Tone.TECHNICAL);
        // Its spoken part, as the language box chooses it, leaving the tone as it is.
        Var<Lang.Spoken> spoken = lang.zoomTo(Lang::spoken, Lang::withSpoken);
        // Its tone, as the tone box chooses it, leaving the spoken language as it is.
        Var<Lang.Tone> tone = lang.zoomTo(Lang::tone, Lang::withTone);
        // Whether the personalization card is wide enough for its controls side by side, which
        // the card asks as it is resized, and as the words in the controls change with the
        // language.
        Var<Boolean> controlsInARow = Var.of(true);
        AtomicReference<JComponent> personalization = new AtomicReference<>();
        AtomicReference<JComponent> controls = new AtomicReference<>();
        Runnable arrangeControls = () -> {
            controlsInARow.set(fitInARow(personalization.get(), controls.get()));
            if (controls.get() != null) controls.get().repaint();
        };
        Viewable.cast(lang).onChange(From.ALL, _ -> SwingUtilities.invokeLater(arrangeControls));
        Var<Settings> settings = state.zoomTo(GeniesState::settings, GeniesState::withSettings);
        Var<Boolean> advanced = state.zoomTo(GeniesState::advanced, GeniesState::withAdvanced);
        Val<Boolean> simple = advanced.viewAs(Boolean.class, it -> !it);
        Val<String> problem = state.viewAsString(it -> it.settingsProblem().orElse(""));
        Val<Boolean> hasProblem = state.viewAs(Boolean.class, it -> it.advanced() && it.settingsProblem().isPresent());
        Val<Boolean> fine = state.viewAs(Boolean.class, it -> it.advanced() && it.settingsProblem().isEmpty());
        Val<Boolean> welcome = state.viewAs(Boolean.class, it -> !it.hasGenies());
        Val<Boolean> playfulWelcome = Viewable.of(Boolean.class, welcome, technical, (shown, tech) -> shown && !tech);
        Val<Boolean> technicalWelcomeShown = Viewable.of(Boolean.class, welcome, technical, (shown, tech) -> shown && tech);
        Val<String> awakeNote = state.viewAsString(it -> it.noteForAwakeGenies().orElse(""));
        Val<Boolean> anyAwake = awakeNote.viewAs(Boolean.class, it -> !it.isEmpty());
        // Whether the card's halves stand side by side.
        Var<Boolean> split = Var.of(false);
        // The welcome plays when Genies starts without genies, and again when the last is
        // deleted. Its clock is the seconds since it began, and it runs as long as it is shown.
        // A click on the genie starts another play of its picture, on the same clock.
        Var<Double> clock = Var.of(welcome.get() ? 0.0 : WelcomeCards.BELOW_AT);
        // In the technical tone there is no mascot to wait for: the welcome and its cards show at once.
        Val<Double> shownClock = Viewable.of(Double.class, clock, technical, (at, tech) -> tech ? WelcomeCards.BELOW_AT + 10 : at);
        Var<WelcomeScene.Play> scene = Var.of(WelcomeScene.Play.first(0));
        // How much of the welcome's picture is cut from its top, in units, and the welcome
        // itself, so that the page can paint its light where it is.
        Var<Integer> cut = Var.of(LEAST_CUT);
        AtomicReference<JComponent> welcomeBox = new AtomicReference<>();
        // How the welcome fits its width, and how far its picture has moved from the middle to
        // its room beside the words, from 0 to 1.
        Var<Fit> fit = Var.of(new Fit(false, 1));
        Var<Double> aside = Var.of(0.0);
        // Without genies, the cards come after the welcome has had its moment.
        Var<WelcomeCards> cards = Var.of(WelcomeCards.of(welcome.get(), technical.get(), clock.get(), fit.get().wide()));
        Val<Boolean> cardsShown = cards.viewAs(Boolean.class, WelcomeCards::shown);
        AtomicLong began = new AtomicLong();
        AtomicBoolean playing = new AtomicBoolean();
        if (welcome.get() && !technical.get()) play(clock, scene, fit, aside, welcome, technical, began, playing);
        Viewable.cast(welcome).onChange(From.ALL, it -> {
            if (it.currentValue().orElse(false) && !technical.get()) play(clock, scene, fit, aside, welcome, technical, began, playing);
        });
        Viewable.cast(technical).onChange(From.ALL, it -> {
            if (!it.currentValue().orElse(false) && welcome.get()) play(clock, scene, fit, aside, welcome, technical, began, playing);
        });
        // After the welcome's own listeners above, so that a welcome that begins has its clock back at 0.
        Runnable followWelcome = () -> cards.update(it -> it.follow(welcome.get(), technical.get(), clock.get(), fit.get().wide()));
        Viewable.cast(welcome).onChange(From.ALL, _ -> followWelcome.run());
        Viewable.cast(technical).onChange(From.ALL, _ -> followWelcome.run());
        Viewable.cast(clock).onChange(From.ALL, _ -> followWelcome.run());
        // The settings every genie shares: how they reach their model.
        UIForPanel<JPanel> modelCard =
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 14, 12).group(Skin.CARD)
            .withMinSize(0, 0).withPrefSize(CARD_REFERENCE, 0)
            // Split where the grid puts the halves side by side: past its reference width.
            .onResize(it -> split.set(it.getComponent().getWidth() > UI.scale(CARD_REFERENCE)))
            .isVisibleIf(cardsShown)
            .add(WHOLE,
                box(split.viewAs(Layout.class, beside -> beside ? ModelPart.SWITCH_BESIDE : ModelPart.SWITCH_UNDER))
                .add(
                    box("fill, wrap 1, ins 0, gap 12")
                    .add("growx, wmin 0", label(Viewable.of(String.class, welcome, words, (it, page) -> it ? page.YOUR_GENIES_MODEL() : page.SETTINGS())).group(Skin.EMPTY_TITLE))
                    .add("growx, wmin 0",
                        ViewPartsUtil.wrapped(
                            theme,
                            Viewable.of(String.class, advanced, words, (it, page) -> it
                                ? page.WHERE_YOUR_GENIES_MODEL_RUNS_AND_HOW_THEY_REACH_IT()
                                : page.GENIES_SETS_UP_A_MODEL_ON_THIS_COMPUTER_FOR_YOU_WITH_OLLAMA()
                            ),
                            Palette::SUBTEXT,
                            Val.of(true)
                        )
                    )
                    .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, awakeNote, Palette::SUBTEXT, anyAwake))
                )
                .add(
                    box("ins 0, hidemode 3")
                    .add(
                        ViewPartsUtil.link(theme, words.viewAsString(it -> it.ADVANCED_EDEN_AI_OR_A_MODEL_SERVER_OF_YOUR_OWN() + "  ›")).isVisibleIf(simple)
                        .withTooltip(words.viewAsString(Lang.SettingsPage::FOR_A_MODEL_ELSEWHERE_OR_A_MODEL_SERVER_OTHER_THAN_OLLAMA))
                        .onClick(_ -> advanced.set(From.VIEW, true))
                    )
                    .add(
                        ViewPartsUtil.link(theme, words.viewAsString(it -> "‹  " + it.BACK_TO_THE_SIMPLE_WAY_OLLAMA_SET_UP_BY_GENIES())).isVisibleIf(advanced)
                        .onClick(_ -> advanced.set(From.VIEW, false))
                    )
                )
            );
        // Only one button at a time asks to be pressed: while the simple way offers to set up a
        // model, that is its button, and the ones that go on without it are plain.
        Val<Boolean> modelOffered = Viewable.of(Boolean.class, state, simple, (it, on) -> on && it.ollama().offersToSetUp(it.settings()));
        Val<Boolean> readyForAGenie = state.viewAs(Boolean.class, it ->
            !it.hasGenies() &&
            it.settingsProblem().isEmpty() &&
            !it.ollama().step().isBusy()
        );
        modelCard = ModelPart.addTo(modelCard, state, app, settings, advanced, split, Val.of(true), false);
        modelCard =
            modelCard
            .add(WHOLE, ViewPartsUtil.wrapped(theme, problem, Palette::TROUBLE, hasProblem))
            .add(WHOLE, label(words.viewAsString(it -> "✓  " + it.YOUR_GENIES_CAN_REACH_THEIR_MODEL())).group(Skin.FINE).isVisibleIf(fine))
            .add(WHOLE,
                box("fill, ins 0, hidemode 3", "[grow, right]")
                .add(doneButton(words, app, Skin.FLAME_BUTTON, Viewable.of(Boolean.class, welcome, modelOffered, (first, offered) -> !first && !offered)))
                .add(doneButton(words, app, Skin.QUIET_BUTTON, Viewable.of(Boolean.class, welcome, modelOffered, (first, offered) -> !first && offered)))
                .add(firstGenieButton(words, app, Skin.FLAME_BUTTON, Viewable.of(Boolean.class, readyForAGenie, modelOffered, (ready, offered) -> ready && !offered)))
                .add(firstGenieButton(words, app, Skin.QUIET_BUTTON, Viewable.of(Boolean.class, readyForAGenie, modelOffered, (ready, offered) -> ready && offered)))
            );
        return
            scrollPane(conf -> conf.fitWidth(true)).group(Skin.PAGE).withEmptyBorder(0)
            // No header above the settings: under the title bar, which is the sea, as the
            // list of genies beside them.
            .withStyle(it -> it.marginTop(0))
            .isVisibleIf(visible)
            .withHorizontalScrollBarPolicy(UI.Active.NEVER)
            .withVerticalScrollIncrement(24)
            .add(
                panel().withFlowLayout(UI.HorizontalAlignment.CENTER, 0, 30)
                .withMinSize(0, 0).withPrefSize(PAGE_REFERENCE, 0)
                // The welcome's light, on the whole page behind it, so that only the window's
                // edges cut it off.
                .withStyle(Themed.of(shownClock, theme), (themed, it) -> {
                    var at = themed.item();
                    Palette p = themed.palette();
                    return it.backgroundColor(p.TRANSPARENT()).padding(0, 16 - Look.CANAL, 0, 16)
                    .painter(UI.Layer.BACKGROUND, g -> {
                        if (technical.get()) return;
                        JComponent shown = welcomeBox.get();
                        if (shown == null || !shown.isVisible()) return;
                        // SwingTree scales a painter's units to pixels; the welcome paints in pixels.
                        g.scale(1 / UI.scale(), 1 / UI.scale());
                        g.translate(shown.getX() + asideBy(shown.getWidth(), aside.get()), shown.getY());
                        WelcomeScene.light(g, p, shown.getWidth(), UI.scale(PICTURE_HEIGHT), UI.scale(cut.get()), scene.get(), at);
                    });
                })
                .add(CARD, welcome(state, shownClock, scene, cut, fit, aside, welcomeBox, playfulWelcome, technical))
                .add(CARD, technicalWelcome(state, technicalWelcomeShown))
                .add(CARD, modelCard)
                // How the window looks, and the language and tone it speaks in, which take
                // effect at once, and are kept as they change.
                .add(CARD,
                    panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 14, 12).group(Skin.CARD)
                    .withMinSize(0, 0).withPrefSize(CARD_REFERENCE, 0)
                    .isVisibleIf(cardsShown)
                    .peek(personalization::set)
                    .onResize(_ -> arrangeControls.run())
                    .add(WHOLE,
                        box(split.viewAs(Layout.class, beside -> beside ? ModelPart.SWITCH_BESIDE : ModelPart.SWITCH_UNDER))
                        .add(
                            box("fill, wrap 1, ins 0, gap 12")
                            .add("growx, wmin 0", label(words.viewAsString(Lang.SettingsPage::PERSONALIZATION)).group(Skin.EMPTY_TITLE))
                            .add("growx, wmin 0",
                                ViewPartsUtil.wrapped(
                                    theme,
                                    words.viewAsString(Lang.SettingsPage::ITS_LIGHT_ITS_LANGUAGE_AND_ITS_TONE),
                                    Palette::SUBTEXT,
                                    Val.of(true)
                                )
                            )
                        )
                        // The palette's switch, the language's box and the tone's box.
                        .add(
                            box(controlsInARow.viewAs(Layout.class, row -> row ? CONTROLS_IN_A_ROW : CONTROLS_IN_A_COLUMN))
                            .peek(controls::set)
                            .add(ViewPartsUtil.eitherOr(theme, words.viewAsString(Lang.SettingsPage::DARK), words.viewAsString(Lang.SettingsPage::LIGHT), light, Val.of(true), light::set))
                            .add(
                                comboBox(spoken, Lang.Spoken::NAME_IN_ITSELF)
                                .withTooltip(words.viewAsString(Lang.SettingsPage::THE_LANGUAGE_GENIES_SPEAKS))
                            )
                            .add(
                                comboBox(tone, t -> t == Lang.Tone.TECHNICAL ? words.get().TECHNICAL() : words.get().PLAYFUL())
                                .withTooltip(words.viewAsString(Lang.SettingsPage::THE_TONE_GENIES_SPEAKS_IN))
                            )
                        )
                    )
                )
            );
    }

    /// Whether the `controls` of the `card`, side by side with the gap of [#CONTROLS_IN_A_ROW]
    /// between them, fit within its padding and the gaps of its flow at its edges. Their widths
    /// do not depend on how they are arranged, so the answer settles at once.
    private static boolean fitInARow(@Nullable JComponent card, @Nullable JComponent controls) {
        if (card == null || controls == null) return true;
        int needed = UI.scale(12) * (controls.getComponentCount() - 1);
        for (java.awt.Component control : controls.getComponents()) needed += control.getPreferredSize().width;
        java.awt.Insets padding = card.getInsets();
        return card.getWidth() - padding.left - padding.right - 2 * UI.scale(14) >= needed;
    }

    /// The welcome in the technical tone: the same words without the genie mascot or its picture,
    /// using the full width and shown at once.
    private static UIForAnySwing<?, ?> technicalWelcome(final Var<GeniesState> state, final Val<Boolean> visible) {
        Val<Theme> theme = Theme.of(state);
        Val<Lang.SettingsPage> words = Theme.langOf(state).viewAs(Lang.SettingsPage.class, Lang::SETTINGS_PAGE);
        Val<String> foundKey = state.viewAsString(it ->
            it.environmentKey().isPresent() && it.settings().place() == Settings.Place.EDEN_AI
                ? it.lang().SETTINGS_PAGE().GENIES_FOUND_AN_EDEN_AI_KEY_WHERE_IT_WAS_STARTED()
                : it.lang().SETTINGS_PAGE().TO_THINK_GENIES_NEED_A_MODEL_GENIES_CAN_SET_ONE_UP_FOR_YOU()
        );
        Val<Fit> fit = Val.of(new Fit(false, 1));
        Val<Double> clock = Val.of(WelcomeCards.BELOW_AT + 10);
        Val<Double> aside = Val.of(0.0);
        return
            panel().withFlowLayout(UI.HorizontalAlignment.CENTER, 0, 4)
            .withMinSize(0, 0).withPrefSize(WELCOME_REFERENCE, 0)
            .withStyle(theme, (now, it) -> it.backgroundColor(now.palette().TRANSPARENT()))
            .isVisibleIf(visible)
            .add(WHOLE,
                box("wrap 1, ins 0, gap 12", "[grow, fill]").withMinSize(0, 0)
                .add("growx, wmin 0", fading(theme, words.viewAsString(Lang.SettingsPage::WELCOME_TO_GENIES), 22, Palette::TEXT, clock, fit, aside))
                .add("growx, wmin 0",
                    fading(
                        theme,
                        words.viewAsString(Lang.SettingsPage::A_GENIE_IS_AN_AI_HELPER_WITH_A_COMPUTER_OF_ITS_OWN),
                        14,
                        Palette::SUBTEXT,
                        clock,
                        fit,
                        aside
                    )
                )
                .add("growx, wmin 0", fading(theme, foundKey, 14, Palette::SUBTEXT, clock, fit, aside))
            );
    }

    /// The welcome, above the settings while there are no genies: its picture, and its words. In
    /// a wide welcome, the genie moves aside once it has taken form, and the words fade in on its
    /// left; in a narrow one, they fade in below it.
    private static UIForAnySwing<?, ?> welcome(
        final Var<GeniesState> state,
        final Val<Double> clock,
        final Var<WelcomeScene.Play> scene,
        final Var<Integer> cut,
        final Var<Fit> fit,
        final Val<Double> aside,
        final AtomicReference<JComponent> welcomeBox,
        final Val<Boolean> welcome,
        final Val<Boolean> technical
    ) {
        Val<Theme> theme = Theme.of(state);
        Val<Lang.SettingsPage> words = Theme.langOf(state).viewAs(Lang.SettingsPage.class, Lang::SETTINGS_PAGE);
        Val<Fit> layoutFit = Viewable.of(Fit.class, fit, technical, (it, tech) -> tech ? new Fit(false, it.larger()) : it);
        Val<Double> paintedClock = Viewable.of(Double.class, clock, technical, (at, tech) -> tech ? -1.0 : at);
        Val<String> foundKey = state.viewAsString(it ->
            it.environmentKey().isPresent() && it.settings().place() == Settings.Place.EDEN_AI
                ? it.lang().SETTINGS_PAGE().GENIES_FOUND_AN_EDEN_AI_KEY_WHERE_IT_WAS_STARTED()
                : it.lang().SETTINGS_PAGE().TO_THINK_GENIES_NEED_A_MODEL_GENIES_CAN_SET_ONE_UP_FOR_YOU()
        );
        Val<Integer> room = Viewable.of(Integer.class, cut, technical, (it, tech) -> tech ? 0 : PICTURE_HEIGHT - it);
        return
            // Rows close together: the page already keeps the welcome apart from the card below.
            panel().withFlowLayout(UI.HorizontalAlignment.CENTER, 0, 4)
            .withMinSize(0, 0).withPrefSize(WELCOME_REFERENCE, 0)
            .isVisibleIf(welcome).peek(welcomeBox::set)
            .onResize(it -> {
                int width = it.getComponent().getWidth();
                double narrowed = (UNCUT_WIDTH - UI.unscale(width)) / (double) (UNCUT_WIDTH - CUT_WIDTH);
                cut.set((int) Math.round(LEAST_CUT + (PICTURE_CUT - LEAST_CUT) * Math.max(0, Math.min(1, narrowed))));
                // Wide where the grid puts the words beside the picture: from four fifths of its
                // reference width on.
                fit.set(new Fit(
                    5 * width >= 4 * UI.scale(WELCOME_REFERENCE),
                    Math.max(1, Math.min(MOST_LARGER, UI.unscale(width) / (double) WELCOME_REFERENCE))
                ));
            })
            // Painted whole, its cut top above the welcome, and as far aside as it has moved.
            .withStyle(Themed.of(paintedClock, theme), (themed, it) -> {
                var at = themed.item();
                Palette p = themed.palette();
                int width = UI.scale(it.componentWidth());
                if (at < 0) return it.backgroundColor(p.TRANSPARENT());
                return it.backgroundColor(p.TRANSPARENT()).painter(UI.Layer.CONTENT, g -> {
                    // SwingTree scales a painter's units to pixels; the welcome paints in pixels.
                    g.scale(1 / UI.scale(), 1 / UI.scale());
                    g.translate(asideBy(width, aside.get()), -UI.scale(cut.get()));
                    WelcomeScene.paint(g, p, width, UI.scale(PICTURE_HEIGHT), scene.get(), at);
                });
            })
            // The genie, once it has taken form, and its lamp can be clicked: it vanishes in a
            // poof, and another genie comes.
            .onMouseMove(it -> {
                if (technical.get()) return;
                boolean onGenie = scene.get().formed(clock.get()) && onPicture(it.getEvent(), it.getComponent().getWidth(), cut, aside);
                it.getComponent().setCursor(Cursor.getPredefinedCursor(onGenie ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            })
            .onMouseClick(it -> {
                if (technical.get()) return;
                if (scene.get().formed(clock.get()) && onPicture(it.getEvent(), it.getComponent().getWidth(), cut, aside))
                    scene.set(scene.get().poof(clock.get()));
            })
            // The room for the picture: above the words in a narrow welcome, beside them in a wide one.
            .add(WHOLE,
                box().withMinSize(0, 0)
                .withHeightExactly(room)
                .isVisibleIf(layoutFit.viewAs(Boolean.class, it -> !it.wide()))
            )
            .add(WORDS,
                box("wrap 1, ins 0, gap 12", "[grow, fill]").withMinSize(0, 0)
                .add("growx, wmin 0", fading(theme, words.viewAsString(Lang.SettingsPage::WELCOME_TO_GENIES), 22, Palette::TEXT, clock, layoutFit, aside))
                .add("growx, wmin 0",
                    fading(
                        theme,
                        words.viewAsString(Lang.SettingsPage::A_GENIE_IS_AN_AI_HELPER_WITH_A_COMPUTER_OF_ITS_OWN),
                        14,
                        Palette::SUBTEXT,
                        clock,
                        layoutFit,
                        aside
                    )
                )
                .add("growx, wmin 0", fading(theme, foundKey, 14, Palette::SUBTEXT, clock, layoutFit, aside))
            )
            .add(BESIDE,
                box().withMinSize(0, 0)
                .withHeightExactly(room)
                .isVisibleIf(layoutFit.viewAs(Boolean.class, Fit::wide))
            );
    }

    /// Whether `event` is on the genie or its lamp in a welcome `width` pixels wide. The event's
    /// own position is in pixels, as the picture is painted in; SwingTree's `mouseX()` and
    /// `mouseY()` are in units, which miss the genie by as much as the window is scaled.
    private static boolean onPicture(MouseEvent event, int width, Val<Integer> cut, Val<Double> aside) {
        return WelcomeScene.hits(
            width, UI.scale(PICTURE_HEIGHT),
            event.getX() - asideBy(width, aside.get()),
            event.getY() + UI.scale(cut.get())
        );
    }

    /// How many pixels the welcome's picture is right of the middle of a welcome `width` pixels
    /// wide, `aside` of the way to the middle of its room beside the words. It eases in and out.
    private static int asideBy(int width, double aside) {
        double eased = aside * aside * (3 - 2 * aside);
        return (int) Math.round(eased * width * (12 - BESIDE_SPAN) / 24.0);
    }

    /// Lines of `text`, `size` units large in a welcome no wider than its reference width, that
    /// fade in with the welcome's words, wrapped to their width: centred below the picture, or
    /// left-aligned beside it once it has moved aside.
    private static UIForAnySwing<?, ?> fading(
        final Val<Theme> theme,
        final Val<String> text,
        final int size,
        final Function<Palette, Color> colour,
        final Val<Double> clock,
        final Val<Fit> fit,
        final Val<Double> aside
    ) {
        return
            box().withMinSize(0, 0)
            .withStyle(Themed.of(Viewable.of(Faded.class, text, clock, (words, at) -> Faded.of(words, at, fit.get(), aside.get())), theme), (themed, it) -> {
                var faded = themed.item();
                Palette p = themed.palette();
                return it.padding(2, 0, 2, 0)
                    .text(t ->
                        t.content(
                            StyledString.of(
                                f ->
                                    f.family(themed.fonts().FONT())
                                    .size((int) Math.round(size * faded.fit().larger()))
                                    .color(ViewPartsUtil.withAlpha(colour.apply(p), (int) Math.round(255 * faded.shown())))
                                    .horizontalAlignment(faded.fit().wide() ? UI.HorizontalAlignment.LEFT : UI.HorizontalAlignment.CENTER),
                                faded.words()
                            )
                        )
                        .placement(faded.fit().wide() ? UI.Placement.TOP_LEFT : UI.Placement.TOP)
                        .wrapLines(true)
                        .autoPreferredHeight(true)
                    );
            });
    }

    /// How the welcome fits its width: whether its words stand beside its picture, and how many
    /// times larger they are than in a welcome no wider than its reference width.
    private record Fit(boolean wide, double larger) {}

    private static UIForButton<JButton> doneButton(Val<Lang.SettingsPage> words, Genies app, Skin skin, Val<Boolean> shown) {
        return
            button(words.viewAsString(Lang.SettingsPage::DONE)).group(skin)
            .isVisibleIf(shown)
            .onClick(_ -> app.settingsDone());
    }

    private static UIForButton<JButton> firstGenieButton(Val<Lang.SettingsPage> words, Genies app, Skin skin, Val<Boolean> shown) {
        return
            button(words.viewAsString(it -> "+  " + it.YOUR_FIRST_GENIE())).group(skin)
            .withTooltip(words.viewAsString(Lang.SettingsPage::A_GENIE_WITH_A_SANDBOXED_DESKTOP_OF_ITS_OWN_THAT_WAKES_AT_ONCE))
            .isVisibleIf(shown)
            .onClick(_ -> app.newGenie());
    }

    /// Words of the welcome, how far they faded in, from 0 to 1, and how the welcome fits.
    private record Faded(String words, double shown, Fit fit) {

        /// `words` at `at` seconds of the welcome's play. Beside the picture, they also wait for
        /// it to have moved most of the way aside, however late the welcome grew wide.
        static Faded of(String words, double at, Fit fit, double aside) {
            double shown = fit.wide()
                ? Math.min((at - WORDS_BESIDE_FROM) / WORDS_BESIDE_TAKE, 2 * aside - 1)
                : (at - WORDS_FROM) / WORDS_TAKE;
            return new Faded(words, Math.max(0, Math.min(1, shown)), fit);
        }
    }

    /// Plays the welcome from its start, for as long as it is shown. Played again while it plays,
    /// it starts over on the same loop. Its picture moves aside, or back to the middle, as the
    /// welcome grows wide or narrow, at the same pace whenever it does.
    private static void play(
        final Var<Double> clock,
        final Var<WelcomeScene.Play> scene,
        final Val<Fit> fit,
        final Var<Double> aside,
        final Val<Boolean> welcome,
        final Val<Boolean> technical,
        final AtomicLong began,
        final AtomicBoolean playing
    ) {
        began.set(System.nanoTime());
        clock.set(0.0);
        aside.set(0.0);
        scene.set(WelcomeScene.Play.first(0));
        if (playing.getAndSet(true)) return;
        UI.animateFor(LifeTime.of(1, TimeUnit.SECONDS)).asLongAs(_ -> welcome.get() && !technical.get()).go(new Animation() {
            @Override public void run(AnimationStatus status) {
                double now = (System.nanoTime() - began.get()) / 1e9;
                double step = Math.max(0, now - clock.get()) / ASIDE_TAKES;
                aside.set(
                    fit.get().wide() && now >= ASIDE_FROM
                        ? Math.min(1, aside.get() + step)
                        : Math.max(0, aside.get() - step)
                );
                clock.set(now);
            }
            @Override public void finish(AnimationStatus status) { playing.set(false); }
        });
    }
}
