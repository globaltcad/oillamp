package dev.gui.view;

import java.util.List;
import java.util.function.Function;

import dev.cli.LampConfig;
import dev.gui.model.HostAccess;
import dev.gui.model.Lang;

import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.components.JBox;

import static swingtree.UI.*;

/// The ACP part of a genie's access page: what an editor that works with the genie over the Agent
/// Client Protocol may do, one setting for each value of its lamp's [LampConfig.Acp], in the
/// order of the file.
///
/// <pre>
///  what ACP is
///
///  MAY EDITORS CONNECT (?)
///  [No | Yes]
///  what the chosen part means
///
///  WHICH CONVERSATIONS…      MAY THEY SEND PICTURES     MAY THEY SEND FILE…
///  [From editors | All]      [No | Yes]                 [No | Yes]
///
///  MAY THEY ASK YOU…         MCP SERVERS THEY MAY BRING
///  [No | Yes]                ┌───────────────────────────────────────────┐
///                            │ one name per line                         │
///                            └───────────────────────────────────────────┘
///                            ⚠ while it names any
/// </pre>
///
/// How many stand side by side under the first, three, two or one, the page decides: see
/// [HostAccessPage#settingColumnWidth]. While no editor may connect, the headings of the others
/// are dimmed, as nothing uses them; they can still be changed.
final class AcpPart {

    /// From this width of its column up, the parts of a switch stand in a row: they fit there in
    /// every language, as each is a word or two.
    private static final int PARTS_IN_A_ROW_FROM = 260;
    private static final int LIST_HEIGHT = 72;

    private final HostAccessPage page;
    private final Val<Theme> theme;
    private final Val<Lang.HostAccessPage> words;
    private final Val<Lang.Parts> parts;
    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    private final Var<HostAccess.Acp> acp;
    private final Var<Boolean> connect;
    private final Var<HostAccess.AcpConversations> conversations;
    private final Var<Boolean> pictures;
    private final Var<Boolean> fileContents;
    private final Var<Boolean> approveHostAccess;
    private final Var<String> mcpServers;
    /// What the `?` beside whether editors may connect unfolds.
    private final Explanation howAnEditorConnects;

    AcpPart(HostAccessPage page) {
        this.page = page;
        theme = page.theme;
        words = page.pageWords;
        parts = Theme.langOf(page.state).viewAs(Lang.Parts.class, Lang::PARTS);
        acp = page.draft.zoomTo(HostAccess.Rules::acp, HostAccess.Rules::withAcp);
        connect = acp.zoomTo(HostAccess.Acp::connect, HostAccess.Acp::withConnect);
        conversations = acp.zoomTo(HostAccess.Acp::conversations, HostAccess.Acp::withConversations);
        pictures = acp.zoomTo(HostAccess.Acp::pictures, HostAccess.Acp::withPictures);
        fileContents = acp.zoomTo(HostAccess.Acp::fileContents, HostAccess.Acp::withFileContents);
        approveHostAccess = acp.zoomTo(HostAccess.Acp::approveHostAccess, HostAccess.Acp::withApproveHostAccess);
        mcpServers = acp.zoomTo(HostAccess.Acp::mcpServers, HostAccess.Acp::withMcpServers);
        howAnEditorConnects = new Explanation(theme, page.palette,
            words.viewAsString(Lang.HostAccessPage::HOW_AN_EDITOR_CONNECTS), words.viewAsString(Lang.HostAccessPage::FOLD_THE_EXPLANATION_AWAY));
    }

