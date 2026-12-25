package dev.gui.view;

import java.util.Optional;

import javax.swing.JPanel;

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
import swingtree.UIForBox;
import swingtree.UIForPanel;
import swingtree.api.Layout;
import swingtree.components.JBox;
import swingtree.layout.FlowCell;

import static swingtree.UI.*;

/// The model part of a genie's access page: whether the genie answers with the model every genie
/// shares, the app default, or with one of its own, and, for its own, where it runs and how to
/// reach it, as the settings page sets it for every genie, by [ModelPart].
///
/// <pre>
///  which model it answers with: the one all your genies share, or one of its own
///
///  [App default | Own model]
///  what the chosen part means; for the app default, which model it is, read only
///
///  ┌ own model ──────────────────────────────────────────────────────┐   only with Own model
///  │ the title, and what it is for, and the way to the advanced way   │
///  │ the model's cells, as the settings page has them                │
///  │ whether it can reach its model                                  │
///  └─────────────────────────────────────────────────────────────────┘
/// </pre>
///
/// Genies keeps the choice and the settings with the genie, not in its lamp's `oillamp.toml`, and
/// applies them as the user leaves the part; there is nothing to save, and it can be changed
/// while the genie is awake. A lamp from elsewhere has no part: its own configuration names its
/// model.
final class OwnModelPart {

