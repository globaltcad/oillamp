package dev.gui.view;

import java.awt.Color;
import java.awt.Font;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import javax.swing.JButton;
import javax.swing.JPanel;

import dev.gui.Genies;
import dev.gui.model.Genie;
import dev.gui.model.GeniesState;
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
import swingtree.components.JBox;
import swingtree.api.Layout;
import swingtree.layout.FlowCell;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;
import swingtree.style.StyledString;

import static swingtree.UI.*;

/// A genie's lamp, as far as the user configures it here, in parts, each behind a button of its
/// own at the top right of the page: [GeniesState.AccessTab].
///
/// - **Host**: its host access, in the order of the `[host_access]` table of its lamp's file:
///   what its agent may do on this computer, what guards each of its requests, the folders it
///   may read, the folders it may read and change, and the instructions for the checker.
/// - **Web**: from its `[web]` table, which web servers in its sandbox this computer's browser
///   may open.
/// - **MCP**, **AG-UI**, **ACP** and **Model**: see [McpPart], [AguiPart], [AcpPart] and
///   [OwnModelPart].
///
/// Genies writes them into the genie's lamp as they are; see [HostAccess]. Each part saves its
/// own tables, with a row of its own at its foot; what the user changed on another part waits
/// there for that part's Save, and its button bears a dot until then.
///
/// How a request goes from the genie to this computer, the host access explains in a panel
/// under its title, which the user unfolds with the `?` beside it.
///
/// The lamp reads them as it wakes, so they can only be changed while the genie sleeps. While it
/// is awake, every part shows them, greyed, and says so in a banner; and under the web servers
/// its lamp lists, the ones its agent opened since it woke, each with the link that opens it.
///
/// Like the rest of the window, a function of the [GeniesState]: a lens onto the selected genie's
/// [HostAccess], and [Genies] for saving.
final class HostAccessPage {

    /*
     *  At the top right, the tab switch shares a row with the title whenever they fit:
     *
     *      wide            [Host access (?)                [⌂ Host | ◍ Web | …]]
     *      compact         [Host access (?)       [⌂ | ◍ | …]]
     *      narrow          [                      [⌂ | ◍ | …]]
     *                      [Host access (?)                  ]
     *
     *  The title and its help stay together. The grid moves them below the switch only after
     *  dropping the tab labels is no longer enough.
     *
     *  The page is a responsive grid, read top to bottom as the lamp's file is. It holds what
     *  every part of the page shows, and shows only what the part on show does: each part is a
     *  method of its own, which adds its cells to the grid. Every cell takes the whole row,
     *  except the two allowlists and the checker instructions, which stand side by side from
     *  LARGE up. What it may do and what guards it share their row too, side by side on a page
     *  at least TIERS_SIDE_BY_SIDE_FROM wide, and one under the other on a narrower one:
     *
     *                          very small  small  medium  large  very large
     *      on top: the title,
     *      the banners, and on
     *      Host the caution        12        12     12      12       12
     *
     *      Host
     *      what it may do, and
     *      what guards it          12        12     12      12       12
     *      each allowlist          12        12      6       4        4
     *      checker instructions    12        12     12       4        4
     *      saving                  12        12     12      12       12
     *
     *      Web
     *      internet access         12        12     12      12       12
     *      network rules           12        12     12      12       12
     *      forwards                12        12     12      12       12
     *      web servers             12        12     12      12       12
     *      the network log         12        12     12      12       12
     *      saving                  12        12     12      12       12
     *
     *      MCP
     *      what an MCP server is   12        12     12      12       12
     *      its own servers         12        12     12      12       12
     *      saving                  12        12     12      12       12
     *      for all your lamps      12        12     12      12       12
     *
     *      AG-UI
     *      what AG-UI is           12        12     12      12       12
     *      who may talk to it      12        12     12      12       12
     *      the port                12        12     12      12       12
     *      tokens                  12        12     12      12       12
     *      web pages, names        12        12      6       6        6
     *      saving                  12        12     12      12       12
     *
     *      ACP
     *      what ACP is             12        12     12      12       12
     *      whether editors connect 12        12     12      12       12
     *      each other setting      12, 6 or 4, by the page's width: see below
     *      their MCP servers       12 or 8, by the page's width: see below
     *      saving                  12        12     12      12       12
     *
     *  The Web part reads as a connection goes: out of the sandbox, through the switch and the
     *  rules, or past them by a forward; then in, from the browser, to the web servers; and
     *  last, what the log keeps of it all. Its network parts are [NetworkPart]'s, which says
     *  how they lay out. From COLUMNS_FROM, they stand in two columns, each with its parts
     *  one under the other, so that a short part leaves no hole beside a tall one; on a
     *  narrower page, the right column stands under the left:
     *
     *      [internet access    ]  [web servers        ]
     *      [rules ………………………………]  [ …their listed ports]
     *      [forwards ……………………]  [the network log    ]
     *
     *  The layouts inside the parts go by the width of their column, as [#columnWidth] has it, not
     *  the page's. The web servers' switch and their list stand one under the other at every
     *  width, as the long question above the switch would otherwise run into the list's heading
     *  beside it.
     *
     *  On the MCP part, the row that saves comes right under the lamp's own servers, which it
     *  saves, and the user's servers for all lamps, which nothing on the page changes, come
     *  last: from COLUMNS_FROM, in a column of their own beside the others. Its parts are
     *  [McpPart]'s.
     *
     *  On the AG-UI part, from COLUMNS_FROM, who may talk to it and the port stand one under
     *  the other, in a narrow column beside the tokens, which can grow tall: 5 of 12 columns,
     *  and 4 from NARROWER_FROM. The names the server
     *  answers to show only while it is open to other machines, as only such a server has
     *  them. Its parts are [AguiPart]'s.
     *
     *  On the ACP part, whether editors may connect stands on top, in a row of its own, as
     *  nothing uses the others without it. The others follow in the order of the lamp's file:
     *  four switches of a size, then the list of MCP servers, which takes what is left of its
     *  row, so that no row has a hole and its warning has room. Its parts are [AcpPart]'s.
     *
     *      from THREE_SETTINGS_FROM    [may editors connect                     ]
     *                                  [conversations] [pictures] [file contents]
     *                                  [host access  ] [MCP servers             ]
     *      from TWO_SETTINGS_FROM      [may editors connect                     ]
     *                                  [conversations     ] [pictures           ]
     *                                  [file contents     ] [host access        ]
     *                                  [MCP servers                             ]
     *      narrower                    one under the other
     *
     *  Each switch has its heading above it and what the chosen part means under it. Its parts
     *  stand in a row on a page at least as wide as their row, in the widest of the languages,
     *  and one under the other on a narrower one.
     *
     *  Saving is a row of its own, the mistake beside the buttons. On a page narrower than
     *  SAVING_IN_ONE_ROW_FROM, the mistake would be squeezed into a column a word wide, so the
     *  buttons go under it, to the right, and on a page narrower still, one under the other:
     *
     *      from SAVING_IN_ONE_ROW_FROM     [mistake ……………………………  Undo changes  Save]
     *      from BUTTONS_SIDE_BY_SIDE_FROM  [mistake ………………………………………………………]
     *                                      [                 Undo changes  Save]
     *      narrower still, where the two   [mistake ……………………………]
     *      buttons would not fit beside    [          Save          ]
     *      each other in every language    [      Undo changes      ]
     *
     *  The web servers are a switch, like the others, and under it the ports the lamp's file
     *  lists, and, while the genie is awake, the ones its agent opened. Each port is a row: its
     *  name, its port in the sandbox, and while the lamp is lit, the link on this computer; and
     *  under them, what serves a port the agent opened. On a page narrower than
     *  PORT_IN_ONE_LINE_FROM, the link goes under the name, as the name may be long:
     *
     *      from PORT_IN_ONE_LINE_FROM      [opencode  4096  →  http://k3v7x2ab.localhost:41237/    ]
     *      narrower                        [opencode  4096                                         ]
     *                                      [→  http://k3v7x2ab.localhost:41237/                    ]
     *
     *  While the genie sleeps, a listed port has no link, and a × at the end of its line removes
     *  it from the list.
     *
     *  Under the ports the lamp's file lists, while the genie sleeps, a row adds one. Its two
     *  fields stand side by side while the row is at least 3/5 of ADDING_FULL_WIDTH wide, and
     *  one under the other on a narrower row; Add stands under them, to the right. The ports,
     *  their list and this row are flow layouts, one in the other, because only a flow layout
     *  asks a flow layout in it how tall it is at the width it gets: in a MigLayout box, the row
     *  would be measured before it has a width, as one line, and what wraps would be cut off.
     *
     *  The widths are the page's, as the state has them: [Headroom#pageWidth], the part of the
     *  area the page takes.
     */
    private static final int REFERENCE = 1100;