    /// What ACP is, in plain words.
    UIForAnySwing<?, ?> whatItIs() {
        return ViewPartsUtil.note(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::ACP_LETS_EDITORS_WORK_WITH_IT), Val.of(true));
    }

    /// Whether an editor may work with the genie at all, with a `?` that says how one connects.
    UIForBox<JBox> mayConnect() {
        Val<String> heading = words.viewAsString(Lang.HostAccessPage::MAY_EDITORS_CONNECT);
        Val<String> command = page.state.viewAs(String.class, it -> "oillamp acp " + page.app.lampOf(it.selected()));
        return noOrYes(
            howAnEditorConnects.headed(page.section(heading, Val.of(true)), heading, List.of(
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                Explanation.Paragraph.strong(Viewable.of(String.class, words, command, Lang.HostAccessPage::THE_EDITOR_STARTS_THIS_COMMAND)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::ADD_IT_TO_THE_EDITOR_AS_A_CUSTOM_AGENT)),
                Explanation.Paragraph.plain(Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::THE_EDITOR_MUST_HAVE_ITS_WORKSPACE_OPEN)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::THERE_IS_NO_PASSWORD_BUT_NO_PORT_EITHER))
            )),
            connect, HostAccess.Acp::connect,
            (yes, w, genie) -> yes ? w.EDITORS_CAN_GIVE_IT_WORK(genie) : w.EVERY_EDITOR_IS_REFUSED()
        );
    }

    /// Which conversations an editor may see, open, rename and delete.
    UIForBox<JBox> whichConversations() {
        return choice(
            page.section(words.viewAsString(Lang.HostAccessPage::WHICH_CONVERSATIONS_MAY_THEY_SEE), connect),
            HostAccess.AcpConversations.BEGUN_OVER_ACP, words.viewAsString(Lang.HostAccessPage::BEGUN_IN_AN_EDITOR),
            HostAccess.AcpConversations.ALL, words.viewAsString(Lang.HostAccessPage::ALL_CONVERSATIONS),
            conversations, HostAccess.Acp::conversations,
            (which, w, _) -> switch (which) {
                case BEGUN_OVER_ACP -> w.ONLY_CONVERSATIONS_BEGUN_IN_AN_EDITOR();
                case ALL -> w.ALSO_CONVERSATIONS_BEGUN_ELSEWHERE();
            }
        );
    }

    UIForBox<JBox> maySendPictures() {
        return noOrYes(
            page.section(words.viewAsString(Lang.HostAccessPage::MAY_THEY_SEND_PICTURES), connect), pictures, HostAccess.Acp::pictures,
            (yes, w, genie) -> yes ? w.PICTURES_REACH_THE_MODEL_SERVICE(genie) : w.A_MESSAGE_WITH_A_PICTURE_IS_REFUSED()
        );
    }

    UIForBox<JBox> maySendFileContents() {
        return noOrYes(
            page.section(words.viewAsString(Lang.HostAccessPage::MAY_THEY_SEND_THE_CONTENTS_OF_FILES), connect), fileContents, HostAccess.Acp::fileContents,
            (yes, w, genie) -> yes ? w.FILE_CONTENTS_REACH_THE_MODEL_SERVICE(genie) : w.ONLY_LINKS_TO_FILES_ARE_TAKEN(genie)
        );
    }

    /// Whether the editor asks the user about the genie's requests to this computer too.
    UIForBox<JBox> mayApproveHostAccess() {
        return noOrYes(
            page.section(words.viewAsString(Lang.HostAccessPage::MAY_THEY_ASK_YOU_ABOUT_HOST_ACCESS), connect), approveHostAccess, HostAccess.Acp::approveHostAccess,
            (yes, w, genie) -> yes ? w.THE_EDITOR_ASKS_YOU_TOO(genie) : w.THE_EDITOR_NEVER_ASKS_YOU(genie)
        );
    }

    /// The editor's MCP servers the genie may use, a name per line; and, while there are any, a
    /// warning, as they lead out of the sandbox.
    UIForBox<JBox> mayProvideMcpServers() {
        return
            box("fillx, wrap 1, ins 0, gap 8, hidemode 3", "[grow]")
            .add("growx, wmin 0",
                page.text(
                    words.viewAsString(Lang.HostAccessPage::MCP_SERVERS_THEY_MAY_BRING), mcpServers,
                    Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::AN_EDITOR_CAN_BRING_TOOLS_NAME_THE_SERVERS_IT_MAY_USE), connect, LIST_HEIGHT
                )
            )
            .add("growx, wmin 0, gaptop 4",
                page.warning(
                    words.viewAsString(Lang.HostAccessPage::THESE_SERVERS_RUN_OUTSIDE_THE_SANDBOX),
                    Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::IT_CAN_USE_ALL_THEIR_TOOLS_AND_NOBODY_ASKS_YOU),
                    acp.viewAs(Boolean.class, HostAccess.Acp::leadsOutOfTheSandbox)
                )
            );
    }

    /// What choosing `value` means, for the genie called `genie`.
    private interface Meaning<T> { String of(T value, Lang.HostAccessPage words, String genie); }

    private UIForBox<JBox> noOrYes(UIForAnySwing<?, ?> heading, Var<Boolean> chosen, Function<HostAccess.Acp, Boolean> value, Meaning<Boolean> meaning) {
        return choice(heading, false, parts.viewAsString(Lang.Parts::NO), true, parts.viewAsString(Lang.Parts::YES), chosen, value, meaning);
    }

    /// A switch of two parts under `heading`, each saying what it means to a pointer that rests
    /// on it, and what the chosen one means under it. `value` is what `chosen` holds, of the table.
    private <T> UIForBox<JBox> choice(UIForAnySwing<?, ?> heading, T first, Val<String> firstName, T second, Val<String> secondName, Var<T> chosen, Function<HostAccess.Acp, T> value, Meaning<T> meaning) {
        return page.choice(
            heading,
            List.of(
                ViewPartsUtil.Choice.of(first, firstName, Viewable.of(String.class, words, page.genieName, (w, genie) -> meaning.of(first, w, genie))),
                ViewPartsUtil.Choice.of(second, secondName, Viewable.of(String.class, words, page.genieName, (w, genie) -> meaning.of(second, w, genie)))
            ),
            chosen,
            PARTS_IN_A_ROW_FROM,
            Viewable.of(String.class, page.genie, words, (it, w) -> meaning.of(value.apply(it.hostAccess().draft().acp()), w, it.name())),
            HostAccessPage::settingColumnWidth
        );
    }
}
