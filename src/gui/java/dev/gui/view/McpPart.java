package dev.gui.view;

import java.awt.Color;
import java.util.function.Function;
import java.util.function.UnaryOperator;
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

/// The MCP part of a genie's access page: what an MCP server is, the lamp's own servers with
/// their tokens, and the user's servers for every lamp, which it only shows.
///
/// <pre>
///  what an MCP server is, and that its requests go out from this computer
///
///  ITS OWN SERVERS
///  ┌──────────────────────────────────────────────────────────────┐
///  │ wiki                                            token pasted │   a closed server: one row
///  │ https://mcp.example.com/mcp                                  │
///  │                                                   × Done     │   the open one: its editor
///  │ [Name      ] [Address                                   ]    │
///  │ [Description                                            ]    │
///  │ [Token •••••••• Show] [Or from a variable               ]    │
///  │                                                New server    │
///  └──────────────────────────────────────────────────────────────┘
///
///  FOR ALL YOUR LAMPS
///  where they come from, and that one of its own replaces one of the same name
///  [docs   https://docs.example.com/mcp           replaced by its own]
/// </pre>
///
/// The editor is a flow layout, its fields side by side where it is wide and one under the
/// other where it is narrow: in a MigLayout box, it would be measured as one line before it has
/// a width, and what wraps would be cut off. As with the network rules, the editor is a part of its own
/// between the rows of the servers above and below the open one, so that a field being typed
/// in keeps the keyboard while the rows are made anew.
///
/// The pasted token is masked until the user asks to see it, and masked again as another server
/// opens or the page is left.
final class McpPart {

