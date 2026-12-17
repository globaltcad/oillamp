package dev.gui.view;

import java.awt.geom.RoundRectangle2D;
import java.util.Locale;

import javax.swing.JPanel;

import dev.gui.Genies;
import dev.gui.model.GeniesState;
import dev.gui.model.Hardware;
import dev.gui.model.Lang;
import dev.gui.model.ModelFacts;
import dev.gui.model.OllamaSetup;
import dev.gui.model.Palette;
import dev.gui.model.Settings;

import sprouts.Tuple;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForPanel;
import swingtree.dialogs.ConfirmAnswer;
import swingtree.api.Layout;
import swingtree.layout.FlowCell;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;

import static swingtree.UI.*;

/// Where a model runs and how to reach it: the cells of a card of a form, which edit the
/// [Settings] they are given. The settings page adds them for the settings every genie shares,
/// and a genie's own model, for the settings of that genie alone.
///
/// There are two ways to a model. The simple one: Genies sets up Ollama on this computer, with a
/// model suggested for it. The advanced one: Eden AI, a model server elsewhere, or any model
/// server on this computer.
///
/// The cells are on the responsive grid of the card they are added to, a pair of halves side by
/// side once the card is wide enough, as the settings page's own comment says. Each half is a
/// grid of its own, as a pair of cells per setting, a label and its field.
final class ModelPart {

    private ModelPart() {}

