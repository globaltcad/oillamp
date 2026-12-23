package dev.gui.view;

import java.awt.Color;
import java.util.List;
import javax.swing.JPanel;
import dev.gui.model.HostAccess;
import dev.gui.model.Lang;
import dev.gui.model.Palette;
import sprouts.From;
import sprouts.Tuple;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.UIForButton;
import swingtree.UIForPanel;
import swingtree.api.Layout;
import swingtree.components.JBox;
import swingtree.layout.FlowCell;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;
import static swingtree.UI.*;

/// Where a genie's sandbox may connect to, on the Web part of its access page: the `[network]`
/// table of its lamp's file.
///
/// <pre>
///  INTERNET ACCESS
///  [Allowed | Shut off]
///  what the choice means, and under Shut off, what still works
///
///  RULES, CHECKED FROM THE TOP
///  first match wins; allowing exceptions above refusing rules
///  ┌──────────────────────────────────────────────────────────────┐
///  │ 1  Eden AI only through its EU endpoint            Refuse ↑ ↓ │   a closed rule: one row
///  │    api.edenai.run                                            │
///  │ 2  RULE 2 [label…………………] [Allow|Refuse]       ↑ ↓ × Done    │   the open one: its editor
///  │    [hosts      ] [networks   ] [ports      ]                 │   (three columns from
///  │ 3  …                                                         │    LISTS_SIDE_BY_SIDE_FROM)
///  │                                               New rule       │
///  └──────────────────────────────────────────────────────────────┘
///
///  FORWARDS
///  what they are, and that the rules do not apply to them
///  [llm   9000 → llm.corp.example.com:8000                   ×]
///  [Name] [Port] [Target]                                    Add
/// </pre>
///
/// The network log's two switches come last on the page, after the web servers: see
/// [#log()]. On a wide page, the parts stand in two columns, and the widths below are a
/// column's, not the page's: see [HostAccessPage#COLUMNS_FROM].
///
/// One rule is open at a time. Its editor is a part of its own, between the rows of the rules
/// above it and those below, not one of the rows: the rows are made anew as the rules change,
/// and a text being typed in would lose the keyboard with them. The editor's fields hold the
/// open rule as the draft has it, and write each change the user makes into it.
final class NetworkPart {