    private static final FlowCell WHOLE = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12));
    private static final FlowCell NAME = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(4).large(4).veryLarge(4).oversize(4));
    private static final FlowCell ADDRESS = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(8).large(8).veryLarge(8).oversize(8));
    private static final FlowCell HALF = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(6).large(6).veryLarge(6).oversize(6));
    /// The editor's preferred width: its fields stand one under the other while it is less than
    /// 2/5 of it wide, as on a page up to 460, and side by side from there.
    private static final int EDITOR_FULL_WIDTH = 1000;

    private static final Layout SERVER_WIDE = serverLayout("cell 0 0", "cell 1 0", "cell 2 0");
    private static final Layout SERVER_NARROW = serverLayout("cell 0 0, span 2", "cell 0 1", "cell 2 0");

    private static Layout serverLayout(String details, String badge, String edit) {
        return Layout.mig(LayoutConstraint.of("fillx, ins 6 12, gap 8 3, hidemode 3"),
            LayoutConstraint.of("[grow][][]"), LayoutConstraint.of("")).withChildConstraints(
                MigAddConstraint.of(details + ", growx, wmin 0, top"), MigAddConstraint.of(badge + ", left, top"),
                MigAddConstraint.of(edit + ", top"));
    }

    private final HostAccessPage page;
    private final Val<Theme> theme;
    private final Val<Lang.HostAccessPage> words;
    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    private final Var<Tuple<HostAccess.McpServer>> servers;
    /// The server open in the editor, counted from 0 at the top; -1 while none is.
    private final Var<Integer> open = Var.of(-1);
    /// The open server as its editor shows it.
    private final Var<String> name = Var.of("");
    private final Var<String> url = Var.of("");
    private final Var<String> description = Var.of("");
    private final Var<String> token = Var.of("");
    private final Var<String> tokenEnv = Var.of("");
    /// Whether the user asked to see the pasted token.
    private final Var<Boolean> tokenShown = Var.of(false);
    private final Val<Tuple<ServerRow>> above;
    private final Val<Tuple<ServerRow>> below;
    private final Val<Tuple<ServerRow>> userWide;

    McpPart(HostAccessPage page) {
        this.page = page;
        theme = page.theme;
        words = page.pageWords;
        servers = page.draft.zoomTo(HostAccess.Rules::mcpServers, HostAccess.Rules::withMcpServers);
        Val<Rows> rows = Viewable.of(Rows.class, servers, open, Rows::new);
        above = rows.viewAs(Tuple.classTyped(ServerRow.class), it -> it.rows(0, it.open() < 0 ? it.servers().size() : it.open()));
        below = rows.viewAs(Tuple.classTyped(ServerRow.class), it -> it.rows(it.open() < 0 ? it.servers().size() : it.open() + 1, it.servers().size()));
        userWide = page.hostAccess.viewAs(Tuple.classTyped(ServerRow.class), it -> it.userWideMcp().mapTo(ServerRow.class, server ->
            new ServerRow(-1, server, it.draft().mcpServers().stream().anyMatch(own -> own.name().strip().equals(server.name())))
        ));
        Viewable.cast(servers).onChange(From.ALL, _ -> showOpen());
        Viewable.cast(open).onChange(From.ALL, _ -> { tokenShown.set(From.VIEW, false); showOpen(); });
        Viewable.cast(name).onChange(From.VIEW, _ -> change(it -> it.withName(name.get())));
        Viewable.cast(url).onChange(From.VIEW, _ -> change(it -> it.withUrl(url.get())));
        Viewable.cast(description).onChange(From.VIEW, _ -> change(it -> it.withDescription(description.get())));
        Viewable.cast(token).onChange(From.VIEW, _ -> change(it -> it.withToken(token.get())));
        Viewable.cast(tokenEnv).onChange(From.VIEW, _ -> change(it -> it.withTokenEnv(tokenEnv.get())));
    }

    /// The servers the page shows, and which of them is open.
    private record Rows(Tuple<HostAccess.McpServer> servers, int open) {
        Rows { if (open >= servers.size()) open = -1; }

        Tuple<ServerRow> rows(int from, int to) {
            Tuple<ServerRow> rows = Tuple.of(ServerRow.class);
            for (int i = from; i < to; i++) rows = rows.add(new ServerRow(i, servers.get(i), false));
            return rows;
        }
    }

    /// One closed server: where it stands among the lamp's own, or -1 for one of the user's for
    /// every lamp, what it is, and whether one of the lamp's own replaces it.
    private record ServerRow(int index, HostAccess.McpServer server, boolean replaced) {}

    private void showOpen() {
        int at = open.get();
        Tuple<HostAccess.McpServer> all = servers.get();
        if (at >= all.size()) {
            open.set(From.VIEW_MODEL, -1);
            return;
        }
        if (at < 0) {
            token.set(From.VIEW_MODEL, "");
            return;
        }
        HostAccess.McpServer server = all.get(at);
        name.set(From.VIEW_MODEL, server.name());
        url.set(From.VIEW_MODEL, server.url());
        description.set(From.VIEW_MODEL, server.description());
        token.set(From.VIEW_MODEL, server.token());
        tokenEnv.set(From.VIEW_MODEL, server.tokenEnv());
    }

    private void change(UnaryOperator<HostAccess.McpServer> change) {
        int at = open.get();
        if (at < 0 || at >= servers.get().size()) return;
        servers.update(From.VIEW, it -> it.setAt(at, change.apply(it.get(at))));
    }

    /// Closes the open server, and masks its token, as leaving the page does.
    void close() {
        open.set(From.VIEW, -1);
        tokenShown.set(From.VIEW, false);
    }

    /// What an MCP server is, in plain words.
    UIForAnySwing<?, ?> whatItIs() {
        return ViewPartsUtil.note(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::AN_MCP_SERVER_GIVES_IT_TOOLS), Val.of(true));
    }

    // ─── its own ───────────────────────────────────────────────────────────────────────────

    /// The lamp's own servers, in a well: a row for each, the editor of the open one among
    /// them, and New server under them.
    UIForBox<JBox> own() {
        Val<Boolean> none = servers.viewAs(Boolean.class, Tuple::isEmpty);
        Val<Boolean> isOpen = open.viewAs(Boolean.class, it -> it >= 0);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 8)
            .add(WHOLE, page.section(words.viewAsString(Lang.HostAccessPage::ITS_OWN_SERVERS), Val.of(true)))
            .add(WHOLE, ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::CLICK_A_SERVER_TO_CHANGE_IT), Val.of(true)))
            .add(WHOLE,
                well(page.changeable)
                .add(WHOLE,
                    box("ins 4 12 4 12, fillx")
                    .isVisibleIf(none)
                    .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::NO_MCP_SERVERS_OF_ITS_OWN), Val.of(true)))
                )
                .add(WHOLE, rows(above, true))
                .add(WHOLE, editor().isVisibleIf(isOpen))
                .add(WHOLE, rows(below, true))
                .add(WHOLE,
                    box("ins 2 12 2 8, fillx")
                    .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
                    .add("right",
                        button(words.viewAsString(Lang.HostAccessPage::NEW_SERVER)).group(Skin.QUIET_BUTTON)
                        .isEnabledIf(page.changeable)
                        .onClick(_ -> {
                            servers.update(From.VIEW, it -> it.add(HostAccess.McpServer.NEW));
                            open.set(From.VIEW, servers.get().size() - 1);
                        })
                    )
                )
            );
    }

    /// A well, as the lists of the page are: raised while `raised`, and sunk into the page
    /// otherwise.
    private UIForPanel<JPanel> well(Val<Boolean> raised) {
        return
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 0)
            .withStyle(Themed.of(raised, theme), (themed, it) -> {
                Palette p = themed.palette();
                return it
                    .padding(4, 0, 4, 0)
                    .backgroundColor(themed.item() ? p.RAISED() : p.SMOKE())
                    .border(1, themed.item() ? p.BORDER() : p.SMOKE())
                    .borderRadius(12);
            });
    }

    private UIForPanel<JPanel> rows(Val<Tuple<ServerRow>> rows, boolean opens) {
        return
            panel("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .withMinSize(0, 0)
            .isVisibleIf(rows.viewAs(Boolean.class, it -> !it.isEmpty()))
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .addAll("growx, wmin 0", rows, row -> UI.of(UI.use(page.look, () -> serverRow(row, opens).get(JPanel.class))));
    }

    /// A closed server: its name, and its address under it; and how oillamp gets its token, or
    /// that one of the lamp's own replaces it. A click on one of the lamp's own opens it.
    private UIForPanel<JPanel> serverRow(ServerRow row, boolean opens) {
        HostAccess.McpServer server = row.server();
        Val<Boolean> lit = opens ? page.changeable : Val.of(false);
        UIForPanel<JPanel> panel =
            panel().withLayout(page.state.viewAs(Layout.class, it -> HostAccessPage.columnWidth(Headroom.pageWidth(it)) < 480 ? SERVER_NARROW : SERVER_WIDE))
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).cursor(opens ? UI.Cursor.HAND : UI.Cursor.DEFAULT))
            .withTooltip(server.description().isBlank() ? server.url() : server.description())
            .add(
                box("fillx, wrap 1, ins 0, gap 2", "[grow]")
                .add("growx, wmin 0",
                    label(words.viewAsString(it -> server.name().isBlank() ? it.NO_NAME() : server.name()))
                    .withStyle(Themed.of(lit, theme), (themed, it) -> it.componentFont(f -> f
                        .family(themed.fonts().MONO()).size(13)
                        .color(themed.item() ? themed.palette().TEXT() : themed.palette().SUBTEXT())
                    ))
                )
                .add("growx, wmin 0",
                    label(server.url()).withTooltip(server.url())
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(11).color(now.palette().SUBTEXT())))
                )
            )
            .add(ViewPartsUtil.tag(theme, words.viewAsString(it -> row.replaced() ? it.REPLACED_BY_ITS_OWN() : howTheTokenComes(server, it)))
                .withTooltip(words.viewAsString(it -> server.tokenEnv().isBlank() ? "" : it.TOKEN_FROM(server.tokenEnv().strip()))));
        return opens ? panel.add(page.editButton(() -> open.set(From.VIEW, row.index())))
                .onMouseClick(_ -> open.set(From.VIEW, row.index())) : panel;
    }

    private static String howTheTokenComes(HostAccess.McpServer server, Lang.HostAccessPage words) {
        if (!server.token().isBlank()) return words.TOKEN_PASTED();
        if (!server.tokenEnv().isBlank()) return words.TOKEN_FROM_VARIABLE();
        return words.NO_TOKEN();
    }

    // ─── the open server ───────────────────────────────────────────────────────────────────

    /// The open server: the buttons that remove and close it, then its name, its address, its
    /// description, and its token, pasted or from a variable.
    private UIForPanel<JPanel> editor() {
        return
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 8, 4)
            .withPrefWidth(EDITOR_FULL_WIDTH)
            .withStyle(page.palette, (p, it) -> {
                Color edge = ViewPartsUtil.withAlpha(p.BORDER(), 140);
                return it
                    // With the flow layout's gaps around its cells.
                    .padding(4, 4, 6, 4)
                    .backgroundColor(p.TRANSPARENT())
                    .borderAt(UI.Edge.TOP, 1, edge)
                    .borderAt(UI.Edge.BOTTOM, 1, edge);
            })
            .add(NAME, field(Lang.HostAccessPage::NAME, name, words.viewAsString(Lang.HostAccessPage::WHAT_THE_HARNESSES_CALL_IT_SUCH_AS_WIKI), true))
            .add(ADDRESS, field(Lang.HostAccessPage::ADDRESS, url, words.viewAsString(Lang.HostAccessPage::SUCH_AS_MCP_ADDRESS), true))
            .add(WHOLE, field(Lang.HostAccessPage::DESCRIPTION, description, words.viewAsString(Lang.HostAccessPage::WHAT_IT_OFFERS_IN_A_SENTENCE_FOR_THE_AGENT), false))
            .add(HALF, pastedToken())
            .add(HALF, field(Lang.HostAccessPage::OR_FROM_A_VARIABLE, tokenEnv, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::OILLAMP_READS_THIS_VARIABLE_WHEN_IT_WAKES), true))
            .add(WHOLE,
                box("ins 0, fillx, hidemode 3")
                .add("right",
                    box("ins 0, gap 6, hidemode 3")
                    .add(
                        button("×").group(Skin.ICON_BUTTON)
                        .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
                        .isEnabledIf(page.changeable)
                        .withTooltip(words.viewAsString(Lang.HostAccessPage::REMOVE_THE_SERVER))
                        .withStyle(theme, (now, it) -> it.padding(0, 6, 0, 6).componentFont(f -> f.family(now.fonts().FONT()).size(14).color(now.palette().SUBTEXT())))
                        .onClick(_ -> {
                            int at = open.get();
                            open.set(From.VIEW, -1);
                            servers.update(From.VIEW, it -> it.removeAt(at));
                        })
                    )
                    .add(button(words.viewAsString(Lang.HostAccessPage::DONE)).group(Skin.QUIET_BUTTON).onClick(_ -> close()))
                )
            );
    }

    /// A field of the open server: its name, the field, and what is `under` it.
    private UIForBox<JBox> field(Function<Lang.HostAccessPage, String> label, Var<String> text, Val<String> under, boolean mono) {
        return
            box("ins 0, fillx, wrap 1, gap 4", "[grow]")
            .add(label(words.viewAsString(label)).group(Skin.META))
            .add("growx, wmin 0",
                textField(text).group(Skin.INPUT)
                .isEnabledIf(page.changeable)
                .withStyle(theme, (now, it) -> it.padding(4, 8, 4, 8).componentFont(f -> f.family(mono ? now.fonts().MONO() : now.fonts().FONT()).size(mono ? 12 : 13)))
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, under, Val.of(true)));
    }

    /// The pasted token, masked until the user asks to see it, with the button that shows and
    /// hides it, and where Genies keeps it.
    private UIForBox<JBox> pastedToken() {
        return
            box("ins 0, fillx, wrap 1, gap 4", "[grow]")
            .add(label(words.viewAsString(Lang.HostAccessPage::TOKEN)).group(Skin.META))
            .add("growx, wmin 0",
                box("ins 0, fillx, gap 6", "[grow][]")
                .add("growx, wmin 0",
                    passwordField(token).group(Skin.INPUT)
                    .isEnabledIf(page.changeable)
                    .withStyle(it -> it.padding(4, 8, 4, 8))
                    .peek(field -> {
                        char mask = field.getEchoChar();
                        Viewable.cast(tokenShown).onChange(From.ALL, it -> field.setEchoChar(tokenShown.get() ? (char) 0 : mask));
                    })
                )
                .add(showOrHide())
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::PASTE_IT_HERE), Val.of(true)));
    }

    private UIForButton<javax.swing.JButton> showOrHide() {
        return
            button(Viewable.of(String.class, tokenShown, words, (shown, it) -> shown ? it.HIDE() : it.SHOW())).group(Skin.QUIET_BUTTON)
            .isEnabledIf(token.viewAs(Boolean.class, it -> !it.isEmpty()))
            .onClick(_ -> tokenShown.update(From.VIEW, it -> !it));
    }

    // ─── for all lamps ─────────────────────────────────────────────────────────────────────

    /// The user's servers for every lamp, from their own file, which Genies shows and does not
    /// change: where they come from, and a row for each.
    UIForBox<JBox> forAllLamps() {
        Val<Boolean> none = userWide.viewAs(Boolean.class, Tuple::isEmpty);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 8)
            .add(WHOLE, page.heading(words.viewAsString(Lang.HostAccessPage::FOR_ALL_YOUR_LAMPS), Val.of(true)))
            .add(WHOLE, ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::FROM_YOUR_OWN_CONFIG_A_SERVER_OF_ITS_OWN_REPLACES_ONE), Val.of(true)))
            .add(WHOLE,
                well(Val.of(false))
                .add(WHOLE,
                    box("ins 4 12 4 12, fillx")
                    .isVisibleIf(none)
                    .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::NONE_FOR_ALL_YOUR_LAMPS), Val.of(true)))
                )
                .add(WHOLE, rows(userWide, false))
            );
    }
}