    private static final FlowCell WHOLE = AUTO_SPAN(it ->
        it.verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12)
    );

    /// What the page takes of the width of the window besides the card: its own padding, the
    /// gaps of its grid and the scroll bar. The card is wide enough for its halves side by side
    /// once what is left is wider than its reference width.
    private static final int PAGE_MARGINS = 80;

    private final Var<GeniesState> state;
    private final Genies app;
    private final Val<Theme> theme;
    private final Val<Lang.ModelPart> words;
    private final Val<Lang.SettingsPage> settingsWords;

    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    /// The settings of the selected genie's own model, or the shared ones while it has none. Writing
    /// them gives the genie no model of its own: that is the user's choice, [#choose].
    private final Var<Settings> own;
    private final Var<Boolean> advanced;
    private final Val<Boolean> isOwn;
    private final Val<Boolean> beside;
    private final Val<String> genieName;

    OwnModelPart(HostAccessPage page) {
        state = page.state;
        app = page.app;
        theme = page.theme;
        words = Theme.langOf(state).viewAs(Lang.ModelPart.class, Lang::MODEL_PART);
        settingsWords = Theme.langOf(state).viewAs(Lang.SettingsPage.class, Lang::SETTINGS_PAGE);
        own = state.zoomTo(
            it -> it.settingsFor(it.selected()),
            (it, settings) -> it.genie().ownModel().isPresent() ? it.withOwnModel(it.selected(), Optional.of(settings)) : it
        );
        advanced = state.zoomTo(GeniesState::advanced, GeniesState::withAdvanced);
        isOwn = state.viewAs(Boolean.class, it -> it.genie().ownModel().isPresent());
        beside = state.viewAs(Boolean.class, it -> Headroom.pageWidth(it) - PAGE_MARGINS > ModelPart.CARD_REFERENCE);
        genieName = page.genieName;
    }

    /// The user chose the model of the selected genie: its own, which starts as a copy of the
    /// shared one, or the app default.
    private void choose(boolean ownModel) {
        state.update(From.VIEW, it -> ownModel ? it.givingAnOwnModel(it.selected()) : it.withOwnModel(it.selected(), Optional.empty()));
    }

    /// What the part is for, in plain words.
    UIForAnySwing<?, ?> whatItIs() {
        return ViewPartsUtil.note(theme, Viewable.of(String.class, words, genieName, Lang.ModelPart::WHICH_MODEL_ANSWERS_WITH), Val.of(true));
    }

    /// The switch between the app default and the genie's own model, and what the chosen one means.
    UIForBox<JBox> choice() {
        Val<String> appDefault = Viewable.of(String.class, state, words, (it, page) -> appDefaultWords(it, page));
        Val<String> ownModel = Viewable.of(String.class, words, genieName, Lang.ModelPart::ONLY_ANSWERS_WITH_THIS_MODEL);
        return
            box("fillx, wrap 1, ins 0, gap 8", "[grow]")
            .add("left",
                ViewPartsUtil.eitherOr(
                    theme, words.viewAsString(Lang.ModelPart::APP_DEFAULT), words.viewAsString(Lang.ModelPart::OWN_MODEL),
                    isOwn, Val.of(true), this::choose
                )
            )
            .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, appDefault, Palette::TEXT, isOwn.viewAs(Boolean.class, it -> !it)))
            .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, ownModel, Palette::SUBTEXT, isOwn));
    }

    /// Which model the app default is, as the settings every genie share say, for the selected genie.
    private static String appDefaultWords(GeniesState state, Lang.ModelPart page) {
        Settings shared = state.settings();
        String name = state.genie().name();
        String model = shared.model().strip();
        if (model.isEmpty()) return page.THE_APP_DEFAULT_NAMES_NO_MODEL_YET(name);
        String where = switch (shared.place()) {
            case EDEN_AI -> page.AT_EDEN_AI();
            case ELSEWHERE -> page.ON_THE_SERVER_AT(shared.elsewhere().address().strip());
            case THIS_MACHINE -> page.ON_THIS_COMPUTER_AT(shared.local().address().strip());
        };
        return page.THE_APP_DEFAULT_IS(name, model, where);
    }

    /// The card of the genie's own model, added to `page`, and shown while `shown` holds and the
    /// genie has one: the settings page's way to a model, for it alone.
    UIForPanel<JPanel> card(UIForPanel<JPanel> page, Val<Boolean> shown) {
        Val<Boolean> cardShown = Viewable.of(Boolean.class, shown, isOwn, (a, b) -> a && b);
        Val<String> problem = state.viewAsString(it -> it.settingsProblem(it.selected()).orElse(""));
        Val<Boolean> hasProblem = state.viewAs(Boolean.class, it -> it.advanced() && it.settingsProblem(it.selected()).isPresent());
        Val<Boolean> fine = state.viewAs(Boolean.class, it -> it.advanced() && it.settingsProblem(it.selected()).isEmpty());
        Val<Boolean> simple = advanced.viewAs(Boolean.class, it -> !it);
        UIForPanel<JPanel> card =
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 14, 12).group(Skin.CARD)
            .withMinSize(0, 0).withPrefSize(ModelPart.CARD_REFERENCE, 0)
            .isVisibleIf(cardShown)
            .add(WHOLE,
                box(beside.viewAs(Layout.class, it -> it ? ModelPart.SWITCH_BESIDE : ModelPart.SWITCH_UNDER))
                .add(
                    box("fill, wrap 1, ins 0, gap 12")
                    .add("growx, wmin 0", label(words.viewAsString(Lang.ModelPart::OWN_MODEL)).group(Skin.EMPTY_TITLE))
                    .add("growx, wmin 0",
                        ViewPartsUtil.wrapped(
                            theme,
                            state.viewAsString(it -> it.advanced()
                                ? it.lang().MODEL_PART().WHERE_ITS_MODEL_RUNS_AND_HOW_IT_REACHES_IT(it.genie().name())
                                : it.lang().MODEL_PART().GENIES_SETS_UP_A_MODEL_ON_THIS_COMPUTER_FOR_IT(it.genie().name())
                            ),
                            Palette::SUBTEXT,
                            Val.of(true)
                        )
                    )
                )
                .add(
                    box("ins 0, hidemode 3")
                    .add(
                        ViewPartsUtil.link(theme, settingsWords.viewAsString(it -> it.ADVANCED_EDEN_AI_OR_A_MODEL_SERVER_OF_YOUR_OWN() + "  ›")).isVisibleIf(simple)
                        .withTooltip(settingsWords.viewAsString(Lang.SettingsPage::FOR_A_MODEL_ELSEWHERE_OR_A_MODEL_SERVER_OTHER_THAN_OLLAMA))
                        .onClick(_ -> advanced.set(From.VIEW, true))
                    )
                    .add(
                        ViewPartsUtil.link(theme, settingsWords.viewAsString(it -> "‹  " + it.BACK_TO_THE_SIMPLE_WAY_OLLAMA_SET_UP_BY_GENIES())).isVisibleIf(advanced)
                        .onClick(_ -> advanced.set(From.VIEW, false))
                    )
                )
            );
        card = ModelPart.addTo(card, state, app, own, advanced, beside, cardShown, true);
        card =
            card
            .add(WHOLE, ViewPartsUtil.wrapped(theme, problem, Palette::TROUBLE, hasProblem))
            .add(WHOLE,
                label(Viewable.of(String.class, words, genieName, (it, name) -> "✓  " + it.IT_CAN_REACH_ITS_MODEL(name))).group(Skin.FINE)
                .isVisibleIf(fine)
            );
        return page.add(WHOLE, card);
    }
}