    private static final FlowCell WHOLE = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12));
    private static final FlowCell NAME = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(4).large(4).veryLarge(4).oversize(4));
    private static final FlowCell PORT = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(2).large(2).veryLarge(2).oversize(2));
    private static final FlowCell TARGET = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(6).large(6).veryLarge(6).oversize(6));

    /// From this width up, the switch of the internet access stands in a row: its two parts are
    /// short, and fit beside each other on the narrowest page in every language.
    private static final int INTERNET_IN_A_ROW_FROM = 300;
    /// From this width up, the three lists of the open rule stand side by side, each at least
    /// as wide as its hint in the widest language; on a narrower page, one under the other.
    private static final int LISTS_SIDE_BY_SIDE_FROM = 900;
    /// From this width up, the head of the open rule is one row: its number, its name, the
    /// switch and the buttons. On a narrower page, the name takes a row of its own under them,
    /// and on a page narrower than RULE_HEAD_IN_TWO_ROWS_FROM, where the switch and the buttons
    /// would not fit beside each other in German, the buttons take one more, at the bottom.
    private static final int RULE_HEAD_IN_ONE_ROW_FROM = 760;
    private static final int RULE_HEAD_IN_TWO_ROWS_FROM = 520;
    /// From this width up, a log switch stands before what it does, rather than under it.
    private static final int LOG_SWITCH_BESIDE_FROM = 560;
    private static final int LIST_HEIGHT = 96;
    private static final int ADDING_FULL_WIDTH = 900;

    private static final Layout LISTS_SIDE_BY_SIDE = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 12 8, hidemode 3"), LayoutConstraint.of("[grow, fill, sg list][grow, fill, sg list][grow, fill, sg list]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("wmin 0"), MigAddConstraint.of("wmin 0"), MigAddConstraint.of("wmin 0"), MigAddConstraint.of("newline, span 3, growx, wmin 0"));
    private static final Layout LISTS_ONE_UNDER_THE_OTHER = Layout.mig(
        LayoutConstraint.of("fillx, wrap 1, ins 0, gap 8, hidemode 3"), LayoutConstraint.of("[grow, fill]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("wmin 0"), MigAddConstraint.of("wmin 0"), MigAddConstraint.of("wmin 0"), MigAddConstraint.of("growx, wmin 0"));

    /// The head of the open rule: its number, its name, the switch and the buttons.
    private static final Layout CLOSED_WIDE = closedRuleLayout("cell 0 0", "cell 1 0", "cell 2 0", "cell 3 0", "cell 4 0");
    private static final Layout CLOSED_NARROW = closedRuleLayout("cell 0 0", "cell 1 0, span 4", "cell 1 1", "cell 3 1", "cell 4 1");

    private static Layout closedRuleLayout(String number, String details, String action, String edit, String move) {
        return Layout.mig(LayoutConstraint.of("fillx, ins 6 12 6 8, gap 8 3, hidemode 3"),
            LayoutConstraint.of("[][grow][][][]"), LayoutConstraint.of("")).withChildConstraints(
                MigAddConstraint.of(number + ", top"), MigAddConstraint.of(details + ", growx, wmin 0, top"),
                MigAddConstraint.of(action + ", left"), MigAddConstraint.of(edit), MigAddConstraint.of(move));
    }

    private static final Layout HEAD_IN_ONE_ROW = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 10, hidemode 3"), LayoutConstraint.of("[][grow, fill][][]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("aligny center"), MigAddConstraint.of("wmin 0, aligny center"), MigAddConstraint.of("aligny center"), MigAddConstraint.of("aligny center"));
    private static final Layout HEAD_IN_TWO_ROWS = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 10 8, hidemode 3"), LayoutConstraint.of("[][grow][]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("cell 0 0, aligny center"), MigAddConstraint.of("cell 0 1, span 3, growx, wmin 0"), MigAddConstraint.of("cell 1 0, aligny center"), MigAddConstraint.of("cell 2 0, right, aligny center"));
    private static final Layout HEAD_IN_THREE_ROWS = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 10 8, hidemode 3"), LayoutConstraint.of("[][grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("cell 0 0, aligny center"), MigAddConstraint.of("cell 0 1, span 2, growx, wmin 0"), MigAddConstraint.of("cell 1 0, aligny center"), MigAddConstraint.of("cell 0 2, span 2, right, aligny center"));

    private static final Layout LOG_SWITCH_BESIDE = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 12"), LayoutConstraint.of("[][grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("cell 1 0, growx, wmin 0, aligny center"), MigAddConstraint.of("cell 0 0, aligny center"));
    private static final Layout LOG_SWITCH_UNDER = Layout.mig(
        LayoutConstraint.of("fillx, wrap 1, ins 0, gap 6"), LayoutConstraint.of("[grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of(""));

    private final HostAccessPage page;
    private final Val<Theme> theme;
    private final Val<Lang.HostAccessPage> words;
    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    private final Var<HostAccess.Network> network;
    private final Var<HostAccess.Decision> byDefault;
    private final Var<Boolean> logAllowed;
    private final Var<Boolean> consoleDenied;
    /// The rule open in the editor, counted from 0 at the top; -1 while none is.
    private final Var<Integer> open = Var.of(-1);
    /// The open rule as its editor shows it.
    private final Var<String> label = Var.of("");
    private final Var<HostAccess.Decision> action = Var.of(HostAccess.Decision.ALLOW);
    private final Var<String> hosts = Var.of("");
    private final Var<String> cidrs = Var.of("");
    private final Var<String> ports = Var.of("");
    /// The rows of the rules above the open one, and of those below it; all are above while
    /// none is open.
    private final Val<Tuple<RuleRow>> above;
    private final Val<Tuple<RuleRow>> below;
    /// The forward the user types to add it, before they add it.
    private final Var<String> newName = Var.of("");
    private final Var<String> newPort = Var.of("");
    private final Var<String> newTarget = Var.of("");

    NetworkPart(HostAccessPage page) {
        this.page = page;
        theme = page.theme;
        words = page.pageWords;
        network = page.draft.zoomTo(HostAccess.Rules::network, HostAccess.Rules::withNetwork);
        byDefault = network.zoomTo(HostAccess.Network::byDefault, HostAccess.Network::withByDefault);
        logAllowed = network.zoomTo(HostAccess.Network::logAllowed, HostAccess.Network::withLogAllowed);
        consoleDenied = network.zoomTo(HostAccess.Network::consoleDenied, HostAccess.Network::withConsoleDenied);
        Val<Rows> rows = Viewable.of(Rows.class, network, open, (it, at) -> new Rows(it.rules(), at));
        above = rows.viewAs(Tuple.classTyped(RuleRow.class), it -> it.rows(0, it.open() < 0 ? it.rules().size() : it.open()));
        below = rows.viewAs(Tuple.classTyped(RuleRow.class), it -> it.rows(it.open() < 0 ? it.rules().size() : it.open() + 1, it.rules().size()));
        // The editor follows the draft, which the user changes through it, and which Undo
        // changes, a save, or another genie changes under it.
        Viewable.cast(network).onChange(From.ALL, _ -> showOpen());
        Viewable.cast(open).onChange(From.ALL, _ -> showOpen());
        Viewable.cast(label).onChange(From.VIEW, _ -> change(rule -> rule.withLabel(label.get())));
        Viewable.cast(action).onChange(From.VIEW, _ -> change(rule -> rule.withAction(action.get())));
        Viewable.cast(hosts).onChange(From.VIEW, _ -> change(rule -> rule.withHosts(hosts.get())));
        Viewable.cast(cidrs).onChange(From.VIEW, _ -> change(rule -> rule.withCidrs(cidrs.get())));
        Viewable.cast(ports).onChange(From.VIEW, _ -> change(rule -> rule.withPorts(ports.get())));
    }

    /// The rules the page shows, and which of them is open.
    private record Rows(Tuple<HostAccess.Rule> rules, int open) {
        Rows { if (open >= rules.size()) open = -1; }

        Tuple<RuleRow> rows(int from, int to) {
            Tuple<RuleRow> rows = Tuple.of(RuleRow.class);
            for (int i = from; i < to; i++) rows = rows.add(new RuleRow(i, rules.size(), rules.get(i)));
            return rows;
        }
    }

    /// One closed rule: where it stands, of how many, and what it says.
    private record RuleRow(int index, int count, HostAccess.Rule rule) {}

    /// Shows the open rule in the editor as the draft has it, or closes the editor if the draft
    /// has no rule there any more.
    private void showOpen() {
        int at = open.get();
        Tuple<HostAccess.Rule> rules = network.get().rules();
        if (at >= rules.size()) {
            open.set(From.VIEW_MODEL, -1);
            return;
        }
        if (at < 0) return;
        HostAccess.Rule rule = rules.get(at);
        label.set(From.VIEW_MODEL, rule.label());
        action.set(From.VIEW_MODEL, rule.action());
        hosts.set(From.VIEW_MODEL, rule.hosts());
        cidrs.set(From.VIEW_MODEL, rule.cidrs());
        ports.set(From.VIEW_MODEL, rule.ports());
    }

    /// Writes a change the user made in the editor into the open rule of the draft.
    private void change(java.util.function.UnaryOperator<HostAccess.Rule> change) {
        int at = open.get();
        if (at < 0 || at >= network.get().rules().size()) return;
        network.update(From.VIEW, it -> it.withRule(at, change.apply(it.rules().get(at))));
    }

    /// Moves the rule at `index` to `to`; the open rule stays open where it goes.
    private void move(int index, int to) {
        int at = open.get();
        network.update(From.VIEW, it -> it.withRuleMoved(index, to));
        if (at == index) open.set(From.VIEW, to);
        else if (at == to) open.set(From.VIEW, index);
    }

    private void remove(int index) {
        int at = open.get();
        if (at == index) open.set(From.VIEW, -1);
        network.update(From.VIEW, it -> it.withoutRule(index));
        if (at > index) open.set(From.VIEW, at - 1);
    }

    /// Closes the open rule, as leaving the page does.
    void close() { open.set(From.VIEW, -1); }

    void clearNewForward() {
        newName.set(From.VIEW, "");
        newPort.set(From.VIEW, "");
        newTarget.set(From.VIEW, "");
    }

    // ─── internet access ───────────────────────────────────────────────────────────────────

    /// Whether the sandbox may reach the internet, where no rule decides: a switch, and what
    /// the chosen part means, with what still works when it is shut off.
    UIForBox<JBox> internetAccess() {
        return page.choice(
            words.viewAsString(Lang.HostAccessPage::INTERNET_ACCESS),
            List.of(
                ViewPartsUtil.Choice.of(HostAccess.Decision.ALLOW, words.viewAsString(Lang.HostAccessPage::ALLOWED)),
                ViewPartsUtil.Choice.of(HostAccess.Decision.DENY, words.viewAsString(Lang.HostAccessPage::SHUT_OFF))
            ),
            byDefault,
            INTERNET_IN_A_ROW_FROM,
            Viewable.of(String.class, page.genie, words, (it, page) -> it.hostAccess().draft().network().byDefault() == HostAccess.Decision.ALLOW
                ? page.ITS_SANDBOX_MAY_REACH_ANY_SITE_THAT_NO_RULE_BELOW_REFUSES(it.name())
                : page.ITS_SANDBOX_REACHES_ONLY_WHAT_A_RULE_BELOW_ALLOWS(it.name()))
        );
    }

    // ─── rules ─────────────────────────────────────────────────────────────────────────────

    /// The rules, from the top, in a well: a row for each, the editor of the open one among
    /// them, and New rule under them.
    UIForBox<JBox> rules() {
        Val<Boolean> none = network.viewAs(Boolean.class, it -> it.rules().isEmpty());
        Val<Boolean> isOpen = open.viewAs(Boolean.class, it -> it >= 0);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 8)
            .add(WHOLE, page.section(words.viewAsString(Lang.HostAccessPage::RULES_CHECKED_FROM_THE_TOP), Val.of(true)))
            .add(WHOLE, ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::THE_FIRST_RULE_THAT_MATCHES_DECIDES_PUT_EXCEPTIONS_THAT_ALLOW_ABOVE), Val.of(true)))
            .add(WHOLE,
                well()
                .add(WHOLE,
                    box("ins 4 12 4 12, fillx")
                    .isVisibleIf(none)
                    .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::NO_RULES_THE_CHOICE_ABOVE_DECIDES_EVERY_CONNECTION), Val.of(true)))
                )
                .add(WHOLE, rows(above))
                .add(WHOLE, editor().isVisibleIf(isOpen))
                .add(WHOLE, rows(below))
                .add(WHOLE,
                    box("ins 2 12 2 8, fillx")
                    .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
                    .add("right",
                        button(words.viewAsString(Lang.HostAccessPage::NEW_RULE)).group(Skin.QUIET_BUTTON)
                        .isEnabledIf(page.changeable)
                        .onClick(_ -> {
                            network.update(From.VIEW, it -> it.withRuleAdded(HostAccess.Rule.NEW));
                            open.set(From.VIEW, network.get().rules().size() - 1);
                        })
                    )
                )
            );
    }

    /// A well, as the lists of the page are: raised while what is in it can be changed, and
    /// sunk into the page otherwise.
    private UIForPanel<JPanel> well() {
        return
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 0)
            .withStyle(Themed.of(page.changeable, theme), (themed, it) -> {
                Palette p = themed.palette();
                return it
                    .padding(4, 0, 4, 0)
                    .backgroundColor(themed.item() ? p.RAISED() : p.SMOKE())
                    .border(1, themed.item() ? p.BORDER() : p.SMOKE())
                    .borderRadius(12);
            });
    }

    private UIForPanel<JPanel> rows(Val<Tuple<RuleRow>> rows) {
        return
            panel("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .withMinSize(0, 0)
            .isVisibleIf(rows.viewAs(Boolean.class, it -> !it.isEmpty()))
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .addAll("growx, wmin 0", rows, row -> UI.of(UI.use(page.look, () -> ruleRow(row).get(JPanel.class))));
    }

    /// A closed rule: its number, its name and what it matches, what it does, and the buttons
    /// that move it up and down. A click on it opens it.
    private UIForPanel<JPanel> ruleRow(RuleRow row) {
        HostAccess.Rule rule = row.rule();
        return
            panel().withLayout(page.state.viewAs(Layout.class, it -> HostAccessPage.columnWidth(Headroom.pageWidth(it)) < 510 ? CLOSED_NARROW : CLOSED_WIDE))
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).cursor(UI.Cursor.HAND))
            .withTooltip(words.viewAsString(it -> summary(rule, it)))
            .onMouseClick(_ -> open.set(From.VIEW, row.index()))
            .add(number(row.index()))
            .add(
                box("fillx, wrap 1, ins 0, gap 2", "[grow]")
                .add("growx, wmin 0",
                    label(words.viewAsString(it -> rule.label().isBlank() ? it.NO_NAME_YET() : rule.label()))
                    .withStyle(Themed.of(page.changeable, theme), (themed, it) -> it.componentFont(f -> f
                        .family(themed.fonts().FONT()).size(13)
                        .color(themed.item() ? themed.palette().TEXT() : themed.palette().SUBTEXT())
                    ))
                )
                .add("growx, wmin 0",
                    label(words.viewAsString(it -> summary(rule, it)))
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(11).color(now.palette().SUBTEXT())))
                )
            )
            .add(decision(rule.action()))
            .add(page.editButton(() -> open.set(From.VIEW, row.index())))
            .add(moving(row.index(), row.count(), false));
    }

    /// What a rule matches, on one line: its hosts, its networks and its ports.
    private static String summary(HostAccess.Rule rule, Lang.HostAccessPage words) {
        Tuple<String> all = rule.hostList().addAll(rule.cidrList());
        String what = all.isEmpty() ? "" : String.join(", ", all);
        String on = rule.portList().isEmpty() ? "" : ":" + String.join(",", rule.portList());
        if (what.isEmpty() && on.isEmpty()) return words.EVERY_CONNECTION();
        return what.isEmpty() ? "*" + on : what + on;
    }

    /// A rule's number, counted from 1 at the top.
    private UIForAnySwing<?, ?> number(int index) {
        return
            label(String.valueOf(index + 1))
            .withMinWidth(14)
            .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT())));
    }

    /// What a rule does, on a small patch: brass for one that allows, plain for one that refuses.
    private UIForAnySwing<?, ?> decision(HostAccess.Decision decision) {
        return
            label(words.viewAsString(it -> decision == HostAccess.Decision.ALLOW ? it.ALLOW() : it.REFUSE()))
            .withStyle(theme, (now, it) -> it
                .backgroundColor(decision == HostAccess.Decision.ALLOW ? ViewPartsUtil.withAlpha(now.palette().BRASS(), 40) : now.palette().SMOKE())
                .borderRadius(8)
                .padding(2, 8, 2, 8)
                .componentFont(f -> f.family(now.fonts().FONT()).size(11).color(decision == HostAccess.Decision.ALLOW ? now.palette().BRASS() : now.palette().SUBTEXT()))
            );
    }

    /// The buttons that check the rule at `index` earlier and later, and, for the open one, the
    /// one that removes it. Only while the genie sleeps.
    private UIForBox<JBox> moving(int index, int count, boolean removable) {
        return
            box("ins 0, gap 0, hidemode 3")
            .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
            .add(small("↑", Lang.HostAccessPage::CHECK_IT_EARLIER, index > 0, () -> move(index, index - 1)))
            .add(small("↓", Lang.HostAccessPage::CHECK_IT_LATER, index < count - 1, () -> move(index, index + 1)))
            .add(removable ? small("×", Lang.HostAccessPage::REMOVE_THE_RULE, true, () -> remove(index)) : box().isVisibleIf(false));
    }

    private UIForButton<javax.swing.JButton> small(String sign, java.util.function.Function<Lang.HostAccessPage, String> tooltip, boolean can, Runnable click) {
        Val<Boolean> enabled = page.changeable.viewAs(Boolean.class, it -> it && can);
        return
            button(sign).group(Skin.ICON_BUTTON)
            .isEnabledIf(enabled)
            .withTooltip(words.viewAsString(tooltip))
            .withStyle(Themed.of(enabled, theme), (themed, it) -> it
                .padding(0, 6, 0, 6)
                .componentFont(f -> f.family(themed.fonts().FONT()).size(14)
                    .color(themed.item() ? themed.palette().SUBTEXT() : ViewPartsUtil.dim(themed.palette().SUBTEXT())))
            )
            .onClick(_ -> click.run());
    }

    // ─── the open rule ─────────────────────────────────────────────────────────────────────

    /// The open rule: its number, its name, what it does and the buttons that move, remove and
    /// close it; then its three lists, and what an empty one means.
    private UIForPanel<JPanel> editor() {
        Val<Layout> head = page.state.viewAs(Layout.class, it -> {
            int width = HostAccessPage.columnWidth(Headroom.pageWidth(it));
            if (width >= RULE_HEAD_IN_ONE_ROW_FROM) return HEAD_IN_ONE_ROW;
            return width >= RULE_HEAD_IN_TWO_ROWS_FROM ? HEAD_IN_TWO_ROWS : HEAD_IN_THREE_ROWS;
        });
        Val<Layout> lists = page.state.viewAs(Layout.class, it -> HostAccessPage.columnWidth(Headroom.pageWidth(it)) >= LISTS_SIDE_BY_SIDE_FROM ? LISTS_SIDE_BY_SIDE : LISTS_ONE_UNDER_THE_OTHER);
        Val<Integer> count = network.viewAs(Integer.class, it -> it.rules().size());
        Val<Moves> moves = Viewable.of(Moves.class, open, count, Moves::new);
        return
            panel("fillx, wrap 1, ins 8 12 10 8, gap 10", "[grow]")
            .withStyle(Themed.of(page.changeable, theme), (themed, it) -> {
                Palette p = themed.palette();
                Color edge = ViewPartsUtil.withAlpha(p.BORDER(), 140);
                return it
                    .backgroundColor(p.TRANSPARENT())
                    .borderAt(UI.Edge.TOP, 1, edge)
                    .borderAt(UI.Edge.BOTTOM, 1, edge);
            })
            .add("growx, wmin 0",
                box().withLayout(head)
                .add(label(open.viewAsString(it -> String.valueOf(it + 1))).withMinWidth(14)
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT()))))
                .add(
                    textField(label).group(Skin.INPUT)
                    .isEnabledIf(page.changeable)
                    .withTooltip(words.viewAsString(Lang.HostAccessPage::NAME))
                    .withStyle(it -> it.padding(4, 8, 4, 8))
                )
                .add(
                    ViewPartsUtil.oneOf(theme, List.of(
                            ViewPartsUtil.Choice.of(HostAccess.Decision.ALLOW, words.viewAsString(Lang.HostAccessPage::ALLOW)),
                            ViewPartsUtil.Choice.of(HostAccess.Decision.DENY, words.viewAsString(Lang.HostAccessPage::REFUSE))
                        ), action, page.changeable, Val.of(true), it -> action.set(From.VIEW, it))
                )
                .add(
                    box("ins 0, gap 0, hidemode 3")
                    .add(small("↑", Lang.HostAccessPage::CHECK_IT_EARLIER, true, () -> move(open.get(), open.get() - 1))
                        .isEnabledIf(Viewable.of(Boolean.class, page.changeable, moves, (can, it) -> can && it.up())))
                    .add(small("↓", Lang.HostAccessPage::CHECK_IT_LATER, true, () -> move(open.get(), open.get() + 1))
                        .isEnabledIf(Viewable.of(Boolean.class, page.changeable, moves, (can, it) -> can && it.down())))
                    .add(small("×", Lang.HostAccessPage::REMOVE_THE_RULE, true, () -> remove(open.get())))
                    .add("gapleft 6",
                        button(words.viewAsString(Lang.HostAccessPage::DONE)).group(Skin.QUIET_BUTTON)
                        .onClick(_ -> close())
                    )
                )
            )
            .add("growx, wmin 0",
                box().withLayout(lists)
                .add(list(Lang.HostAccessPage::HOSTS, hosts, Lang.HostAccessPage::ONE_PER_LINE_SUCH_AS_PYPI_ORG_OR_STAR_PYTHONHOSTED_ORG))
                .add(list(Lang.HostAccessPage::NETWORKS, cidrs, Lang.HostAccessPage::ONE_PER_LINE_SUCH_AS_10_0_0_0_8))
                .add(list(Lang.HostAccessPage::PORTS, ports, Lang.HostAccessPage::ONE_PER_LINE_SUCH_AS_443_OR_8000_8100))
                .add(ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::A_LIST_LEFT_EMPTY_MATCHES_ANY), Val.of(true)))
            );
    }

    /// Whether the open rule can be checked earlier, and later.
    private record Moves(int open, int count) {
        boolean up() { return open > 0; }
        boolean down() { return open >= 0 && open < count - 1; }
    }

    /// One list of the open rule: its name, and its items one per line, in a text as the
    /// allowlists are, with the hint under it.
    private UIForBox<JBox> list(java.util.function.Function<Lang.HostAccessPage, String> name, Var<String> text, java.util.function.Function<Lang.HostAccessPage, String> hint) {
        return
            box("fillx, wrap 1, ins 0, gap 4", "[grow]")
            .add(label(words.viewAsString(name)).group(Skin.META))
            .add("growx, wmin 0, h " + LIST_HEIGHT + "!",
                scrollPane().withEmptyBorder(0)
                .withHorizontalScrollBarPolicy(UI.Active.NEVER)
                .withStyle(Themed.of(page.changeable, theme), (themed, it) -> {
                    Palette p = themed.palette();
                    var box = it
                        .backgroundColor(themed.item() ? p.CARD() : p.SMOKE())
                        .border(1, themed.item() ? p.BORDER() : p.SMOKE())
                        .borderRadius(10);
                    return themed.item() ? Look.stamped(p, box) : box;
                })
                .add(
                    textArea(text).group(Skin.INPUT).peek(ViewPartsUtil::softWrap)
                    .isEnabledIf(page.changeable)
                    .withStyle(Themed.of(page.changeable, theme), (themed, it) -> {
                        Palette p = themed.palette();
                        return it
                            .backgroundColor(p.TRANSPARENT())
                            .border(0, p.TRANSPARENT())
                            .padding(6, 10, 6, 10)
                            .cursor(themed.item() ? UI.Cursor.TEXT : UI.Cursor.DEFAULT)
                            .componentFont(f -> f.family(themed.fonts().MONO()).size(12)
                                .color(themed.item() ? p.TEXT() : ViewPartsUtil.dim(p.SUBTEXT())));
                    })
                )
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(hint), Val.of(true)));
    }

    // ─── forwards ──────────────────────────────────────────────────────────────────────────

    /// The forwards: what they are, a row for each, and, while the genie sleeps, a row that
    /// adds one.
    UIForBox<JBox> forwards() {
        Val<Tuple<HostAccess.Forward>> all = network.viewAs(Tuple.classTyped(HostAccess.Forward.class), HostAccess.Network::forwards);
        Val<Boolean> none = all.viewAs(Boolean.class, Tuple::isEmpty);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 8)
            .add(WHOLE, page.section(words.viewAsString(Lang.HostAccessPage::FORWARDS), Val.of(true)))
            .add(WHOLE, ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::EACH_A_FIXED_WAY_FROM_A_PORT_IN_THE_SANDBOX_TO_ONE_ADDRESS), Val.of(true)))
            .add(WHOLE,
                well()
                .add(WHOLE,
                    box("ins 4 12 4 12, fillx")
                    .isVisibleIf(none)
                    .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::NOTHING_IS_FORWARDED), Val.of(true)))
                )
                .add(WHOLE,
                    panel("fillx, wrap 1, ins 0, gap 0", "[grow]")
                    .withMinSize(0, 0)
                    .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                    .addAll("growx, wmin 0", all, forward -> UI.of(UI.use(page.look, () -> forwardRow(forward).get(JPanel.class))))
                )
                .add(WHOLE, adding().isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it)))
            );
    }

    /// A forward: its name, its port in the sandbox, where it leads, and the button that
    /// removes it.
    private UIForPanel<JPanel> forwardRow(HostAccess.Forward forward) {
        return
            panel("fillx, ins 6 12 6 8, gap 12, hidemode 3", "[][][grow][]")
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add(label(forward.name()).withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().TEXT()))))
            .add(label(String.valueOf(forward.port())).withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT()))))
            .add("growx, wmin 0",
                label("→  " + forward.target()).withTooltip(forward.target())
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT())))
            )
            .add(
                small("×", Lang.HostAccessPage::REMOVE_THE_FORWARD, true, () -> network.update(From.VIEW, it -> it.without(forward)))
                .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
            );
    }

    /// The fields of a forward to add, and Add, which adds it once they say something a forward
    /// can be: see [HostAccess.Forward#typed].
    private UIForBox<JBox> adding() {
        Val<String> nameAndPort = Viewable.of(String.class, newName, newPort, (name, port) -> name + "\n" + port);
        Val<Boolean> typed = Viewable.of(Boolean.class, nameAndPort, newTarget, (_, target) -> HostAccess.Forward.typed(newName.get(), newPort.get(), target).isPresent());
        Val<Boolean> canAdd = Viewable.of(Boolean.class, page.changeable, typed, (a, b) -> a && b);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 8, 4)
            .withPrefWidth(ADDING_FULL_WIDTH)
            .withStyle(page.palette, (p, it) -> it
                .padding(2, 0, 0, 4)
                .borderAt(UI.Edge.TOP, 1, ViewPartsUtil.withAlpha(p.BORDER(), 140))
            )
            .add(NAME, field(Lang.HostAccessPage::NAME, newName, Lang.HostAccessPage::WHAT_IT_IS_FOR_SUCH_AS_LLM))
            .add(PORT, field(Lang.HostAccessPage::PORT, newPort, Lang.HostAccessPage::ITS_PORT_IN_THE_SANDBOX_SUCH_AS_8080))
            .add(TARGET, field(Lang.HostAccessPage::TARGET, newTarget, Lang.HostAccessPage::WHERE_IT_LEADS_AS_HOST_AND_PORT))
            .add(WHOLE,
                box("ins 0, fillx")
                .add("right",
                    button(words.viewAsString(Lang.HostAccessPage::ADD)).group(Skin.QUIET_BUTTON)
                    .isEnabledIf(canAdd)
                    .onClick(_ -> HostAccess.Forward.typed(newName.get(), newPort.get(), newTarget.get()).ifPresent(forward -> {
                        network.update(From.VIEW, it -> it.with(forward));
                        newName.set(From.VIEW, "");
                        newPort.set(From.VIEW, "");
                        newTarget.set(From.VIEW, "");
                    }))
                )
            );
    }

    private UIForBox<JBox> field(java.util.function.Function<Lang.HostAccessPage, String> name, Var<String> text, java.util.function.Function<Lang.HostAccessPage, String> tooltip) {
        return
            box("ins 0, fillx, wrap 1")
            .add(label(words.viewAsString(name)).group(Skin.META))
            .add("growx, wmin 0",
                textField(text).group(Skin.INPUT)
                .isEnabledIf(page.changeable)
                .withTooltip(words.viewAsString(tooltip))
                .withStyle(it -> it.padding(4, 8, 4, 8))
            );
    }

    // ─── the network log ───────────────────────────────────────────────────────────────────

    /// The network log's two switches, small: whether it records allowed connections too, and
    /// whether a refused one is reported as it happens.
    UIForBox<JBox> log() {
        Val<Layout> layout = page.state.viewAs(Layout.class, it -> HostAccessPage.columnWidth(Headroom.pageWidth(it)) >= LOG_SWITCH_BESIDE_FROM ? LOG_SWITCH_BESIDE : LOG_SWITCH_UNDER);
        Val<Lang.Parts> parts = Theme.langOf(page.state).viewAs(Lang.Parts.class, Lang::PARTS);
        return
            box("fillx, wrap 1, ins 0, gap 8", "[grow]")
            .add("growx, wmin 0", page.section(words.viewAsString(Lang.HostAccessPage::THE_NETWORK_LOG), Val.of(true)))
            .add("growx, wmin 0", logSwitch(layout, parts, Lang.HostAccessPage::LOG_ALLOWED_CONNECTIONS_TOO, logAllowed))
            .add("growx, wmin 0", logSwitch(layout, parts, Lang.HostAccessPage::REPORT_REFUSED_CONNECTIONS_AS_THEY_HAPPEN, consoleDenied));
    }

    private UIForBox<JBox> logSwitch(Val<Layout> layout, Val<Lang.Parts> parts, java.util.function.Function<Lang.HostAccessPage, String> what, Var<Boolean> on) {
        return
            box().withLayout(layout)
            .add(
                label(words.viewAsString(what))
                .withStyle(Themed.of(page.changeable, theme), (themed, it) -> it.componentFont(f -> f
                    .family(themed.fonts().FONT()).size(12)
                    .color(themed.item() ? themed.palette().TEXT() : ViewPartsUtil.dim(themed.palette().SUBTEXT()))))
            )
            .add(ViewPartsUtil.yesOrNo(theme, parts, on, page.changeable, it -> on.set(From.VIEW, it)));
    }
}