    private static final FlowCell WHOLE = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12));
    private static final FlowCell ALLOWLIST = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(6).large(4).veryLarge(4).oversize(4));
    private static final FlowCell INSTRUCTIONS = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(4).veryLarge(4).oversize(4));
    /// The name and the port of a port to add: side by side on a wide row, one under the other on a narrow one.
    private static final FlowCell FIELD = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(6).veryLarge(6).oversize(6));
    /// How tall each allowlist is, so that the two line up side by side, and the checker instructions
    private static final int ALLOWLIST_HEIGHT = 92;
    private static final int INSTRUCTIONS_HEIGHT = ALLOWLIST_HEIGHT;
    /// From these widths of the page, the parts of a switch stand in a row. With its longest
    /// part chosen, so in bold, the row of what it may do is 469 units wide in German, the
    /// widest of the languages for it, and the row of what guards it 454 in Japanese; the page
    /// adds 40 of padding around it, and the scroll bar 12 at most.
    private static final int MAY_IN_A_ROW_FROM = 525;
    private static final int GUARDS_IN_A_ROW_FROM = 510;
    /// From this width of the page, what it may do and what guards it stand side by side, each
    /// in a column as wide as the other: both switches still fit their columns in a row, with
    /// the gap of 18 between the columns.
    private static final int TIERS_SIDE_BY_SIDE_FROM = 1010;
    /// What it may do and what guards it, in this order: side by side, each at the top of its
    /// column, or one under the other.
    private static final Layout TIERS_SIDE_BY_SIDE = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 18 18"), LayoutConstraint.of("[0:0, grow, fill, sg tier][0:0, grow, fill, sg tier]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("growx, aligny top, wmin 0"), MigAddConstraint.of("growx, aligny top, wmin 0"));
    private static final Layout TIERS_ONE_UNDER_THE_OTHER = Layout.mig(
        LayoutConstraint.of("fillx, wrap 1, ins 0, gap 18 18"), LayoutConstraint.of("[grow, fill]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"));
    private static final int PAGE_GAP = 18;
    /// From this width of the page, a part such as Web stands in two columns, each with its
    /// sections one under the other, so that a short section leaves no hole beside a tall one.
    /// On a narrower page, the right column stands under the left one.
    static final int COLUMNS_FROM = 1100;
    /// From this width of the page, the narrow one of two uneven columns takes 4 of the 12
    /// columns rather than 5, as what it holds needs no more room on a wider page. Its 4 are
    /// then still wider than the four parts of who may talk to the genie in a row, in Spanish.
    static final int NARROWER_FROM = 1700;
    /// Two columns as wide as each other, and two uneven ones, a narrow one beside a wide one.
    private static final FlowCell COLUMN = column(HostAccessPage::evenSpan);
    private static final FlowCell NARROW_COLUMN = column(HostAccessPage::narrowSpan);
    private static final FlowCell WIDE_COLUMN = column(HostAccessPage::wideSpan);

    /// How many of the 12 columns a column spans on a page `width` wide: all of them on a page
    /// narrower than COLUMNS_FROM, where the columns stand one under the other.
    private static int evenSpan(int width) { return width < COLUMNS_FROM ? 12 : 6; }
    private static int narrowSpan(int width) { return width < COLUMNS_FROM ? 12 : width < NARROWER_FROM ? 5 : 4; }
    private static int wideSpan(int width) { return width < COLUMNS_FROM ? 12 : 12 - narrowSpan(width); }

    /// A column that spans as many of the 12 as `span` says for the page's width. The width
    /// decides, not the size class, so that the layouts in it can follow it: see [#columnWidth].
    private static FlowCell column(IntUnaryOperator span) {
        return AUTO_SPAN(it -> {
            int spans = span.applyAsInt(Math.round(UI.unscale(it.parentSize().widthOrElse(0))));
            return
                it.align(UI.VerticalAlignment.TOP)
                .verySmall(spans).small(spans).medium(spans)
                .large(spans).veryLarge(spans).oversize(spans);
        });
    }

    /// About how wide a column spanning `span` of the 12 is on a page `width` wide: the width
    /// the layouts in its sections go by, which would otherwise take the page's width for theirs.
    private static int widthOf(int width, int span) {
        return span >= 12 ? width : (width - 3 * PAGE_GAP) * span / 12;
    }

    /// The width, as [#widthOf] has it, of one of two even columns, of the narrow one of two
    /// uneven ones, and of the wide one, on a page `width` wide.
    static int columnWidth(int width) { return widthOf(width, evenSpan(width)); }
    static int narrowColumnWidth(int width) { return widthOf(width, narrowSpan(width)); }
    static int wideColumnWidth(int width) { return widthOf(width, wideSpan(width)); }

    /// From these widths of the page, small settings stand three and two side by side.
    private static final int THREE_SETTINGS_FROM = 960;
    private static final int TWO_SETTINGS_FROM = 620;
    private static final FlowCell SETTING = column(HostAccessPage::settingSpan);

    /// What a row of settings has left beside one of them, or the whole row where two fill it.
    private static final FlowCell REST_OF_THE_SETTINGS = column(width -> width < THREE_SETTINGS_FROM ? 12 : 8);

    private static int settingSpan(int width) { return width < TWO_SETTINGS_FROM ? 12 : width < THREE_SETTINGS_FROM ? 6 : 4; }

    /// The width, as [#widthOf] has it, of the column a small setting stands in.
    static int settingColumnWidth(int width) { return widthOf(width, settingSpan(width)); }

    private static final int PAGE_LEFT = 4 - Look.CANAL;
    private static final int PAGE_RIGHT = 4;
    private static final int TITLE_HELP_GAP = Explanation.GAP;
    private static final int HEADER_GAP = 16;
    private static final int SCROLLBAR_ALLOWANCE = 16;

    /// The title group and the switch, in keyboard order. Bottom alignment keeps the switch's
    /// extra height above the title rather than between the title and the rest of the page.
    private static final Layout TITLE_BESIDE_TABS = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap " + HEADER_GAP + " 0"), LayoutConstraint.of("[grow][]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("left, bottom"), MigAddConstraint.of("right, bottom"));
    private static final Layout TITLE_BELOW_TABS = Layout.mig(
        LayoutConstraint.of("fillx, ins 0, gap 0 8"), LayoutConstraint.of("[grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("cell 0 1, left"), MigAddConstraint.of("cell 0 0, right"));
    private enum HeaderFit {
        LABELLED, ICONS, STACKED;

        /// Budget for the widest title in this language and for the scrollbar, so switching
        /// tabs does not change which layout fits.
        static HeaderFit at(GeniesState state) {
            var words = state.lang().HOST_ACCESS_PAGE();
            String family = state.fonts().FONT();
            Font heading = new Font(family, Font.BOLD, Headroom.titleSize(state));
            int title = 0;
            for (Part part : Part.ALL) {
                int help = part.tab() == GeniesState.AccessTab.HOST ? TITLE_HELP_GAP + Explanation.SIZE : 0;
                title = Math.max(title, ViewPartsUtil.textWidth(heading, part.title().apply(words)) + help);
            }
            List<String> labels = Part.ALL.stream().map(part -> part.name().apply(words)).toList();
            // The flow grid leaves an outside gap on each side.
            int gutters = Look.CANAL + PAGE_LEFT + PAGE_RIGHT + 2 * PAGE_GAP + SCROLLBAR_ALLOWANCE;
            int spare = Headroom.pageWidth(state) - gutters - title - HEADER_GAP;
            if (spare >= ViewPartsUtil.pageSwitchWidth(family, labels, true)) return LABELLED;
            if (spare >= ViewPartsUtil.pageSwitchWidth(family, labels, false)) return ICONS;
            return STACKED;
        }
    }

    /// From this width of the page, the banner of changes not saved yet has its buttons beside
    /// its words: Discard and wake and Save and wake are the longest pair, some 300 units in
    /// German, and the words keep at least as much again.
    private static final int NOT_SAVED_IN_ONE_ROW_FROM = 760;
    /// The dot, the words, and the two buttons, in this order.
    private static final Layout NOT_SAVED_IN_ONE_ROW = notSavedLayout("[][grow][][]", "cell 0 0, aligny top, gaptop 6", "cell 1 0, growx, wmin 0", "cell 2 0, aligny center", "cell 3 0, aligny center");
    private static final Layout NOT_SAVED_BUTTONS_UNDER = notSavedLayout("[][grow][][]", "cell 0 0, aligny top, gaptop 6", "cell 1 0, span 3, growx, wmin 0", "cell 2 1", "cell 3 1");
    private static final Layout NOT_SAVED_ONE_UNDER_THE_OTHER = notSavedLayout("[][grow, fill]", "cell 0 0, aligny top, gaptop 6", "cell 1 0, growx, wmin 0", "cell 1 2", "cell 1 1");

    private static Layout notSavedLayout(String columns, String dot, String words, String undo, String save) {
        return
            Layout.mig(LayoutConstraint.of("fillx, ins 10 14 10 14, gap 10 8, hidemode 3"), LayoutConstraint.of(columns), LayoutConstraint.of(""))
            .withChildConstraints(MigAddConstraint.of(dot), MigAddConstraint.of(words), MigAddConstraint.of(undo), MigAddConstraint.of(save));
    }

    private static final int SAVING_IN_ONE_ROW_FROM = 560;
    private static final int BUTTONS_SIDE_BY_SIDE_FROM = 400;
    /// The mistake, Undo changes and Save, in this order.
    private static final Layout SAVING_IN_ONE_ROW = savingLayout("[grow][][]", "cell 0 0, growx, wmin 0", "cell 1 0", "cell 2 0");
    private static final Layout SAVING_UNDER_THE_MISTAKE = savingLayout("[grow][][]", "cell 0 0, span 3, growx, wmin 0", "cell 1 1", "cell 2 1");
    private static final Layout SAVING_ONE_UNDER_THE_OTHER = savingLayout("[grow, fill]", "cell 0 0, wmin 0", "cell 0 2", "cell 0 1");

    /// From this width of the page, the four parts of which web servers it may open stand in a
    /// row: with its longest part chosen, the row is 324 units wide in Spanish, the widest of the
    /// languages for it; the page adds 40 of padding around it, and the scroll bar 12 at most.
    private static final int PUBLISH_IN_A_ROW_FROM = 380;
    private static final int PORT_IN_ONE_LINE_FROM = 640;
    /// How wide the row that adds a port is when it is full, which its flow layout measures its
    /// width against.
    private static final int ADDING_FULL_WIDTH = 400;
    /// A port's name and its port in the sandbox, its link, the button that removes it, and the
    /// program serving it, in this order, which stand as the picture above shows.
    private static final Layout PORT_IN_ONE_LINE = portLayout("cell 1 0, growx, wmin 0", "cell 0 1, span 3, growx, wmin 0");
    private static final Layout PORT_IN_TWO_LINES = portLayout("cell 0 1, span 2, growx, wmin 0", "cell 0 2, span 3, growx, wmin 0");

    private static Layout portLayout(String link, String program) {
        return
            Layout.mig(LayoutConstraint.of("fillx, ins 6 12 6 8, gap 12 2, hidemode 3"), LayoutConstraint.of("[][grow][]"), LayoutConstraint.of(""))
            .withChildConstraints(
                MigAddConstraint.of("cell 0 0"), MigAddConstraint.of(link), MigAddConstraint.of("cell 2 0, right"), MigAddConstraint.of(program)
            );
    }

    private static Layout savingLayout(String columns, String mistake, String undo, String save) {
        return
            Layout.mig(LayoutConstraint.of("fillx, ins 0, gap 12, hidemode 3"), LayoutConstraint.of(columns), LayoutConstraint.of(""))
            .withChildConstraints(MigAddConstraint.of(mistake), MigAddConstraint.of(undo), MigAddConstraint.of(save));
    }

    final Var<GeniesState> state;
    /// The colours and the fonts of the state, and the colours alone.
    final Val<Theme> theme;
    final Val<Palette> palette;
    final Genies app;
    final Look look;

    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    final Var<Genie> genie;
    final Var<HostAccess> hostAccess;
    final Var<HostAccess.Rules> draft;
    private final Var<HostAccess.May> may;
    private final Var<HostAccess.Guards> guards;
    private final Var<String> readAllowlist;
    private final Var<String> changeAllowlist;
    private final Var<String> checkerInstructions;
    private final Var<HostAccess.Web> web;
    private final Var<HostAccess.Publish> publish;
    final Val<String> genieName;
    /// The words of the page, unlike [#checkerInstructions], which are the user's own.
    final Val<Lang.HostAccessPage> pageWords;
    private final Val<Lang.Header> headerWords;
    /// Whether the rules may be changed now: the genie sleeps, has a lamp, and nothing is on its way.
    final Val<Boolean> changeable;
    /// Whether a checker reads the instructions: not with the allowlists alone.
    private final Val<Boolean> checked;
    /// Whether the genie is awake, or on its way there or back: its lamp may have web servers open.
    final Val<Boolean> awake;
    /// The rows of the ports the lamp's file lists, and of the ones its agent opened this session.
    private final Val<Tuple<PortRow>> listedRows;
    private final Val<Tuple<PortRow>> openedRows;
    /// Whether a port's link stands beside its name, rather than under it.
    private final Val<Boolean> portInOneLine;
    /// The part of the page on show.
    private final Val<GeniesState.AccessTab> tab;
    /// The port the user types to add it to the list, before they add it.
    private final Var<String> newName = Var.of("");
    /// The network part of the Web part: the `[network]` table.
    private final NetworkPart network;
    /// The MCP part: the lamp's own MCP servers and their tokens.
    private final McpPart mcp;
    /// The AG-UI part, which alone holds a token just made, until it forgets it.
    private final AguiPart agui;
    /// The ACP part: what an editor that works with the genie may do.
    private final AcpPart acp;
    /// The model part: the genie's own model, or the app default.
    private final OwnModelPart ownModel;
    /// Where the user is. Navigation closes inline editors and masks any revealed token.
    private final Val<UUID> selectedGenie;
    private final Val<GeniesState.Page> selectedPage;
    private final Var<String> newPort = Var.of("");
    /// How host access works, which the `?` beside its title unfolds.
    private final Explanation howHostAccessWorks;

    HostAccessPage(Var<GeniesState> state, Genies app, Look look) {
        this.state = state;
        theme = Theme.of(state);
        palette = Theme.paletteOf(state);
        pageWords = Theme.langOf(state).viewAs(Lang.HostAccessPage.class, Lang::HOST_ACCESS_PAGE);
        headerWords = Theme.langOf(state).viewAs(Lang.Header.class, Lang::HEADER);
        this.app = app;
        this.look = look;
        genie           = state.zoomTo(GeniesState::genie, GeniesState::withGenie);
        hostAccess      = genie.zoomTo(Genie::hostAccess, Genie::withHostAccess);
        draft           = hostAccess.zoomTo(HostAccess::draft, HostAccess::withDraft);
        may             = draft.zoomTo(HostAccess.Rules::may, HostAccess.Rules::withMay);
        guards          = draft.zoomTo(HostAccess.Rules::guards, HostAccess.Rules::withGuards);
        readAllowlist   = draft.zoomTo(HostAccess.Rules::readAllowlist, HostAccess.Rules::withReadAllowlist);
        changeAllowlist = draft.zoomTo(HostAccess.Rules::changeAllowlist, HostAccess.Rules::withChangeAllowlist);
        checkerInstructions = draft.zoomTo(HostAccess.Rules::checkerInstructions, HostAccess.Rules::withCheckerInstructions);
        web             = draft.zoomTo(HostAccess.Rules::web, HostAccess.Rules::withWeb);
        publish         = web.zoomTo(HostAccess.Web::publish, HostAccess.Web::withPublish);
        genieName  = genie.viewAsString(Genie::name);
        changeable = genie.viewAs(Boolean.class, it -> asleep(it) && it.hostAccess().lamp() && !it.hostAccess().busy());
        checked    = guards.viewAs(Boolean.class, HostAccess.Guards::checks);
        awake      = genie.viewAs(Boolean.class, it -> !asleep(it));
        listedRows = genie.viewAs(Tuple.classTyped(PortRow.class), HostAccessPage::listed);
        openedRows = hostAccess.viewAs(Tuple.classTyped(PortRow.class), it ->
            it.openedThisSession().mapTo(PortRow.class, port -> new PortRow("", port.sandboxPort(), port.program(), Optional.of(port.link()), true))
        );
        portInOneLine = state.viewAs(Boolean.class, it -> columnWidth(Headroom.pageWidth(it)) >= PORT_IN_ONE_LINE_FROM);
        // A lamp from elsewhere has no model part, and shows the first part where the user's last one was it.
        tab = state.viewAs(GeniesState.AccessTab.class, it ->
            it.accessTab() == GeniesState.AccessTab.MODEL && it.genie().fromElsewhere() ? GeniesState.AccessTab.HOST : it.accessTab()
        );
        howHostAccessWorks = new Explanation(theme, palette,
            pageWords.viewAsString(Lang.HostAccessPage::HOW_HOST_ACCESS_WORKS), pageWords.viewAsString(Lang.HostAccessPage::FOLD_THE_EXPLANATION_AWAY));
        network = new NetworkPart(this);
        mcp = new McpPart(this);
        agui = new AguiPart(this);
        acp = new AcpPart(this);
        ownModel = new OwnModelPart(this);
        selectedGenie = state.viewAs(UUID.class, GeniesState::selected);
        selectedPage = state.viewAs(GeniesState.Page.class, GeniesState::page);
        Viewable.cast(selectedGenie).onChange(From.ALL, _ -> {
            closeEditors();
            newName.set(From.VIEW, "");
            newPort.set(From.VIEW, "");
            network.clearNewForward();
            agui.mask();
        });
        Viewable.cast(selectedPage).onChange(From.ALL, _ -> {
            closeEditors();
            agui.mask();
        });
        Viewable.cast(tab).onChange(From.ALL, _ -> {
            closeEditors();
            agui.mask();
        });
    }

    private void closeEditors() {
        network.close();
        mcp.close();
    }

    UIForButton<JButton> editButton(Runnable edit) {
        return button("✎").group(Skin.ICON_BUTTON)
            .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::EDIT_ENTRY))
            .isEnabledIf(changeable)
            .withStyle(theme, (now, it) -> it.padding(0, 6, 0, 6)
                .componentFont(f -> f.family(now.fonts().FONT()).size(14).color(now.palette().SUBTEXT())))
            .onClick(_ -> edit.run());
    }

    UIForAnySwing<?, ?> view(Val<Boolean> visible) {
        UIForPanel<JPanel> page =
            panel().withFlowLayout(UI.HorizontalAlignment.LEFT, PAGE_GAP, PAGE_GAP)
            .withMinSize(0, 0).withPrefSize(REFERENCE, 0)
            .withStyle(palette, (p, it) -> it
                .backgroundColor(p.TRANSPARENT())
                .padding(5 - Look.SEA_ABOVE, PAGE_LEFT, 28, PAGE_RIGHT)
            )
            .add(WHOLE, top());
        page = host(page, shows(GeniesState.AccessTab.HOST));
        page = web(page, shows(GeniesState.AccessTab.WEB));
        page = mcp(page, shows(GeniesState.AccessTab.MCP));
        page = agui(page, shows(GeniesState.AccessTab.AGUI));
        page = acp(page, shows(GeniesState.AccessTab.ACP));
        page = model(page, shows(GeniesState.AccessTab.MODEL));
        return
            scrollPane(conf -> conf.fitWidth(true)).group(Skin.PAGE).withEmptyBorder(0)
            .isVisibleIf(visible)
            .withHorizontalScrollBarPolicy(UI.Active.NEVER)
            .withVerticalScrollIncrement(24)
            .onResize(it ->
                state.update(From.VIEW, s -> s.withArea(it.getWidth(), it.getHeight()))
            )
            .add(Headroom.around(page));
    }

    /// Whether the page shows the part `tab`.
    Val<Boolean> shows(GeniesState.AccessTab tab) {
        return this.tab.viewAs(Boolean.class, it -> it == tab);
    }

    /// The host access, the part [GeniesState.AccessTab#HOST], added to `page` under its top, and
    /// shown while `shown` holds: what it may do and what guards it, the two allowlists, the
    /// checker instructions, and the row that saves them into the `[host_access]` table.
    private UIForPanel<JPanel> host(UIForPanel<JPanel> page, Val<Boolean> shown) {
        return
            page
            .add(WHOLE,
                box().withLayout(state.viewAs(Layout.class, it ->
                    Headroom.pageWidth(it) >= TIERS_SIDE_BY_SIDE_FROM
                            ? TIERS_SIDE_BY_SIDE
                            : TIERS_ONE_UNDER_THE_OTHER
                ))
                .isVisibleIf(shown)
                .add(whatItMayDo())
                .add(whatGuardsIt())
            )
            .add(ALLOWLIST,
                text(
                    pageWords.viewAsString(Lang.HostAccessPage::FOLDERS_IT_MAY_READ),
                    readAllowlist,
                    pageWords.viewAsString(Lang.HostAccessPage::ITS_READ_ALLOWLIST_ONE_FOLDER_PER_LINE_EACH_WITH_EVERYTHING_BELOW_IT),
                    Val.of(true),
                    ALLOWLIST_HEIGHT
                )
                .isVisibleIf(shown)
            )
            .add(ALLOWLIST,
                text(
                    pageWords.viewAsString(Lang.HostAccessPage::FOLDERS_IT_MAY_READ_AND_CHANGE),
                    changeAllowlist,
                    pageWords.viewAsString(Lang.HostAccessPage::ITS_CHANGE_ALLOWLIST_COMMANDS_START_IN_THESE_TOO),
                    Val.of(true),
                    ALLOWLIST_HEIGHT
                )
                .isVisibleIf(shown)
            )
            .add(INSTRUCTIONS,
                text(
                    pageWords.viewAsString(Lang.HostAccessPage::INSTRUCTIONS_FOR_THE_CHECKER),
                    checkerInstructions,
                    Viewable.of(String.class, checked, pageWords, (reads, words) ->
                        reads ? words.THE_CHECKER_IS_ANOTHER_AI_MODEL_OILLAMP_ASKS_IT_ABOUT_EVERY_REQUEST()
                              : words.UNUSED_WITH_THE_ALLOWLISTS_ALONE_NO_CHECKER_READS_THESE()
                    ),
                    checked,
                    INSTRUCTIONS_HEIGHT
                )
                .isVisibleIf(shown)
            )
            .add(WHOLE, saving(Part.of(GeniesState.AccessTab.HOST)).isVisibleIf(shown));
    }

    /// The web servers, the part [GeniesState.AccessTab#WEB], added to `page` under its top, and
    /// shown while `shown` holds: which ones it may publish, the ports its lamp lists and the
    /// ones its agent opened, and the row that saves them into the `[web]` table.
    private UIForPanel<JPanel> web(UIForPanel<JPanel> page, Val<Boolean> shown) {
        return
            page
            .add(COLUMN,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .isVisibleIf(shown)
                .add(WHOLE, network.internetAccess().withStyle(it -> it.paddingBottom(PAGE_GAP)))
                .add(WHOLE, network.rules().withStyle(it -> it.paddingBottom(PAGE_GAP)))
                .add(WHOLE, network.forwards())
            )
            .add(COLUMN,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .isVisibleIf(shown)
                .add(WHOLE, webServers().withStyle(it -> it.paddingBottom(PAGE_GAP)))
                .add(WHOLE, network.log())
            )
            .add(WHOLE, saving(Part.of(GeniesState.AccessTab.WEB)).isVisibleIf(shown));
    }

    /// The MCP servers, the part [GeniesState.AccessTab#MCP], added to `page` under its top, and
    /// shown while `shown` holds: what an MCP server is, the lamp's own servers and the row that
    /// saves them, and the user's servers for every lamp, which it only shows, last.
    private UIForPanel<JPanel> mcp(UIForPanel<JPanel> page, Val<Boolean> shown) {
        return
            page
            .add(WHOLE, UI.box("ins 0, fillx").isVisibleIf(shown).add("growx, wmin 0", mcp.whatItIs()))
            .add(COLUMN,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .isVisibleIf(shown)
                .add(WHOLE, mcp.own().withStyle(it -> it.paddingBottom(PAGE_GAP)))
                .add(WHOLE, saving(Part.of(GeniesState.AccessTab.MCP), HostAccessPage::columnWidth))
            )
            .add(COLUMN,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .isVisibleIf(shown)
                .add(WHOLE, mcp.forAllLamps())
            );
    }

    /// Whether other chat apps may talk to the genie, the part [GeniesState.AccessTab#AGUI],
    /// added to `page` under its top, and shown while `shown` holds: whether its server runs now,
    /// what AG-UI is, who may talk to it, the port, the tokens, the web pages and the names
    /// folded away under Advanced, and the row that saves them into the `[agui]` table.
    private UIForPanel<JPanel> agui(UIForPanel<JPanel> page, Val<Boolean> shown) {
        return
            page
            .add(WHOLE, agui.whatRunsNow().isVisibleIf(shown))
            .add(WHOLE, UI.box("ins 0, fillx").isVisibleIf(shown).add("growx, wmin 0", agui.whatItIs()))
            .add(NARROW_COLUMN,
                // As far down as the tokens' heading, which their flow layout sets off from the top.
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .withStyle(it -> it.paddingTop(8))
                .isVisibleIf(shown)
                .add(WHOLE, agui.whoMayTalkToIt().withStyle(it -> it.paddingBottom(PAGE_GAP)))
                .add(WHOLE, agui.port())
            )
            .add(WIDE_COLUMN,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
                .isVisibleIf(shown)
                .add(WHOLE, agui.tokens())
            )
            .add(WHOLE, agui.advanced().isVisibleIf(shown))
            .add(WHOLE, saving(Part.of(GeniesState.AccessTab.AGUI)).isVisibleIf(shown));
    }

    /// What an editor that works with the genie may do, the part [GeniesState.AccessTab#ACP],
    /// added to `page` under its top, and shown while `shown` holds: what ACP is, a setting for
    /// each value of the `[acp]` table, and the row that saves them into it.
    private UIForPanel<JPanel> acp(UIForPanel<JPanel> page, Val<Boolean> shown) {
        return
            page
            .add(WHOLE, UI.box("ins 0, fillx").isVisibleIf(shown).add("growx, wmin 0", acp.whatItIs()))
            .add(WHOLE, acp.mayConnect().isVisibleIf(shown))
            .add(SETTING, acp.whichConversations().isVisibleIf(shown))
            .add(SETTING, acp.maySendPictures().isVisibleIf(shown))
            .add(SETTING, acp.maySendFileContents().isVisibleIf(shown))
            .add(SETTING, acp.mayApproveHostAccess().isVisibleIf(shown))
            .add(REST_OF_THE_SETTINGS, acp.mayProvideMcpServers().isVisibleIf(shown))
            .add(WHOLE, saving(Part.of(GeniesState.AccessTab.ACP)).isVisibleIf(shown));
    }

    /// The model the genie answers with, the part [GeniesState.AccessTab#MODEL], added to `page`
    /// under its top, and shown while `shown` holds: whether it goes by the app default or has a
    /// model of its own, and, for its own, the card that sets it. Genies keeps it itself, so
    /// there is no row of saving, and it can be changed while the genie is awake.
    private UIForPanel<JPanel> model(UIForPanel<JPanel> page, Val<Boolean> shown) {
        UIForPanel<JPanel> above =
            page
            .add(WHOLE, UI.box("ins 0, fillx").isVisibleIf(shown).add("growx, wmin 0", ownModel.whatItIs()))
            .add(WHOLE, ownModel.choice().isVisibleIf(shown));
        return ownModel.card(above, shown);
    }

    private static boolean asleep(Genie genie) {
        return genie.phase() == Genie.Phase.ASLEEP || genie.phase() == Genie.Phase.BROKEN;
    }

    // ─── on top: what this is, and why it cannot be changed now ────────────────────────────

    /// Why the rules cannot be changed now, in a sentence; empty when they can.
    private static String locked(Genie genie, Lang.HostAccessPage words) {
        HostAccess access = genie.hostAccess();
        if (!access.read()) return words.READING_THE_HOST_ACCESS();
        if (!access.lamp()) return words.WAKE_IT_ONCE_FIRST_ITS_SETTINGS_ARE_KEPT_IN_ITS_LAMP(genie.name());
        if (!asleep(genie)) return words.SEND_IT_TO_SLEEP_TO_CHANGE_THESE(genie.name());
        return "";
    }

    private UIForAnySwing<?, ?> top() {
        Val<String> lockedBecause = Viewable.of(String.class, genie, pageWords, HostAccessPage::locked);
        Val<String> problem = Viewable.of(String.class, hostAccess, pageWords, (it, page) -> it.problem().map(why -> why.words(page.lang())).orElse(""));
        Val<Boolean> onHost = shows(GeniesState.AccessTab.HOST);
        Val<HeaderFit> headerFit = state.viewAs(HeaderFit.class, HeaderFit::at);
        return
            box("fill, wrap 1, ins 0, gap 8, hidemode 3", "[grow]")
            // The title, and the explanation that unfolds under it, with no gap of its own
            // between them: the explanation brings its own as it opens.
            .add("growx, wmin 0",
                box("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
                .add("growx, wmin 0",
                    box().withLayout(headerFit.viewAs(Layout.class, fit ->
                        fit == HeaderFit.STACKED ? TITLE_BELOW_TABS : TITLE_BESIDE_TABS
                    ))
                    .add(
                        box("ins 0, gap " + TITLE_HELP_GAP + ", hidemode 3")
                        .add(Headroom.title(label(Viewable.of(String.class, tab, pageWords, (it, page) -> Part.of(it).title().apply(page))), state))
                        .add("aligny center", howHostAccessWorks.button().isVisibleIf(onHost))
                    )
                    .add(tabs(headerFit.viewAs(Boolean.class, fit -> fit == HeaderFit.LABELLED)))
                )
                .add("growx, wmin 0", explanation().isVisibleIf(onHost))
            )
            .add("growx, wmin 0", experimental().isVisibleIf(onHost))
            // As loud as the banner of a request for permission: the user should not have to
            // find out by typing that nothing they type is kept.
            .add("growx, wmin 0",
                panel("fill, ins 10 14 10 14, gap 10", "[][grow]")
                .isVisibleIf(Viewable.of(Boolean.class, lockedBecause, shows(GeniesState.AccessTab.MODEL), (why, onModel) -> !why.isEmpty() && !onModel))
                .withStyle(palette, (p, it) -> it
                    .backgroundColor(p.YOURS())
                    .borderRadius(12)
                    .borderAt(UI.Edge.LEFT, 3, p.BRASS())
                )
                .add("top, gaptop 2",
                    label("")
                    .withStyle(palette, (p, it) -> it
                        .icon(SignSvgUtil.sign(SignSvgUtil.SLEEP, p.BRASS(), p))
                    )
                )
                .add("growx, wmin 0",
                    ViewPartsUtil.wrapped(theme, lockedBecause, Palette::TEXT, Val.of(true))
                )
            )
            .add("growx, wmin 0", notSaved())
            .add("growx, wmin 0",
                ViewPartsUtil.wrapped(theme, problem, Palette::TROUBLE, problem.viewAs(Boolean.class, it -> !it.isEmpty()))
            );
    }

    // ─── not saved yet ─────────────────────────────────────────────────────────────────────

    /// What the banner of changes not saved yet says, and offers, by where the genie is.
    private enum Unsaved {
        /// Nothing to say: the page shows what the lamp has.
        NONE,
        /// The genie sleeps: Undo changes, Save.
        ASLEEP,
        /// The user asked it to wake: Discard and wake, Save and wake.
        WAKE_WAITS,
        /// It is awake, or on its way: Undo changes alone, as nothing can be saved now.
        AWAKE
    }

    private static Unsaved unsaved(Genie genie) {
        HostAccess access = genie.hostAccess();
        if (access.unsaved().isEmpty()) return Unsaved.NONE;
        if (!asleep(genie)) return Unsaved.AWAKE;
        return access.wakeWaits() ? Unsaved.WAKE_WAITS : Unsaved.ASLEEP;
    }

    /// The parts with changes not saved yet, by the names of their buttons, in a row.
    private static String unsavedParts(HostAccess access, Lang.HostAccessPage words) {
        return words.AND(access.unsaved().stream().map(tab -> Part.of(tab).name().apply(words)).toList());
    }

    /// A banner over every part of the page while any part has changes not saved yet, as loud as
    /// the one that says why nothing can be changed: the user should not find out by waking the
    /// genie that their changes were never written. It names the parts, saves them all at once,
    /// or undoes them; and when the user asked the genie to wake meanwhile, which it waits to do,
    /// it wakes it with them or without them. Each part's own row of saving stays at its foot.
    ///
    /// Its buttons stand beside its words on a wide page, under them on a narrower one, and one
    /// under the other on a page too narrow for both side by side:
    ///
    ///     from NOT_SAVED_IN_ONE_ROW_FROM       [● Not saved yet ………………………  Undo changes  Save]
    ///     from BUTTONS_SIDE_BY_SIDE_FROM       [● Not saved yet ……………………………………………………]
    ///                                          [                       Undo changes  Save]
    ///     narrower still                       [● Not saved yet ……………………………]
    ///                                          [            Save               ]
    ///                                          [        Undo changes           ]
    private UIForPanel<JPanel> notSaved() {
        Val<Unsaved> shown = genie.viewAs(Unsaved.class, HostAccessPage::unsaved);
        Val<String> says = Viewable.of(String.class, genie, pageWords, (it, words) -> {
            String parts = unsavedParts(it.hostAccess(), words);
            return switch (unsaved(it)) {
                case NONE -> "";
                case ASLEEP -> words.YOUR_CHANGES_TO_LIVE_ON_THIS_PAGE_ONLY(parts, it.name());
                case WAKE_WAITS -> words.IT_WAITS_TO_WAKE_UNTIL_YOU_SAVE_OR_DISCARD(parts, it.name());
                case AWAKE -> words.IT_WOKE_WITHOUT_YOUR_CHANGES_TO(parts, it.name());
            };
        });
        Val<String> mistake = Viewable.of(String.class, hostAccess, Theme.langOf(state), (it, lang) -> it.unsavedMistake().map(wrong -> wrong.words(lang)).orElse(""));
        Val<Boolean> canSave = Viewable.of(Boolean.class, changeable, mistake, (can, wrong) -> can && wrong.isEmpty());
        Val<Boolean> asleepNow = shown.viewAs(Boolean.class, it -> it != Unsaved.AWAKE);
        Val<Boolean> busy = hostAccess.viewAs(Boolean.class, HostAccess::busy);
        Val<Layout> layout = state.viewAs(Layout.class, it -> {
            int width = Headroom.pageWidth(it);
            if (width >= NOT_SAVED_IN_ONE_ROW_FROM) return NOT_SAVED_IN_ONE_ROW;
            if (width >= BUTTONS_SIDE_BY_SIDE_FROM) return NOT_SAVED_BUTTONS_UNDER;
            return NOT_SAVED_ONE_UNDER_THE_OTHER;
        });
        return
            panel().withLayout(layout)
            .isVisibleIf(shown.viewAs(Boolean.class, it -> it != Unsaved.NONE))
            .withStyle(palette, (p, it) -> it
                .backgroundColor(p.YOURS())
                .borderRadius(12)
                .borderAt(UI.Edge.LEFT, 3, p.FLAME())
            )
            .add(ViewPartsUtil.dot(palette.viewAs(Color.class, Palette::FLAME), 8))
            .add(
                box("fillx, wrap 1, ins 0, gap 2, hidemode 3", "[grow]")
                .add("growx, wmin 0", ViewPartsUtil.words(theme, pageWords.viewAsString(Lang.HostAccessPage::NOT_SAVED_YET), 13, 2f, Palette::TEXT))
                .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, says, Palette::TEXT, Val.of(true)))
                .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, mistake, Palette::TROUBLE, Viewable.of(Boolean.class, mistake, asleepNow, (wrong, can) -> can && !wrong.isEmpty())))
            )
            .add(
                button(Viewable.of(String.class, shown, pageWords, (it, words) -> it == Unsaved.WAKE_WAITS ? words.DISCARD_AND_WAKE() : words.UNDO_CHANGES()))
                .group(Skin.QUIET_BUTTON)
                .isEnabledIf(hostAccess.viewAs(Boolean.class, it -> !it.busy()))
                .onClick(_ -> {
                    closeEditors();
                    if (unsaved(genie.get()) == Unsaved.WAKE_WAITS) app.discardAndWake(selected());
                    else hostAccess.update(From.VIEW, HostAccess::withoutChanges);
                })
            )
            .add(
                button(Viewable.of(String.class, Viewable.of(Unsaved.class, shown, busy, (it, saving) -> saving ? Unsaved.NONE : it), pageWords, (it, words) -> switch (it) {
                    case NONE -> words.SAVING();
                    case WAKE_WAITS -> words.SAVE_AND_WAKE();
                    case ASLEEP, AWAKE -> words.SAVE();
                }))
                .group(Skin.FLAME_BUTTON)
                .isVisibleIf(asleepNow)
                .isEnabledIf(canSave)
                .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::SAVE_EVERY_PART_WITH_CHANGES))
                .withStyle(Themed.of(canSave, theme), (themed, it) -> themed.item() ? it
                    : it.backgroundColor(themed.palette().RAISED()).foregroundColor(themed.palette().SUBTEXT())
                        .componentFont(f -> f.color(themed.palette().SUBTEXT())).cursor(UI.Cursor.DEFAULT))
                .onClick(_ -> app.saveAllAccess(selected()))
            );
    }

    // ─── the tabs: which part of the lamp the page shows ───────────────────────────────────

    /// The buttons keep their tooltips and dirty markers when their labels no longer fit.
    private UIForAnySwing<?, ?> tabs(Val<Boolean> labelled) {
        UIForBox<JBox> well = ViewPartsUtil.pageSwitch(palette);
        for (Part part : Part.ALL) well = well.add(tab(part, labelled));
        return well;
    }

    private UIForButton<JButton> tab(Part part, Val<Boolean> labelled) {
        Val<Boolean> changed = hostAccess.viewAs(Boolean.class, part.changed()::test);
        Val<String> name = pageWords.viewAsString(part.name());
        Val<String> text = Viewable.of(String.class, labelled, name, (show, word) -> show ? word : "");
        // The model part is not for a lamp from elsewhere, whose own configuration names its model.
        Val<Boolean> offered = part.tab() == GeniesState.AccessTab.MODEL ? genie.viewAs(Boolean.class, it -> !it.fromElsewhere()) : Val.of(true);
        return ViewPartsUtil.pageSwitchButton(theme, text, part.sign(), shows(part.tab()), changed, true)
            .isVisibleIf(offered)
            .peek(it -> it.getAccessibleContext().setAccessibleName(name.get()))
            .onView(Viewable.cast(name), it -> it.getComponent().getAccessibleContext().setAccessibleName(name.get()))
            .withTooltip(Viewable.of(String.class, changed, pageWords, (dirty, page) ->
                dirty ? page.NOT_SAVED_YET(part.what().apply(page)) : part.what().apply(page)
            ))
            .onClick(_ -> state.update(From.VIEW, it -> it.withAccessTab(part.tab())));
    }

    /// A part of the page, each behind a button of its own: its sign, its name on its button,
    /// its title, what its button says to a pointer that rests on it, and what its row of saving
    /// needs: whether it has changes, its mistake, undoing its changes, and saving it. A part is
    /// one line here, and its own method of the page, which adds what it shows.
    private record Part(
        GeniesState.AccessTab tab,
        String sign,
        Function<Lang.HostAccessPage, String> name,
        Function<Lang.HostAccessPage, String> title,
        Function<Lang.HostAccessPage, String> what,
        Predicate<HostAccess> changed,
        Function<HostAccess.Rules, Optional<HostAccess.Mistake>> mistake,
        UnaryOperator<HostAccess> undo,
        BiConsumer<Genies, UUID> save
    ) {
        /// Every part, in the order of their buttons.
        static final List<Part> ALL = List.of(
            new Part(GeniesState.AccessTab.HOST, SignSvgUtil.HOST_ACCESS, Lang.HostAccessPage::HOST, Lang.HostAccessPage::HOST_ACCESS, Lang.HostAccessPage::HOST_ACCESS_WHAT_THE_GENIE_MAY_DO_ON_THIS_COMPUTER, HostAccess::hostAccessChanged, HostAccess.Rules::hostAccessMistake, HostAccess::withoutHostAccessChanges, Genies::saveHostAccess),
            new Part(GeniesState.AccessTab.WEB, SignSvgUtil.WEB, Lang.HostAccessPage::WEB, Lang.HostAccessPage::WEB_ACCESS, Lang.HostAccessPage::WEB_ACCESS_WHERE_ITS_SANDBOX_MAY_CONNECT_TO_AND_WHICH_WEB_SERVERS_YOUR_BROWSER_MAY_OPEN, HostAccess::webChanged, HostAccess.Rules::webMistake, HostAccess::withoutWebChanges, Genies::saveWeb),
            new Part(GeniesState.AccessTab.MCP, SignSvgUtil.MCP, Lang.HostAccessPage::MCP, Lang.HostAccessPage::MCP_SERVERS, Lang.HostAccessPage::MCP_SERVERS_TOOLS_FROM_SERVICES_ELSEWHERE, HostAccess::mcpChanged, HostAccess.Rules::mcpMistake, HostAccess::withoutMcpChanges, Genies::saveMcp),
            new Part(GeniesState.AccessTab.AGUI, SignSvgUtil.AGUI, Lang.HostAccessPage::AG_UI, Lang.HostAccessPage::AG_UI, Lang.HostAccessPage::AG_UI_OTHER_CHAT_APPS_THAT_TALK_TO_THE_GENIE, HostAccess::aguiChanged, HostAccess.Rules::aguiMistake, HostAccess::withoutAguiChanges, Genies::saveAgui),
            // oillamp takes whatever the part can say, so it never has a mistake.
            new Part(GeniesState.AccessTab.ACP, SignSvgUtil.ACP, Lang.HostAccessPage::ACP, Lang.HostAccessPage::CODE_EDITORS, Lang.HostAccessPage::ACP_EDITORS_THAT_WORK_WITH_THE_GENIE, HostAccess::acpChanged, _ -> Optional.empty(), HostAccess::withoutAcpChanges, Genies::saveAcp),
            // Genies keeps it itself: nothing to save, so it never has changes, a mistake, or anything to undo.
            new Part(GeniesState.AccessTab.MODEL, SignSvgUtil.MODEL, Lang.HostAccessPage::MODEL, Lang.HostAccessPage::MODEL, Lang.HostAccessPage::MODEL_WHICH_MODEL_THE_GENIE_ANSWERS_WITH, _ -> false, _ -> Optional.empty(), UnaryOperator.identity(), (_, _) -> { })
        );

        static Part of(GeniesState.AccessTab tab) {
            return ALL.stream().filter(it -> it.tab() == tab).findFirst().orElseThrow();
        }
    }

    private UIForPanel<JPanel> experimental() {
        return
            panel("fill, ins 8 14 8 14, gap 10", "[][grow]")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TROUBLE_WASH()).borderRadius(12))
            .add("top", label("⚠").withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(14).color(now.palette().TROUBLE()))))
            .add("growx, wmin 0",
                ViewPartsUtil.wrapped(
                    theme,
                    pageWords.viewAsString(Lang.HostAccessPage::EXPERIMENTAL_NEVER_ALLOW_ANYTHING_ON_A_COMPUTER_WITH_SENSITIVE_DATA),
                    Palette::TEXT,
                    Val.of(true)
                )
            );
    }

    // ─── what it all means ─────────────────────────────────────────────────────────────────

    /// How a request goes from the genie to this computer, along the chain of guards, in their
    /// order: the explanation the `?` beside the host access's title unfolds.
    private UIForBox<JBox> explanation() {
        return
            howHostAccessWorks.panel(List.of(
                Explanation.Paragraph.heading(pageWords.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                Explanation.Paragraph.strong(pageWords.viewAsString(Lang.HostAccessPage::A_REQUEST_THE_ALLOWLISTS_THE_CHECKER_YOU_WHERE_ASKED_IT_HAPPENS)),
                Explanation.Paragraph.plain(pageWords.viewAsString(Lang.HostAccessPage::THE_ALLOWLISTS_ARE_CHECKED_BY_OILLAMP_ITSELF)),
                Explanation.Paragraph.plain(Viewable.of(String.class, pageWords, genieName, Lang.HostAccessPage::THE_CHECKER_IS_ANOTHER_AI_MODEL_IT_SEES_YOUR_INSTRUCTIONS_AND_WHAT_THE_GENIE_DOES)),
                Explanation.Paragraph.plain(pageWords.viewAsString(Lang.HostAccessPage::WHEN_YOU_ARE_ASKED_THE_QUESTION_APPEARS_AT_THE_TOP_OF_THE_GENIES_PAGES)),
                Explanation.Paragraph.plain(pageWords.viewAsString(Lang.HostAccessPage::A_COMMAND_ONCE_ALLOWED_IS_NOT_FENCED_BY_THE_ALLOWLISTS_BEYOND_WHERE_IT_STARTS))
            ));
    }

    // ─── what it may do, and what guards it ────────────────────────────────────────────────

    /// What it may do: its heading, a switch of the four steps of the ladder, each saying what it
    /// means to a pointer that rests on it, and what the chosen one means under it.
    private UIForAnySwing<?, ?> whatItMayDo() {
        return
            choice(
                Viewable.of(String.class, pageWords, genieName, (page, name) -> page.WHAT_MAY_IT_DO_ON_THIS_COMPUTER(name.toUpperCase(Locale.ROOT))),
                Arrays.stream(HostAccess.May.values())
                    .map(it -> ViewPartsUtil.Choice.of(
                        it,
                        pageWords.viewAsString(page -> name(it, page)),
                        Viewable.of(String.class, pageWords, genieName, (page, name) -> meaning(it, page, name))
                    ))
                    .toList(),
                may,
                MAY_IN_A_ROW_FROM,
                Viewable.of(String.class, genie, pageWords, (it, page) -> meaning(it.hostAccess().draft().may(), page, it.name()))
            );
    }

    private static String name(HostAccess.May may, Lang.HostAccessPage words) {
        return switch (may) {
            case NOTHING -> words.NOTHING();
            case READ -> words.READ();
            case READ_CHANGE -> words.READ_AND_CHANGE();
            case READ_CHANGE_RUN -> words.READ_CHANGE_AND_RUN_COMMANDS();
        };
    }

    /// What choosing a step of what it may do means, for the genie called `genie`.
    private static String meaning(HostAccess.May may, Lang.HostAccessPage words, String genie) {
        return switch (may) {
            case NOTHING -> words.IT_HAS_NO_TOOLS_TO_REACH_THIS_COMPUTER(genie);
            case READ -> words.IT_MAY_LIST_FOLDERS_READ_FILES_AND_COPY_ONE_INTO_ITS_SANDBOX();
            case READ_CHANGE -> words.IT_MAY_ALSO_WRITE_AND_EDIT_FILES_COPY_ITS_WORK_OVER_AND_OPEN_A_WEB_PAGE();
            case READ_CHANGE_RUN -> words.IT_MAY_ALSO_RUN_COMMANDS_WHICH_CAN_DO_ANYTHING_YOU_CAN();
        };
    }

    /// What guards each request: its heading, a switch of the three links of the chain, what the
    /// chosen one means, and, while commands would run with nothing but the allowlists in their
    /// way, a warning nobody can miss. The page still saves it: it is the user's computer.
    private UIForAnySwing<?, ?> whatGuardsIt() {
        Val<Boolean> unchecked = draft.viewAs(Boolean.class, HostAccess.Rules::runsCommandsUnchecked);
        return
            choice(
                pageWords.viewAsString(Lang.HostAccessPage::WHAT_GUARDS_EACH_REQUEST),
                Arrays.stream(HostAccess.Guards.values())
                    .map(it -> ViewPartsUtil.Choice.of(it, pageWords.viewAsString(page -> name(it, page)), pageWords.viewAsString(page -> meaning(it, page))))
                    .toList(),
                guards,
                GUARDS_IN_A_ROW_FROM,
                Viewable.of(String.class, guards, pageWords, HostAccessPage::meaning)
            )
            .add(
                warning(
                    pageWords.viewAsString(Lang.HostAccessPage::COMMANDS_RUN_UNCHECKED),
                    Viewable.of(String.class, pageWords, genieName, Lang.HostAccessPage::NOTHING_JUDGES_A_COMMAND_AND_NOBODY_ASKS_YOU),
                    unchecked
                )
            );
    }

    /// A warning nobody can miss, about a setting the page still saves: a few loud words, and
    /// what they mean.
    UIForPanel<JPanel> warning(Val<String> title, Val<String> says, Val<Boolean> shown) {
        return
            panel("fill, wrap 2, ins 12 14 12 14, gap 10 4", "[][grow]")
            .isVisibleIf(shown)
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TROUBLE_WASH()).border(2, p.TROUBLE()).borderRadius(12))
            .add("top, spany 2", label("⚠").withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(20).color(now.palette().TROUBLE()))))
            .add("growx, wmin 0", ViewPartsUtil.words(theme, title, 13, 2f, Palette::TROUBLE))
            .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, says, Palette::TEXT, Val.of(true)));
    }

    private static String name(HostAccess.Guards guards, Lang.HostAccessPage words) {
        return switch (guards) {
            case ALLOWLISTS -> words.ALLOWLISTS();
            case ALLOWLISTS_CHECKER -> words.ALLOWLISTS_AND_CHECKER();
            case ALLOWLISTS_CHECKER_USER -> words.ALLOWLISTS_CHECKER_AND_YOU();
        };
    }

    /// What choosing a link of the chain of guards means.
    private static String meaning(HostAccess.Guards guards, Lang.HostAccessPage words) {
        return switch (guards) {
            case ALLOWLISTS -> words.ONLY_THE_ALLOWLISTS_NO_MODEL_JUDGES_AND_NOBODY_ASKS_YOU();
            case ALLOWLISTS_CHECKER -> words.THEN_THE_CHECKER_ANOTHER_AI_MODEL_ALLOWS_OR_REFUSES_EACH_REQUEST();
            case ALLOWLISTS_CHECKER_USER -> words.THEN_YOU_ABOUT_EVERY_COMMAND_AND_A_PATH_OUTSIDE_THE_ALLOWLISTS();
        };
    }

    /// A choice of the page: its heading, a switch of parts, and what the chosen part means, one
    /// under the other. The parts stand in a row on a page at least `inARowFrom` wide, and one
    /// under the other, as wide as the page, on a narrower one.
    <T> UIForBox<JBox> choice(Val<String> heading, List<ViewPartsUtil.Choice<T>> choices, Var<T> chosen, int inARowFrom, Val<String> meaning) {
        return choice(section(heading, Val.of(true)), choices, chosen, inARowFrom, meaning);
    }

    /// A choice as [#choice(Val, List, Var, int, Val)], under a `heading` of its own, such as one
    /// with a `?` that explains it.
    <T> UIForBox<JBox> choice(UIForAnySwing<?, ?> heading, List<ViewPartsUtil.Choice<T>> choices, Var<T> chosen, int inARowFrom, Val<String> meaning) {
        return choice(heading, choices, chosen, inARowFrom, meaning, IntUnaryOperator.identity());
    }

    /// A choice as [#choice(UIForAnySwing, List, Var, int, Val)], its parts in a row from the
    /// width `widthOf` gives for the page's: the page's own, or that of the column it stands in.
    <T> UIForBox<JBox> choice(UIForAnySwing<?, ?> heading, List<ViewPartsUtil.Choice<T>> choices, Var<T> chosen, int inARowFrom, Val<String> meaning, IntUnaryOperator widthOf) {
        Val<Boolean> inARow = state.viewAs(Boolean.class, it -> widthOf.applyAsInt(Headroom.pageWidth(it)) >= inARowFrom);
        return
            box().withLayout(inARow.viewAs(Layout.class, it -> it ? PARTS_IN_A_ROW : PARTS_ONE_UNDER_THE_OTHER))
            .add(heading)
            .add(ViewPartsUtil.oneOf(theme, choices, chosen, changeable, inARow, it -> chosen.set(From.VIEW, it)))
            .add(ViewPartsUtil.note(theme, meaning, Val.of(true)));
    }

    /// The heading, the switch and what the chosen part means, and a warning that may follow them. The
    /// switch is as wide as its parts while they stand in a row, and as wide as the page while
    /// they stand one under the other.
    private static final Layout PARTS_IN_A_ROW = Layout.mig(
        LayoutConstraint.of("fillx, wrap 1, ins 0, gap 8, hidemode 3"), LayoutConstraint.of("[grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of(""), MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0, gaptop 4"));
    private static final Layout PARTS_ONE_UNDER_THE_OTHER = Layout.mig(
        LayoutConstraint.of("fillx, wrap 1, ins 0, gap 8, hidemode 3"), LayoutConstraint.of("[grow]"), LayoutConstraint.of("")
    ).withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0, gaptop 4"));

    // ─── which web servers the browser may open ────────────────────────────────────────────

    /// Which web servers it may publish: a switch of the four steps of the ladder, each saying
    /// what it means to a pointer that rests on it, and what the chosen one means under it. Then
    /// the ports the lamp's file lists, and, while the genie is awake, the ones its agent opened.
    private UIForBox<JBox> webServers() {
        Val<Boolean> listedNone = listedRows.viewAs(Boolean.class, Tuple::isEmpty);
        Val<Boolean> openedNone = openedRows.viewAs(Boolean.class, Tuple::isEmpty);
        return
            box().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
            .withPrefSize(REFERENCE, 0)
            .add(WHOLE,
                choice(
                    pageWords.viewAsString(Lang.HostAccessPage::WHICH_WEB_SERVERS_IN_ITS_SANDBOX_MAY_YOUR_BROWSER_OPEN),
                    Arrays.stream(HostAccess.Publish.values())
                        .map(it -> ViewPartsUtil.Choice.of(
                            it,
                            pageWords.viewAsString(page -> name(it, page)),
                            Viewable.of(String.class, pageWords, genieName, (page, name) -> meaning(it, page, name))
                        ))
                        .toList(),
                    publish,
                    PUBLISH_IN_A_ROW_FROM,
                    Viewable.of(String.class, genie, pageWords, (it, page) -> meaning(it.hostAccess().draft().web().publish(), page, it.name()))
                )
            )
            .add(WHOLE,
                box().withFlowLayout(HorizontalAlignment.LEFT, 0, 8)
                .add(WHOLE,
                    box("ins 2 0 0 0, fillx")
                    .add("growx, wmin 0", section(pageWords.viewAsString(Lang.HostAccessPage::LISTED_IN_ITS_LAMP), Val.of(true)))
                )
                .add(WHOLE,
                    ports(listedRows, pageWords.viewAsString(Lang.HostAccessPage::NOTHING_IS_LISTED), listedNone)
                    .add(WHOLE,
                        adding().isVisibleIf(awake.viewAs(Boolean.class, it -> !it))
                    )
                )
                .add(WHOLE,
                    ViewPartsUtil.note(
                        theme,
                        Viewable.of(String.class, genie, pageWords, (it, page) -> asleep(it)
                            ? page.EACH_A_NAME_AND_ITS_PORT_IN_THE_SANDBOX_PUBLISHED_EACH_TIME_IT_WAKES(it.name())
                            : page.PUBLISHED_AS_IT_WOKE_EACH_PORT_IN_THE_SANDBOX_AND_THE_LINK_THAT_OPENS_IT(it.name())
                        ),
                        Val.of(true)
                    )
                )
                // What the agent opened is not a setting, and is not greyed with them.
                .add(WHOLE,
                    box("ins 2 0 0 0, fillx")
                    .isVisibleIf(awake)
                    .add("growx, wmin 0", heading(pageWords.viewAsString(Lang.HostAccessPage::OPENED_THIS_SESSION), Val.of(true)))
                )
                .add(WHOLE,
                    ports(openedRows, pageWords.viewAsString(Lang.HostAccessPage::NOTHING_WAS_OPENED_YET), openedNone)
                    .isVisibleIf(awake)
                )
                .add(WHOLE,
                    ViewPartsUtil.note(
                        theme,
                        Viewable.of(String.class, pageWords, genieName, Lang.HostAccessPage::WEB_SERVERS_IT_STARTED_SINCE_IT_WOKE_WITH_THE_PROGRAM_SERVING_EACH),
                        awake
                    )
                )
            );
    }

    private static String name(HostAccess.Publish publish, Lang.HostAccessPage words) {
        return switch (publish) {
            case OFF -> words.NONE();
            case LISTED -> words.LISTED();
            case ASK -> words.ASK();
            case ANY -> words.ANY();
        };
    }

    /// What choosing a step of which web servers it may open means, for the genie called `genie`.
    private static String meaning(HostAccess.Publish publish, Lang.HostAccessPage words, String genie) {
        return switch (publish) {
            case OFF -> words.YOUR_BROWSER_OPENS_NOTHING_IN_ITS_SANDBOX_WHATEVER_IS_LISTED(genie);
            case LISTED -> words.THE_PORTS_LISTED_BELOW_EACH_TIME_IT_WAKES_AND_NO_OTHERS(genie);
            case ASK -> words.THE_LISTED_PORTS_AND_EACH_WEB_SERVER_IT_STARTS_ONCE_YOU_ALLOW_IT(genie);
            case ANY -> words.THE_LISTED_PORTS_AND_EVERY_WEB_SERVER_IT_STARTS_UNASKED(genie);
        };
    }

    /// The rows of the ports the lamp's file lists. While the genie sleeps, the ones the page
    /// shows, which the user may change; while it is awake, the ones its lamp woke with, each
    /// with its link while the lamp published it.
    private static Tuple<PortRow> listed(Genie genie) {
        HostAccess access = genie.hostAccess();
        if (asleep(genie))
            return access.draft().web().ports().mapTo(PortRow.class, port -> new PortRow(port.name(), port.sandboxPort(), "", Optional.empty(), false));
        return access.saved().web().ports().mapTo(PortRow.class, port ->
            new PortRow(port.name(), port.sandboxPort(), "", access.published(port).map(HostAccess.WebPort::link), true)
        );
    }

    /// One row of a list of ports.
    ///
    /// @param name        what the lamp's file lists it as; empty for a port the agent opened,
    ///                    which its program says better than the name the lamp gave it
    /// @param sandboxPort its port in the sandbox
    /// @param program     what serves a port the agent opened, when the lamp could tell
    /// @param link        where this computer's browser opens it, while it is open
    /// @param lit         whether the genie's lamp is lit: then a listed port without a link is
    ///                    not published, and none can be removed
    private record PortRow(String name, int sandboxPort, String program, Optional<URI> link, boolean lit) {}

    /// A list of ports, in a well, as the texts are: raised while what is in it can be changed,
    /// and sunk into the page otherwise. Says `empty` while there are none.
    private UIForPanel<JPanel> ports(Val<Tuple<PortRow>> rows, Val<String> empty, Val<Boolean> none) {
        Val<Boolean> raised = Viewable.of(Boolean.class, changeable, awake, (can, lit) -> can && !lit);
        return
            panel().withFlowLayout(HorizontalAlignment.LEFT, 0, 0)
            .withStyle(Themed.of(raised, theme), (themed, it) -> {
                Palette p = themed.palette();
                return it
                    .padding(4, 0, 4, 0)
                    .backgroundColor(themed.item() ? p.RAISED() : p.SMOKE())
                    .border(1, themed.item() ? p.BORDER() : p.SMOKE())
                    .borderRadius(12);
            })
            .add(WHOLE,
                box("ins 4 12 4 12, fillx")
                .isVisibleIf(none)
                .add("growx, wmin 0", ViewPartsUtil.note(theme, empty, Val.of(true)))
            )
            .add(WHOLE,
                panel("fillx, wrap 1, ins 0, gap 0", "[grow]")
                .withMinSize(0, 0)
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .addAll("growx, wmin 0", rows, row -> UI.of(UI.use(look, () -> portRow(row).get(JPanel.class))))
            );
    }

    /// A port: its name, its port in the sandbox, and its link while it is open, or that it is
    /// not published while the lamp is lit; the program serving it, when known; and, while the
    /// genie sleeps, the button that removes it from the list.
    private UIForPanel<JPanel> portRow(PortRow row) {
        return
            panel().withLayout(portInOneLine.viewAs(Layout.class, it -> it ? PORT_IN_ONE_LINE : PORT_IN_TWO_LINES))
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add(
                box("ins 0, gap 12, hidemode 3")
                .add(
                    label(row.name()).isVisibleIf(!row.name().isEmpty())
                    .withStyle(Themed.of(changeable, theme), (themed, it) -> it.componentFont(f -> f
                        .family(themed.fonts().MONO()).size(12)
                        .color(row.lit() || themed.item() ? themed.palette().TEXT() : ViewPartsUtil.dim(themed.palette().SUBTEXT()))
                    ))
                )
                .add(label(String.valueOf(row.sandboxPort())).withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT()))))
            )
            .add(link(row))
            .add(
                button("×").group(Skin.ICON_BUTTON)
                .isVisibleIf(!row.lit())
                .isEnabledIf(changeable)
                .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::REMOVE_IT_FROM_THE_LIST))
                .withStyle(theme, (now, it) -> it.padding(0, 6, 0, 6).componentFont(f -> f.family(now.fonts().FONT()).size(14).color(now.palette().SUBTEXT())))
                .onClick(_ -> web.update(From.VIEW, it -> it.without(new HostAccess.ListedPort(row.name(), row.sandboxPort()))))
            )
            .add(
                label(row.program()).isVisibleIf(!row.program().isEmpty())
                .withTooltip(row.program())
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(11).color(now.palette().SUBTEXT())))
            );
    }

    /// Where the port leads on this computer, which opens it in the browser; or, for a listed
    /// port the lamp did not publish, that it is not. Nothing while the lamp is out.
    private UIForAnySwing<?, ?> link(PortRow row) {
        if (row.link().isPresent()) {
            URI link = row.link().get();
            return
                box("ins 0, gap 8")
                .add(label("→").withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().SUBTEXT()))))
                .add("wmin 0",
                    ViewPartsUtil.link(theme, Val.of(link.toString()))
                    .withTooltip(headerWords.viewAsString(Lang.Header::OPEN_IT_IN_YOUR_BROWSER))
                    .onClick(_ -> app.openInBrowser(link))
                );
        }
        return
            box("ins 0")
            .isVisibleIf(row.lit())
            .add(ViewPartsUtil.tag(theme, pageWords.viewAsString(Lang.HostAccessPage::NOT_PUBLISHED)));
    }

    /// The fields of a port to add to the list, and Add, which adds it once both say something a
    /// port can be: see [HostAccess.ListedPort#typed].
    private UIForBox<JBox> adding() {
        Val<Boolean> typed = Viewable.of(Boolean.class, newName, newPort, (name, port) -> HostAccess.ListedPort.typed(name, port).isPresent());
        Val<Boolean> canAdd = Viewable.of(Boolean.class, changeable, typed, (a, b) -> a && b);
        return
            box().withFlowLayout(HorizontalAlignment.LEFT, 8, 4)
            .withPrefWidth(ADDING_FULL_WIDTH)
            .withStyle(palette, (p, it) -> it
                // With the flow layout's gaps around its cells: 6 above, 8 right, 4 below and 12 left.
                .padding(2, 0, 0, 4)
                .borderAt(UI.Edge.TOP, 1, ViewPartsUtil.withAlpha(p.BORDER(), 140))
            )
            .add(FIELD,
                box("ins 0, fillx, wrap 1")
                .add(label(pageWords.viewAsString(Lang.HostAccessPage::NAME)).group(Skin.META))
                .add("growx, wmin 0",
                    textField(newName).group(Skin.INPUT)
                    .isEnabledIf(changeable)
                    .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::WHAT_IT_IS_FOR_SUCH_AS_SITE))
                    .withStyle(it -> it.padding(4, 8, 4, 8))
                )
            )
            .add(FIELD,
                box("ins 0, fillx, wrap 1")
                .add(label(pageWords.viewAsString(Lang.HostAccessPage::PORT)).group(Skin.META))
                .add("growx, wmin 0",
                    textField(newPort).group(Skin.INPUT)
                    .isEnabledIf(changeable)
                    .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::ITS_PORT_IN_THE_SANDBOX_SUCH_AS_8080))
                    .withStyle(it -> it.padding(4, 8, 4, 8))
                )
            )
            .add(WHOLE,
                box("ins 0, fillx")
                .add("right",
                    button(pageWords.viewAsString(Lang.HostAccessPage::ADD)).group(Skin.QUIET_BUTTON)
                    .isEnabledIf(canAdd)
                    .onClick(_ -> HostAccess.ListedPort.typed(newName.get(), newPort.get()).ifPresent(port -> {
                        web.update(From.VIEW, it -> it.with(port));
                        newName.set(From.VIEW, "");
                        newPort.set(From.VIEW, "");
                    }))
                )
            );
    }

    // ─── saving ────────────────────────────────────────────────────────────────────────────

    /// The row that saves `part`: what keeps it from being saved, Undo changes and Save, which
    /// write its own tables into the genie's lamp and leave the other parts' as they are.
    private UIForBox<JBox> saving(Part part) {
        return saving(part, IntUnaryOperator.identity());
    }

    /// The row that saves `part`, laid out for the width `widthOf` gives for the page's: the
    /// page's own, or that of the column it stands in.
    private UIForBox<JBox> saving(Part part, IntUnaryOperator widthOf) {
        Val<String> mistake = Viewable.of(String.class, draft, Theme.langOf(state), (it, lang) -> part.mistake().apply(it).map(wrong -> wrong.words(lang)).orElse(""));
        Val<Boolean> changed = hostAccess.viewAs(Boolean.class, part.changed()::test);
        Val<Boolean> canUndo = Viewable.of(Boolean.class, changeable, changed, (a, b) -> a && b);
        Val<Boolean> canSave = Viewable.of(Boolean.class, canUndo, mistake, (can, wrong) -> can && wrong.isEmpty());
        Val<Boolean> busy = hostAccess.viewAs(Boolean.class, HostAccess::busy);
        Val<Layout> layout = state.viewAs(Layout.class, it -> {
            int width = widthOf.applyAsInt(Headroom.pageWidth(it));
            if (width >= SAVING_IN_ONE_ROW_FROM) return SAVING_IN_ONE_ROW;
            if (width >= BUTTONS_SIDE_BY_SIDE_FROM) return SAVING_UNDER_THE_MISTAKE;
            return SAVING_ONE_UNDER_THE_OTHER;
        });
        return
            box().withLayout(layout)
            .add(ViewPartsUtil.wrapped(theme, mistake, Palette::TROUBLE, mistake.viewAs(Boolean.class, it -> !it.isEmpty())))
            .add(
                button(pageWords.viewAsString(Lang.HostAccessPage::UNDO_CHANGES)).group(Skin.QUIET_BUTTON)
                .isEnabledIf(canUndo)
                .onClick(_ -> {
                    closeEditors();
                    hostAccess.update(From.VIEW, part.undo());
                })
            )
            .add(
                button(Viewable.of(String.class, busy, pageWords, (it, page) -> it ? page.SAVING() : page.SAVE())).group(Skin.FLAME_BUTTON)
                .isEnabledIf(canSave)
                .withTooltip(pageWords.viewAsString(Lang.HostAccessPage::WRITE_THESE_SETTINGS_INTO_THE_GENIES_LAMP))
                .withStyle(Themed.of(canSave, theme), (themed, it) -> {
                    var can = themed.item();
                    Palette p = themed.palette();
                    return can
                        ? it
                        : it.backgroundColor(p.RAISED())
                          .foregroundColor(p.SUBTEXT())
                          .componentFont(f -> f.color(p.SUBTEXT()))
                          .cursor(UI.Cursor.DEFAULT);
                })
                .onClick(_ -> part.save().accept(app, selected()))
            );
    }

    // ─── small parts ───────────────────────────────────────────────────────────────────────

    private UUID selected() { return state.get().selected(); }

    /// A section's heading, dimmed while nothing under it can be changed, or while what is under
    /// it is not `used`. Wrapped, rather than cut short, on a narrow page.
    UIForAnySwing<?, ?> section(Val<String> heading, Val<Boolean> used) {
        return heading(heading, Viewable.of(Boolean.class, changeable, used, (a, b) -> a && b));
    }

    /// A section's heading, dimmed unless `lit`.
    UIForBox<JBox> heading(Val<String> heading, Val<Boolean> lit) {
        Val<Heading> shown = Viewable.of(Heading.class, heading, lit, Heading::new);
        return
            box().withMinSize(0, 30)
            .withStyle(Themed.of(shown, theme), (themed, it) -> {
                Heading now = themed.item();
                Palette p = themed.palette();
                Color colour = now.lit() ? p.SUBTEXT() : ViewPartsUtil.dim(p.SUBTEXT());
                return it
                    .padding(1, 0, 1, 0)
                    .text(t ->
                        t.content(StyledString.of(f -> f.family(themed.fonts().FONT()).size(Explanation.HEADING_SIZE).weight(2f).spacing(Explanation.HEADING_SPACING).color(colour), now.text()))
                        .placement(UI.Placement.BOTTOM_LEFT)
                        .wrapLines(true)
                        .autoPreferredHeight(true)
                    );
            });
    }

    /// A section's heading, and whether it is lit.
    private record Heading(String text, boolean lit) {}

    /// How a text looks: whether it can be typed in, and whether what it says is used.
    private record Field(boolean changeable, boolean used) {}

    /// One of the texts: a heading, the text, `height` tall, and a note under it. While the rules
    /// cannot be changed, the text sinks into the page, greyed, and cannot be typed in; while what
    /// it says is not `used`, it sinks in too and its words are dimmed, but it can be typed in.
    UIForBox<JBox> text(Val<String> heading, Var<String> text, Val<String> note, Val<Boolean> used, int height) {
        return text(section(heading, used), text, note, used, height);
    }

    /// One of the texts as [#text(Val, Var, Val, Val, int)], under a `heading` of its own, such
    /// as one with a `?` that explains it.
    UIForBox<JBox> text(UIForAnySwing<?, ?> heading, Var<String> text, Val<String> note, Val<Boolean> used, int height) {
        Val<Field> looks = Viewable.of(Field.class, changeable, used, Field::new);
        return
            box("fillx, wrap 1, ins 0, gap 8", "[grow]")
            .add("growx, wmin 0", heading)
            .add("growx, wmin 0, h " + height + "!",
                scrollPane().withEmptyBorder(0)
                .withHorizontalScrollBarPolicy(UI.Active.NEVER)
                .withStyle(Themed.of(looks, theme), (themed, it) -> {
                    Field field = themed.item();
                    boolean raised = field.changeable() && field.used();
                    Palette p = themed.palette();
                    return it
                        .backgroundColor(raised ? p.RAISED() : p.SMOKE())
                        .border(1, field.changeable() ? p.BORDER() : p.SMOKE())
                        .borderRadius(12);
                })
                .add(
                    textArea(text).group(Skin.INPUT).peek(ViewPartsUtil::softWrap)
                    .isEnabledIf(changeable)
                    .withStyle(Themed.of(looks, theme), (themed, it) -> {
                        Field field = themed.item();
                        Palette p = themed.palette();
                        Color words = !field.changeable() ? ViewPartsUtil.dim(p.SUBTEXT()) : field.used() ? p.TEXT() : p.SUBTEXT();
                        return it
                            .backgroundColor(p.TRANSPARENT())
                            .border(0, p.TRANSPARENT())
                            .padding(8, 12, 8, 12)
                            .cursor(field.changeable() ? UI.Cursor.TEXT : UI.Cursor.DEFAULT)
                            .componentFont(f -> f.family(themed.fonts().FONT()).size(14).color(words));
                    })
                )
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, note, Val.of(true)));
    }
}