    /// The reference width of the card the cells are added to, and of each of its halves.
    static final int CARD_REFERENCE = 760;
    static final int HALF_REFERENCE = 560;
    private static final FlowCell WHOLE = AUTO_SPAN(it ->
        it.verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12)
    );
    /// The card's two halves: one above the other, until the card is wider than it would like
    /// to be; then side by side, the first, which needs less room, taking 5 of the 12 columns
    /// on a card from FIRST_IN_FIVE_FROM wide, and 4 from FIRST_IN_FOUR_FROM. From there, the
    /// first is still wider than HALF_REFERENCE, so that both halves set their labels alike.
    private static final int FIRST_IN_FIVE_FROM = 1480;
    private static final int FIRST_IN_FOUR_FROM = 1820;
    private static final FlowCell FIRST_HALF = half(true);
    private static final FlowCell SECOND_HALF = half(false);

    private static FlowCell half(boolean first) {
        return AUTO_SPAN(it -> {
            int width = Math.round(UI.unscale(it.parentSize().widthOrElse(0)));
            int narrow = width >= FIRST_IN_FOUR_FROM ? 4 : width >= FIRST_IN_FIVE_FROM ? 5 : 6;
            return
                it.align(UI.VerticalAlignment.TOP)
                .verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(first ? narrow : 12 - narrow);
        });
    }

    /// The card's heading: its title and what it is for, with the switch between the simple way
    /// and the advanced way in the top right corner of a wide card, under the words in a narrow one.
    static final Layout SWITCH_BESIDE =
        Layout.mig(
            LayoutConstraint.of("fill, ins 0, gap 24 0"),
            LayoutConstraint.of("[grow][]"),
            LayoutConstraint.of("")
        )
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0, top"), MigAddConstraint.of("top, gaptop 4"));
    static final Layout SWITCH_UNDER =
        Layout.mig(
            LayoutConstraint.of("fill, wrap 1, ins 0, gap 0 12"),
            LayoutConstraint.of("[grow]"),
            LayoutConstraint.of("")
        )
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of(""));

    /// A label beside its field only while that half is about as wide as it would like to be:
    /// on a wider one, its cell grows with it while the word does not, and the label would
    /// stand far from its field, so it stands above it, as on a narrow one.
    private static final FlowCell LABEL = AUTO_SPAN(it ->
        it.align(UI.VerticalAlignment.TOP)
        .verySmall(12).small(12).medium(12).large(12).veryLarge(4).oversize(12)
    );
    private static final FlowCell FIELD = AUTO_SPAN(it ->
        it.verySmall(12).small(12).medium(12).large(12).veryLarge(8).oversize(12)
    );

    /// Adds the model's cells to `card`, in the order the form reads: the simple way's two
    /// halves, or the advanced way's two, a line across the card between them when they are one
    /// above the other.
    ///
    /// @param card     the card, a panel with the grid's flow layout
    /// @param state    the window's state, which keeps what the user sees of Ollama and of the services' models
    /// @param app      what the buttons ask of Genies
    /// @param settings the settings the cells edit
    /// @param advanced whether the advanced way is shown, rather than the simple one
    /// @param beside   whether the card's halves stand side by side
    /// @param shown    whether any of the cells are shown
    /// @param own      whether the settings are the selected genie's own, rather than the ones every genie shares
    static UIForPanel<JPanel> addTo(
        UIForPanel<JPanel> card,
        Var<GeniesState> state,
        Genies app,
        Var<Settings> settings,
        Val<Boolean> advanced,
        Val<Boolean> beside,
        Val<Boolean> shown,
        boolean own
    ) {
        Val<Theme> theme = Theme.of(state);
        Val<Palette> palette = Theme.paletteOf(state);
        Val<Lang.SettingsPage> words = Theme.langOf(state).viewAs(Lang.SettingsPage.class, Lang::SETTINGS_PAGE);
        // Lenses all the way down: settings → Eden AI → its key, and so on. Each field
        // edits one value of the one GeniesState, and nothing else.
        Var<Settings.Place> place = settings.zoomTo(Settings::place, Settings::withPlace);
        Var<Settings.EdenAi> edenAi = settings.zoomTo(Settings::edenAi, Settings::withEdenAi);
        Var<Settings.Elsewhere> elsewhere = settings.zoomTo(Settings::elsewhere, Settings::withElsewhere);
        Var<Settings.OnThisMachine> local = settings.zoomTo(Settings::local, Settings::withLocal);
        Var<Settings.KeySource> source = edenAi.zoomTo(Settings.EdenAi::keySource, Settings.EdenAi::withKeySource);
        Var<String> edenKey = edenAi.zoomTo(Settings.EdenAi::key, Settings.EdenAi::withKey);
        Var<String> remoteAddress = elsewhere.zoomTo(Settings.Elsewhere::address, Settings.Elsewhere::withAddress);
        Var<String> remoteKey = elsewhere.zoomTo(Settings.Elsewhere::key, Settings.Elsewhere::withKey);
        Var<String> localAddress = local.zoomTo(Settings.OnThisMachine::address, Settings.OnThisMachine::withAddress);
        // The model of whichever place is chosen, so one field serves all three.
        Var<String> model = settings.zoomTo(Settings::model, Settings::withModel);
        Var<OllamaSetup> ollama = state.zoomTo(GeniesState::ollama, GeniesState::withOllama);
        Var<String> wanted = ollama.zoomTo(OllamaSetup::wanted, OllamaSetup::withWanted);
        // Only what the service now named offered; after the place or address changed, nothing.
        Val<Tuple<String>> offered = Viewable.of(Tuple.classTyped(String.class), state, settings, (it, now) ->
            it.lookUps().of(now).models()
        );
        Val<String> lookUpNote = Viewable.of(String.class, state, settings, (it, now) ->
            it.lookUps().of(now).note(it.lang())
        );
        Val<Boolean> simple = Viewable.of(Boolean.class, advanced, shown, (way, on) -> on && !way);
        Val<Boolean> wide = Viewable.of(Boolean.class, advanced, shown, (way, on) -> on && way);
        Val<Boolean> isEdenAi = settings.viewAs(Boolean.class, it -> it.place() == Settings.Place.EDEN_AI);
        Val<Boolean> isElsewhere = settings.viewAs(Boolean.class, it -> it.place() == Settings.Place.ELSEWHERE);
        Val<Boolean> isLocal = settings.viewAs(Boolean.class, it -> it.place() == Settings.Place.THIS_MACHINE);
        Val<Boolean> busy = ollama.viewAs(Boolean.class, it -> it.step().isBusy());
        Val<Boolean> inUse = Viewable.of(Boolean.class, ollama, settings, OllamaSetup::inUse);
        boolean found = state.get().environmentKey().isPresent();
        return
            card
        // ── the simple way: Ollama, set up by Genies ──
        // What this computer has in one half, the model and setting it up in the other.
        .add(FIRST_HALF,
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 12)
            .withMinSize(0, 0).withPrefSize(HALF_REFERENCE, 0).isVisibleIf(simple)
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::THIS_COMPUTER)))
            .add(FIELD,
                ViewPartsUtil.wrapped(
                    theme,
                    state.viewAsString(it ->
                        it.ollama().step() == OllamaSetup.Step.LOOKING
                            ? it.lang().SETTINGS_PAGE().GENIES_IS_LOOKING_WHAT_THIS_COMPUTER_HAS()
                            : it.ollama().found().hardware().words(it.lang())
                    ),
                    Palette::TEXT,
                    Val.of(true)
                )
            )
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::OLLAMA)))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 6, hidemode 3")
                .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, state.viewAsString(it -> it.ollama().words(it.lang())), Palette::TEXT, Val.of(true)))
                // A newer Ollama: Genies updates the one it installed, and says so of any other.
                .add(
                    button(Viewable.of(String.class, ollama, words, (it, page) -> page.UPDATE_OLLAMA_TO(it.library().newest()))).group(Skin.QUIET_BUTTON)
                    .isVisibleIf(ollama.viewAs(Boolean.class, OllamaSetup::canUpdate))
                    .onClick(_ -> updateOllama(state, app))
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.note(
                        theme,
                        Viewable.of(String.class, ollama, words, (it, page) -> page.OLLAMA_IS_OUT_UPDATE_IT_THE_WAY_YOU_INSTALLED_IT(it.library().newest())),
                        ollama.viewAs(Boolean.class, it -> it.newerOllama().isPresent() && !it.found().ours())
                    )
                )
            )
        )
        .add(SECOND_HALF,
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 12)
            .withMinSize(0, 0).withPrefSize(HALF_REFERENCE, 0).isVisibleIf(simple)
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::MODEL)))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 4, hidemode 3")
                .add("growx, wmin 0",
                    box("fill, ins 0, gap 8", "[grow][]")
                    .add("growx, wmin 0",
                        ModelPicker.of(
                            theme,
                            wanted,
                            ollama.viewAs(Tuple.classTyped(String.class), OllamaSetup::offered),
                            ollama.viewAs(Tuple.classTyped(String.class), it -> it.variantsOf(it.wanted())),
                            ollama,
                            name -> ollamaRow(state.get(), name),
                            typed -> { if (typed.contains(":")) app.lookUpVariants(typed); },
                            names -> names.forEach(app::learnAbout),
                            words.viewAsString(Lang.SettingsPage::TYPE_A_COLON_AFTER_A_MODEL_FOR_ALL_OF_ITS_QUANTISATIONS),
                            words.viewAsString(Lang.SettingsPage::NO_MODEL_MATCHES_GENIES_TAKES_WHAT_YOU_TYPED),
                            words.viewAs(Tuple.classTyped(ModelPicker.Column.class), page -> Tuple.of(ModelPicker.Column.class,
                                new ModelPicker.Column(page.MODEL(), 0),
                                new ModelPicker.Column(page.PARAMETERS(), 60),
                                new ModelPicker.Column(page.DOWNLOAD(), 50),
                                new ModelPicker.Column(page.RUNS_HERE(), 58)
                            )),
                            busy.viewAs(Boolean.class, it -> !it)
                        )
                    )
                    .add(
                        button(words.viewAsString(Lang.SettingsPage::LOOK_FOR_NEW_MODELS)).group(Skin.QUIET_BUTTON)
                        .withTooltip(words.viewAsString(Lang.SettingsPage::ASK_OLLAMA_COM_FOR_ITS_NEWEST_MODELS_AND_WHETHER_A_NEWER_OLLAMA_IS_OUT))
                        .isEnabledIf(ollama.viewAs(Boolean.class, it -> !it.library().asking()))
                        .onClick(_ -> app.lookForNewModels())
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        state.viewAsString(it -> it.ollama().found().hardware().words(it.ollama().facts(it.ollama().wanted()), it.lang())),
                        Palette::TEXT,
                        ollama.viewAs(Boolean.class, it -> it.step() != OllamaSetup.Step.LOOKING && !it.wanted().isBlank())
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.note(
                        theme,
                        words.viewAsString(Lang.SettingsPage::GENIES_SUGGESTS_THE_BEST_MODEL_THIS_COMPUTER_RUNS_WELL),
                        Val.of(true)
                    )
                )
            )
            .add(LABEL, label(""))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 6, hidemode 3")
                .add(
                    button(state.viewAsString(it -> it.ollama().todo(it.lang()))).group(Skin.FLAME_BUTTON)
                    .isVisibleIf(Viewable.of(Boolean.class, state, settings, (it, now) ->
                        !it.ollama().step().isBusy() &&
                        it.ollama().step() != OllamaSetup.Step.LOOKING &&
                        !it.ollama().inUse(now) &&
                        !it.ollama().wanted().isBlank()
                    ))
                    .onClick(_ -> { if (own) app.setUpOllama(state.get().selected()); else app.setUpOllama(); })
                )
                .add("growx, wmin 0",
                    label(Viewable.of(String.class, state, words, (it, page) -> "✓  " + (own
                        ? page.lang().MODEL_PART().IT_USES(it.genie().name(), it.ollama().wanted().strip())
                        : page.YOUR_GENIES_USE(it.ollama().wanted().strip()))))
                    .group(Skin.FINE)
                    .isVisibleIf(Viewable.of(Boolean.class, inUse, busy, (yes, working) -> yes && !working))
                )
                .add("growx, wmin 0",
                    box("fill, ins 0, gap 10", "[grow][]").isVisibleIf(busy)
                    .add("growx, wmin 60, h 6!", progress(theme, ollama.viewAs(Double.class, OllamaSetup::progress)))
                    .add(
                        button(words.viewAsString(Lang.SettingsPage::STOP)).group(Skin.QUIET_BUTTON)
                        .withTooltip(words.viewAsString(Lang.SettingsPage::STOP_SETTING_UP_A_MODELS_DOWNLOAD_GOES_ON_THE_NEXT_TIME))
                        .onClick(_ -> app.stopSettingUp())
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        Viewable.of(String.class, ollama, words, (it, page) -> it.says().map(says -> says.words(page.lang())).orElse("")),
                        Palette::SUBTEXT,
                        ollama.viewAs(Boolean.class, it -> it.step() != OllamaSetup.Step.FAILED && !it.says().isEmpty())
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        Viewable.of(String.class, ollama, words, (it, page) -> it.says().map(says -> says.words(page.lang())).orElse("")),
                        Palette::TROUBLE,
                        ollama.viewAs(Boolean.class, it -> it.step() == OllamaSetup.Step.FAILED)
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        Viewable.of(String.class, settings, words, (it, page) -> switch (it.place()) {
                            case EDEN_AI -> page.UNTIL_THEN_YOUR_GENIES_USE_EDEN_AI();
                            case ELSEWHERE -> page.UNTIL_THEN_YOUR_GENIES_USE_THE_MODEL_SERVER_AT(it.elsewhere().address().strip());
                            case THIS_MACHINE -> page.UNTIL_THEN_YOUR_GENIES_USE_THE_MODEL_SERVER_AT(it.local().address().strip());
                        }),
                        Palette::SUBTEXT,
                        Viewable.of(Boolean.class, state, settings, (it, now) -> !own && !now.usesOllama() && now.problem(it.environmentKey(), it.lang().SETTINGS_PAGE()).isEmpty())
                    )
                )
            )
        )

        // ── the advanced way: where the model runs in one half, how to reach it in the other ──
        .add(FIRST_HALF,
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 12)
            .withMinSize(0, 0).withPrefSize(HALF_REFERENCE, 0).isVisibleIf(wide)
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::THE_MODEL_RUNS)))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 6")
                .add("wmin 0", radioButton("", Settings.Place.EDEN_AI, place).withText(words.viewAsString(Lang.SettingsPage::AT_EDEN_AI)))
                .add("growx, wmin 0, gapleft 24",
                    ViewPartsUtil.note(theme, words.viewAsString(Lang.SettingsPage::IN_THE_EU_WITH_YOUR_EDEN_AI_KEY), Val.of(true))
                )
                .add("wmin 0", radioButton("", Settings.Place.ELSEWHERE, place).withText(words.viewAsString(Lang.SettingsPage::ON_A_SERVER_ELSEWHERE)))
                .add("growx, wmin 0, gapleft 24",
                    ViewPartsUtil.note(theme, words.viewAsString(Lang.SettingsPage::A_MODEL_SERVER_OF_YOUR_OWN_ON_ANOTHER_MACHINE), Val.of(true))
                )
                .add("wmin 0", radioButton("", Settings.Place.THIS_MACHINE, place).withText(words.viewAsString(Lang.SettingsPage::ON_THIS_COMPUTER)))
                .add("growx, wmin 0, gapleft 24",
                    ViewPartsUtil.note(theme, words.viewAsString(Lang.SettingsPage::A_MODEL_SERVER_SUCH_AS_OLLAMA_LM_STUDIO_OR_LLAMA_CPP), Val.of(true))
                )
            )
        )

        // One half above the other, a line across the card between them: below it are
        // the settings of the place chosen above.
        .add(WHOLE,
            box()
            .isVisibleIf(Viewable.of(Boolean.class, wide, beside, (way, side) -> way && !side))
            .withStyle(palette, (p, it) -> it.borderAt(UI.Edge.TOP, 1, p.BORDER()))
        )
        .add(SECOND_HALF,
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 12)
            .withMinSize(0, 0).withPrefSize(HALF_REFERENCE, 0).isVisibleIf(wide)
            // ── Eden AI ──
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::KEY)).isVisibleIf(isEdenAi))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 6").isVisibleIf(isEdenAi)
                .add("wmin 0",
                    radioButton("", Settings.KeySource.ENVIRONMENT, source)
                    .withText(words.viewAsString(it -> it.USE(Settings.KEY_VARIABLE)))
                )
                .add("growx, wmin 0, gapleft 24",
                    ViewPartsUtil.note(
                        theme,
                        words.viewAsString(it -> found ? it.FOUND_WHERE_GENIES_WAS_STARTED() : it.NOT_SET_WHERE_GENIES_WAS_STARTED()),
                        Val.of(true)
                    )
                )
                .add("wmin 0", radioButton("", Settings.KeySource.ENTERED, source).withText(words.viewAsString(Lang.SettingsPage::USE_THIS_KEY)))
                .add("growx, wmin 0",
                    passwordField(edenKey).group(Skin.INPUT)
                    .isEnabledIf(source.viewAs(Boolean.class, it -> it == Settings.KeySource.ENTERED))
                )
                .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.SettingsPage::THE_KEY_STAYS_ON_THIS_COMPUTER_GENIES_NEVER_SEE_IT), Val.of(true)))
            )

            // ── a model server elsewhere ──
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::ADDRESS)).isVisibleIf(isElsewhere))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 4").isVisibleIf(isElsewhere)
                .add("growx, wmin 0", textField(remoteAddress).group(Skin.INPUT))
                .add("growx, wmin 0",
                    ViewPartsUtil.note(
                        theme,
                        words.viewAsString(Lang.SettingsPage::WHERE_THE_SERVERS_API_IS_IT_MUST_BE_HTTPS),
                        Val.of(true)
                    )
                )
            )
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::KEY)).isVisibleIf(isElsewhere))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 4").isVisibleIf(isElsewhere)
                .add("growx, wmin 0", passwordField(remoteKey).group(Skin.INPUT))
                .add("growx, wmin 0",
                    ViewPartsUtil.note(
                        theme,
                        words.viewAsString(it ->
                            it.LEAVE_IT_EMPTY_IF_THE_SERVER_ASKS_FOR_NONE() + " " + it.THE_KEY_STAYS_ON_THIS_COMPUTER_GENIES_NEVER_SEE_IT()
                        ),
                        Val.of(true)
                    )
                )
            )

            // ── a model server on this computer ──
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::ADDRESS)).isVisibleIf(isLocal))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 4").isVisibleIf(isLocal)
                .add("growx, wmin 0", textField(localAddress).group(Skin.INPUT))
                .add("growx, wmin 0",
                    ViewPartsUtil.note(
                        theme,
                        words.viewAsString(Lang.SettingsPage::WHERE_THE_SERVERS_API_IS_ON_THIS_COMPUTER_NO_KEY_IS_NEEDED),
                        Val.of(true)
                    )
                )
            )

            // ── the model, wherever it runs ──
            .add(LABEL, label(words.viewAsString(Lang.SettingsPage::MODEL)))
            .add(FIELD,
                box("fill, wrap 1, ins 0, gap 4, hidemode 3")
                .add("growx, wmin 0",
                    box("fill, ins 0, gap 8", "[grow][]")
                    .add("growx, wmin 0",
                        ModelPicker.of(
                            theme, model, offered, Val.of(Tuple.of(String.class)), offered, ModelPicker.Row::of, _ -> {}, _ -> {},
                            Val.of(""), words.viewAsString(Lang.SettingsPage::NO_MODEL_MATCHES_GENIES_TAKES_WHAT_YOU_TYPED),
                            Val.of(Tuple.of(ModelPicker.Column.class)), Val.of(true)
                        )
                    )
                    .add(
                        button(words.viewAsString(Lang.SettingsPage::LOOK_UP)).group(Skin.QUIET_BUTTON)
                        .withTooltip(words.viewAsString(Lang.SettingsPage::ASK_THE_SERVICE_WHICH_MODELS_IT_OFFERS))
                        .onClick(_ -> app.lookUpModels(settings.get()))
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(
                        theme,
                        lookUpNote,
                        Palette::SUBTEXT,
                        lookUpNote.viewAs(Boolean.class, it -> !it.isEmpty())
                    )
                )
            )
        );
    }

    /// Updates Ollama, once the user confirmed it, if genies that are awake use it: updating
    /// stops it, which breaks off what they are writing.
    private static void updateOllama(Var<GeniesState> state, Genies app) {
        if (state.get().updatingOllamaInterrupts()) {
            Lang.SettingsPage page = state.get().lang().SETTINGS_PAGE();
            ConfirmAnswer answer =
                UI.confirmation(page.GENIES_THAT_ARE_AWAKE_USE_OLLAMA_UPDATING_STOPS_IT())
                .titled(page.UPDATE_OLLAMA())
                .yesOption(page.UPDATE()).noOption(page.NOT_NOW()).cancelOption("")
                .show();
            if (answer != ConfirmAnswer.YES) return;
        }
        app.updateOllama();
    }

    /// What the suggestion of the Ollama model `model` says: whether it is downloaded, and, in
    /// its columns, how many parameters it has and how many of them are active, what it
    /// downloads, and how well it runs here, in the colour of how well.
    private static ModelPicker.Row ollamaRow(GeniesState state, String model) {
        OllamaSetup ollama = state.ollama();
        Lang.SettingsPage words = state.lang().SETTINGS_PAGE();
        ModelFacts facts = ollama.facts(model);
        Hardware.Fit fit = ollama.found().hardware().fit(facts);
        String parameters = facts.billions() <= 0 ? ""
            : facts.active() > 0 && facts.active() < facts.billions() * 0.6 ? billions(facts.billions()) + " / " + billions(facts.active())
            : billions(facts.billions());
        ModelPicker.Tone tone = switch (fit.runs()) {
            case UNKNOWN -> ModelPicker.Tone.PLAIN;
            case TOO_LARGE -> ModelPicker.Tone.TROUBLE;
            case ON_GRAPHICS -> ModelPicker.Tone.GOOD;
            case PARTLY_ON_GRAPHICS, ON_PROCESSOR -> fit.pace() ? ModelPicker.Tone.PLAIN : ModelPicker.Tone.SLOW;
        };
        String runs = switch (fit.runs()) {
            case UNKNOWN -> "?";
            case TOO_LARGE -> words.TOO_LARGE();
            case ON_GRAPHICS -> words.QUICK();
            case PARTLY_ON_GRAPHICS, ON_PROCESSOR -> fit.pace() ? words.FAIR_PACE() : words.SLOW();
        };
        return new ModelPicker.Row(
            model,
            ollama.found().has(model) ? words.DOWNLOADED() : "",
            Tuple.of(ModelPicker.Cell.class,
                new ModelPicker.Cell(parameters, ModelPicker.Tone.PLAIN),
                new ModelPicker.Cell(fit.size() > 0 ? gigabytes(fit.size()) : "", ModelPicker.Tone.PLAIN),
                new ModelPicker.Cell(runs, tone)
            )
        );
    }

    /// "8.2B", or "30B" from ten on.
    private static String billions(double amount) {
        return (amount < 10 ? String.format(Locale.ROOT, "%.1f", amount) : String.valueOf(Math.round(amount))) + "B";
    }

    /// "5.2 GB", or "19 GB" from ten on.
    private static String gigabytes(double amount) {
        return (amount < 10 ? String.format(Locale.ROOT, "%.1f", amount) : String.valueOf(Math.round(amount))) + " GB";
    }

    /// A bar that fills from the left as `done` goes from 0 to 1.
    private static UIForAnySwing<?, ?> progress(Val<Theme> theme, Val<Double> done) {
        return
            box().withMinSize(0, 6)
            .withStyle(Themed.of(done, theme), (themed, it) -> {
                var part = themed.item();
                Palette p = themed.palette();
                int length = it.componentWidth();
                int thickness = it.componentHeight();
                return
                    it.backgroundColor(p.RAISED()).borderRadius(3)
                    .painter(UI.Layer.CONTENT, g -> {
                        g.setColor(p.FLAME());
                        float filled = (float) (length * Math.max(0, Math.min(1, part)));
                        g.fill(new RoundRectangle2D.Float(0, 0, filled, thickness, thickness, thickness));
                    });
            });
    }
}
