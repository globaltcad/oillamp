package dev.gui.view;

import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JPanel;
import dev.gui.model.DateWordingUtil;
import dev.gui.model.Genie;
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

/// The AG-UI part of a genie's access page: what AG-UI is, whether other chat apps may talk
/// to the genie and from where, the port, the tokens they sign in with, and the web pages and
/// names the server takes. From [HostAccessPage#COLUMNS_FROM], who may talk to it and the port
/// stand in a column beside the tokens, and the widths below are their column's.
///
/// <pre>
///  what AG-UI is, and that a token lets its holder do what the genie can
///
///  WHO MAY TALK TO IT                         TOKENS
///  [Off | On this computer | From anywhere |  that Genies keeps only a hash of each
///   Open to …]                                ┌────────────────────────────────────────────┐
///  what the chosen part means; under Open,    │ (3f9a0c1e7b2d… ×) (alice ×)                │  chips, side by side
///  that HTTPS belongs in front                │                                            │
///                                             │ [QR]  what to do with the link             │  a token just made,
///  PORT                                       │       Address in the link [http://…]       │  the code left of the
///  [7700]                                     │       (Copy the link) (Hide the QR code)   │  link where it is wide
///                                             │       what the code holds                  │
///                                             │ the token alone  [•••••••]  Show  Copy     │
///                                             │ [Token | From username and password]  New  │
///                                             │ Username [  ]  Password [  ]  Repeat [  ]  │  with the login chosen
///                                             │ the form's mistake, or that it is made Add │
///                                             └────────────────────────────────────────────┘
///
///  WEB PAGES THAT MAY USE IT     NAMES IT ANSWERS TO              the page sets them side by
///  [                       ]     [                       ]        side; the names only with Open
/// </pre>
///
/// A new token is made here, from a [java.security.SecureRandom], and only its SHA-256 goes into
/// the draft, which Save writes into the lamp's file. The token itself is held by this view
/// alone, to show and copy. Navigation masks it; saving or discarding its hash forgets it.
/// It is never written to disk.
final class AguiPart {

    private static final FlowCell WHOLE = AUTO_SPAN(it -> it.align(UI.VerticalAlignment.TOP).verySmall(12).small(12).medium(12).large(12).veryLarge(12).oversize(12));
    /// The new token's parts, in this order: what to do with the link, the address in it, its
    /// field, that it works here only, the buttons, the QR code, what the code holds, the line,
    /// what the token alone is for, and the token. Where the tokens are wide, the code stands
    /// left of what the link says, from the top; narrower, beside what it holds, or above it.
    private static final Layout QR_LEFT_OF_THE_LINK = Layout.mig(
        LayoutConstraint.of("fillx, ins 8 12 10 12, gap 16 8, hidemode 3"), LayoutConstraint.of("[][grow]"), LayoutConstraint.of("")
    ).withChildConstraints(
        MigAddConstraint.of("cell 1 0, growx, wmin 0"), MigAddConstraint.of("cell 1 1, growx, wmin 0, gaptop 2"),
        MigAddConstraint.of("cell 1 2, growx, wmin 0"), MigAddConstraint.of("cell 1 3, growx, wmin 0"),
        MigAddConstraint.of("cell 1 4, growx, wmin 0, gaptop 2"), MigAddConstraint.of("cell 0 0 1 6, aligny top"),
        MigAddConstraint.of("cell 1 5, growx, wmin 0, aligny top"), MigAddConstraint.of("cell 0 6 2 1, growx, wmin 0, gaptop 4"),
        MigAddConstraint.of("cell 0 7 2 1, growx, wmin 0"), MigAddConstraint.of("cell 0 8 2 1, growx, wmin 0"));
    private static final Layout QR_BESIDE_WHAT_IT_HOLDS = qrUnderTheLink("split 2, aligny top", "growx, wmin 0, aligny top");
    private static final Layout QR_ABOVE_WHAT_IT_HOLDS = qrUnderTheLink("", "growx, wmin 0");

    private static Layout qrUnderTheLink(String qr, String holds) {
        return Layout.mig(LayoutConstraint.of("fillx, wrap 1, ins 8 12 10 12, gap 14 8, hidemode 3"), LayoutConstraint.of("[grow]"), LayoutConstraint.of(""))
            .withChildConstraints(
                MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0, gaptop 2"),
                MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"),
                MigAddConstraint.of("growx, wmin 0, gaptop 2"), MigAddConstraint.of(qr),
                MigAddConstraint.of(holds), MigAddConstraint.of("growx, wmin 0, gaptop 4"),
                MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"));
    }
    /// From this width up, the four parts of who may talk to it stand in a row: they fit there
    /// in Spanish, the widest of the languages for them, at about 370. The narrow column of a
    /// page with two columns is wider than that, so there they always stand in a row.
    private static final int SERVE_IN_A_ROW_FROM = 420;
    /// How many hexadecimal digits of a token's hash a row shows: enough to tell the tokens
    /// apart, few enough to see that it is not the token.
    private static final int HASH_SHOWN = 12;
    private static final int LIST_HEIGHT = 96;
    /// From this width up, the login form's three fields stand side by side; on a narrower page,
    /// one under the other.
    private static final int LOGIN_FIELDS_SIDE_BY_SIDE_FROM = 640;
    private static final Layout LOGIN_FIELDS_SIDE_BY_SIDE = Layout.mig(LayoutConstraint.of("fillx, ins 0, gap 12 0"), LayoutConstraint.of("[grow, fill, 0::, sg login][grow, fill, 0::, sg login][grow, fill, 0::, sg login]"), LayoutConstraint.of(""))
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"));
    private static final Layout LOGIN_FIELDS_ONE_UNDER_THE_OTHER = Layout.mig(LayoutConstraint.of("fillx, wrap 1, ins 0, gap 0 8"), LayoutConstraint.of("[grow, fill]"), LayoutConstraint.of(""))
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"));
    /// From this width up, the switch of the two ways in stands in a row.
    private static final int WAYS_IN_A_ROW_FROM = 420;
    /// From this width of the tokens up, the QR code stands beside what it holds; narrower,
    /// above it. From QR_LEFT_OF_THE_LINK_FROM up, it stands left of what the link says.
    private static final int QR_BESIDE_ITS_WORDS_FROM = 460;
    private static final int QR_LEFT_OF_THE_LINK_FROM = 600;
    /// From this width up, the web pages and the names stand side by side under Advanced.
    private static final int TEXTS_SIDE_BY_SIDE_FROM = 760;
    private static final Layout TEXTS_SIDE_BY_SIDE = Layout.mig(LayoutConstraint.of("fillx, ins 0, gap 24 0, hidemode 3"), LayoutConstraint.of("[grow, fill, 0::, sg texts][grow, fill, 0::, sg texts]"), LayoutConstraint.of(""))
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0, aligny top"), MigAddConstraint.of("growx, wmin 0, aligny top"));
    private static final Layout TEXTS_ONE_UNDER_THE_OTHER = Layout.mig(LayoutConstraint.of("fillx, wrap 1, ins 0, gap 0 20, hidemode 3"), LayoutConstraint.of("[grow, fill]"), LayoutConstraint.of(""))
        .withChildConstraints(MigAddConstraint.of("growx, wmin 0"), MigAddConstraint.of("growx, wmin 0"));
    /// From this width up, a chat app's row is one line.
    private static final int CLIENT_IN_ONE_LINE_FROM = 720;
    /// The dot, the name, what the server did, and when, in this order.
    private static final Layout CLIENT_IN_ONE_LINE = clientLayout("[][0:250:250][grow, 0::][]", "cell 1 0, growx, wmin 0", "cell 2 0, growx, wmin 0", "cell 3 0, right");
    private static final Layout CLIENT_IN_TWO_LINES = clientLayout("[][grow][]", "cell 1 0, wmin 0", "cell 1 1, span 2, growx, wmin 0", "cell 2 0, right");

    private static Layout clientLayout(String columns, String program, String answer, String when) {
        return
            Layout.mig(LayoutConstraint.of("fillx, ins 4 0 4 0, gap 10 2"), LayoutConstraint.of(columns), LayoutConstraint.of(""))
            .withChildConstraints(MigAddConstraint.of("cell 0 0, aligny center"), MigAddConstraint.of(program), MigAddConstraint.of(answer), MigAddConstraint.of(when));
    }

    private final HostAccessPage page;
    private final Val<Theme> theme;
    private final Val<Lang.HostAccessPage> words;
    // Lenses and views, held as fields: a lens is observed only weakly by its parent.
    private final Var<HostAccess.Agui> agui;
    private final Var<HostAccess.Serving> serve;
    private final Var<String> port;
    private final Var<String> origins;
    private final Var<String> hosts;
    private final Val<Tuple<HashRow>> rows;
    /// How a way in is added, the login form, and its fields.
    private final Var<HostAccess.AguiWay> way;
    private final Var<HostAccess.AguiLogin> login;
    private final Var<String> username;
    private final Var<String> password;
    private final Var<String> repeat;
    /// What the `?` beside the tokens unfolds: tokens and logins.
    private final Explanation whatALoginIs;
    /// The token just made, which the user copies now or never; empty when there is none. Held
    /// here alone, never in the state, and never written anywhere.
    private final Var<String> fresh = Var.of("");
    /// Its SHA-256, which the draft holds.
    private final Var<String> freshHash = Var.of("");
    private final Map<UUID, HostAccess.AguiToken> pending = new HashMap<>();
    private UUID owner;
    /// Whether the user asked to see the code of the link; and whether they copied the link or the token.
    private final Var<Boolean> shown = Var.of(false);
    private final Var<Boolean> copied = Var.of(false);
    /// Whether the user copied the link, or the token alone, which their Copy says.
    private final Var<Boolean> linkCopied = Var.of(false);
    private final Var<Boolean> tokenCopied = Var.of(false);
    /// Whether the token alone is on show, unmasked.
    private final Var<Boolean> tokenShown = Var.of(false);
    /// Whether the user copied the server's address, which Copy beside it says.
    private final Var<Boolean> addressCopied = Var.of(false);
    /// The address the code has beside the token: the likely one, until the user corrects it.
    private final Val<String> likelyAddress;
    private final Var<String> address;
    /// Whether it serves from anywhere and Genies does not know the lamp's address yet, so
    /// there is no link to make; and whether the code is on show, which it never is then.
    private final Val<Boolean> waitsForItsAddress;
    private final Val<Boolean> codeShown;
    /// Whether the user copied the lamp's address from anywhere, which Copy beside it says.
    private final Var<Boolean> identityCopied = Var.of(false);
    /// Whether the code of the lamp's address alone is on show, and that code. It holds no token,
    /// so it may be shown at any time: a chat app that scans it asks for a token or a login next.
    private final Var<Boolean> identityCodeShown = Var.of(false);
    private final QrCodeView identityQr = new QrCodeView();
    private final QrCodeView qr = new QrCodeView();
    /// What the `?` beside who may talk to it, the web pages and the names unfold.
    private final Explanation howChatAppsReachIt;
    private final Explanation whatAnOriginIs;
    private final Explanation whatTheseNamesAreFor;
    /// The web pages and the names, which most chat apps need neither of, folded away until the
    /// user asks for them, or one of them has something in it.
    private final Folding advanced = new Folding();

    AguiPart(HostAccessPage page) {
        this.page = page;
        theme = page.theme;
        words = page.pageWords;
        agui = page.draft.zoomTo(HostAccess.Rules::agui, HostAccess.Rules::withAgui);
        serve = agui.zoomTo(HostAccess.Agui::serve, HostAccess.Agui::withServe);
        port = agui.zoomTo(HostAccess.Agui::port, HostAccess.Agui::withPort);
        origins = agui.zoomTo(HostAccess.Agui::origins, HostAccess.Agui::withOrigins);
        hosts = agui.zoomTo(HostAccess.Agui::hosts, HostAccess.Agui::withHosts);
        rows = page.hostAccess.viewAs(Tuple.classTyped(HashRow.class), it -> it.draft().agui().hashes().mapTo(HashRow.class, hash ->
            new HashRow(hash, "", it.saved().agui().hashes().contains(hash))
        ).addAll(it.draft().agui().logins().mapTo(HashRow.class, entry ->
            new HashRow(entry.sha256(), entry.username(), it.saved().agui().logins().contains(entry))
        )));
        way = page.hostAccess.zoomTo(HostAccess::aguiWay, HostAccess::withAguiWay);
        login = page.hostAccess.zoomTo(HostAccess::aguiLogin, HostAccess::withAguiLogin);
        username = login.zoomTo(HostAccess.AguiLogin::username, HostAccess.AguiLogin::withUsername);
        password = login.zoomTo(HostAccess.AguiLogin::password, HostAccess.AguiLogin::withPassword);
        repeat = login.zoomTo(HostAccess.AguiLogin::repeat, HostAccess.AguiLogin::withRepeat);
        likelyAddress = page.hostAccess.viewAsString(HostAccess::likelyAguiAddress);
        waitsForItsAddress = page.hostAccess.viewAs(Boolean.class, HostAccess::waitsForItsAguiAddress);
        codeShown = Viewable.of(Boolean.class, shown, waitsForItsAddress, (on, waits) -> on && !waits);
        address = Var.of(likelyAddress.get());
        owner = page.state.get().selected();
        Val<String> foldItAway = words.viewAsString(Lang.HostAccessPage::FOLD_THE_EXPLANATION_AWAY);
        howChatAppsReachIt = new Explanation(theme, page.palette, words.viewAsString(Lang.HostAccessPage::HOW_CHAT_APPS_REACH_IT), foldItAway);
        whatAnOriginIs = new Explanation(theme, page.palette, words.viewAsString(Lang.HostAccessPage::WHAT_A_WEB_PAGES_ORIGIN_IS), foldItAway);
        whatTheseNamesAreFor = new Explanation(theme, page.palette, words.viewAsString(Lang.HostAccessPage::WHAT_THESE_NAMES_ARE_FOR), foldItAway);
        whatALoginIs = new Explanation(theme, page.palette, words.viewAsString(Lang.HostAccessPage::WHAT_A_LOGIN_IS), foldItAway);
        // Forget the plaintext when its hash is saved, undone, or its genie removed. Served from
        // anywhere, a saved token stays until the user leaves the page: saving is what makes the
        // lamp's address known, and so its link and code with the token.
        Viewable.cast(page.state).onChange(From.ALL, _ -> {
            var state = page.state.get();
            pending.entrySet().removeIf(entry -> state.find(entry.getKey()).map(genie -> {
                var access = genie.hostAccess();
                String hash = entry.getValue().sha256();
                return !access.draft().agui().hashes().contains(hash)
                    || (access.saved().agui().hashes().contains(hash) && access.draft().agui().serve() != HostAccess.Serving.ANYWHERE);
            }).orElse(true));
            UUID selected = state.selected();
            if (!owner.equals(selected)) {
                owner = selected;
                foldAdvancedAsUsed(state.find(selected));
                forgetDisplay();
                address.set(From.VIEW, state.find(selected).map(it -> it.hostAccess().likelyAguiAddress()).orElse(""));
                var token = pending.get(selected);
                if (token != null) display(token);
            } else if (!freshHash.get().isEmpty() && !pending.containsKey(selected)) {
                forgetDisplay();
            }
        });
        foldAdvancedAsUsed(page.state.get().find(owner));
        // Served from anywhere, the lamp's address arrives as the token is saved: its code is
        // shown at once then, for the phone to scan.
        Viewable.cast(likelyAddress).onChange(From.ALL, _ -> {
            address.set(From.VIEW, likelyAddress.get());
            if (serve.get() == HostAccess.Serving.ANYWHERE && !likelyAddress.get().isEmpty() && pending.containsKey(owner))
                shown.set(From.VIEW, true);
        });
        Viewable.cast(codeShown).onChange(From.ALL, _ -> showCode());
        Viewable.cast(address).onChange(From.ALL, _ -> showCode());
    }

    /// One token's row, or one login's: the hash, the username of a login, empty for a random
    /// token, and whether the lamp's file has it yet.
    private record HashRow(String hash, String username, boolean saved) {
        boolean login() { return !username.isEmpty(); }
    }

    /// Mask it on navigation, but do not lose a token that has not yet been saved; one that is
    /// saved, kept for its link from anywhere, is forgotten now. The login form forgets the
    /// passwords typed into it, and keeps the username.
    void mask() {
        var state = page.state.get();
        pending.entrySet().removeIf(entry -> state.find(entry.getKey())
            .map(genie -> genie.hostAccess().saved().agui().hashes().contains(entry.getValue().sha256())).orElse(true));
        if (!freshHash.get().isEmpty() && !pending.containsKey(owner)) forgetDisplay();
        else hide();
    }

    /// Hides what shows a token, its code and the addresses copied.
    private void hide() {
        login.update(From.VIEW, it -> it.making() ? it : it.withPassword("").withRepeat(""));
        shown.set(From.VIEW, false);
        tokenShown.set(From.VIEW, false);
        addressCopied.set(From.VIEW, false);
        identityCopied.set(From.VIEW, false);
        identityCodeShown.set(From.VIEW, false);
    }

    private void showCode() { qr.show(codeShown.get() ? addressAndToken() : ""); }

    private String addressAndToken() {
        var token = pending.get(owner);
        return token == null ? "" : token.withAddress(address.get());
    }

    private void forgetDisplay() {
        hide();
        copied.set(From.VIEW, false);
        linkCopied.set(From.VIEW, false);
        tokenCopied.set(From.VIEW, false);
        fresh.set(From.VIEW, "");
        freshHash.set(From.VIEW, "");
        qr.show("");
    }

    /// Makes a new token, masked by default, and adds its hash to the draft.
    private void newToken() {
        if (pending.containsKey(owner) && !copied.get()) return;
        forgetDisplay();
        HostAccess.AguiToken token = HostAccess.AguiToken.generate();
        pending.put(owner, token);
        agui.update(From.VIEW, it -> it.withToken(token.sha256()));
        display(token);
    }

    private void display(HostAccess.AguiToken token) {
        fresh.set(From.VIEW, token.token());
        freshHash.set(From.VIEW, token.sha256());
    }

    /// What AG-UI is, in plain words.
    UIForAnySwing<?, ?> whatItIs() {
        return ViewPartsUtil.note(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::AG_UI_LETS_OTHER_CHAT_APPS_TALK_TO_IT), Val.of(true));
    }

    /// Whether other chat apps may talk to it, and from where: a switch of the four, the chosen
    /// one explained under it, each to a pointer that rests on it.
    UIForBox<JBox> whoMayTalkToIt() {
        Val<String> heading = words.viewAsString(Lang.HostAccessPage::WHO_MAY_TALK_TO_IT);
        Val<String> genie = page.genieName;
        return page.choice(
            howChatAppsReachIt.headed(page.section(heading, Val.of(true)), heading, List.of(
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                Explanation.Paragraph.strong(Viewable.of(String.class, words, genie, Lang.HostAccessPage::A_CHAT_APP_THE_ADDRESS_A_TOKEN_IT_ANSWERS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::ON_THIS_COMPUTER_IT_LISTENS_ON_127_0_0_1)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::FROM_ANYWHERE_IROH_PASSES_IT_ON)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::OPEN_IT_LISTENS_ON_EVERY_ADDRESS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::IT_SPEAKS_PLAIN_HTTP_NOT_HTTPS)),
                Explanation.Paragraph.plain(Viewable.of(String.class, words, genie, Lang.HostAccessPage::EVERY_REQUEST_NEEDS_ONE_OF_THE_TOKENS))
            )),
            Arrays.stream(HostAccess.Serving.values())
                .map(it -> ViewPartsUtil.Choice.of(it, words.viewAsString(w -> name(it, w)),
                    Viewable.of(String.class, page.genie, words, (g, w) -> meaning(g.hostAccess().draft().agui().withServe(it), w, g.name()))))
                .toList(),
            serve,
            SERVE_IN_A_ROW_FROM,
            Viewable.of(String.class, page.genie, words, (it, w) -> meaning(it.hostAccess().draft().agui(), w, it.name())),
            HostAccessPage::narrowColumnWidth
        );
    }

    private static String name(HostAccess.Serving serving, Lang.HostAccessPage words) {
        return switch (serving) {
            case OFF -> words.OFF();
            case LOCAL -> words.ON_THIS_COMPUTER();
            case ANYWHERE -> words.FROM_ANYWHERE();
            case OPEN -> words.OPEN_TO_OTHER_MACHINES();
        };
    }

    private static String meaning(HostAccess.Agui agui, Lang.HostAccessPage words, String genie) {
        return switch (agui.serve()) {
            case OFF -> words.NO_OTHER_CHAT_APP_CAN_REACH_IT(genie);
            case LOCAL -> words.CHAT_APPS_ON_THIS_COMPUTER_REACH_IT(genie, agui.portNumber().map(String::valueOf).orElse("…"));
            case ANYWHERE -> words.YOUR_DEVICES_REACH_IT_FROM_ANYWHERE(genie);
            case OPEN -> words.OTHER_MACHINES_REACH_IT_TOO_PUT_HTTPS_IN_FRONT(genie);
        };
    }

    /// The port it listens on: a short field, and what it is.
    UIForBox<JBox> port() {
        return
            box("ins 0, wrap 1, gap 8, fillx", "[grow]")
            .add("growx, wmin 0", page.section(words.viewAsString(Lang.HostAccessPage::PORT_ON_THIS_COMPUTER), Val.of(true)))
            .add("w 120!",
                textField(port).group(Skin.INPUT)
                .isEnabledIf(page.changeable)
                .withStyle(theme, (now, it) -> it.padding(4, 8, 4, 8).componentFont(f -> f.family(now.fonts().MONO()).size(13)))
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::THE_PORT_IT_LISTENS_ON_FROM_1024_TO_65535), Val.of(true)));
    }

    // ─── what runs now ─────────────────────────────────────────────────────────────────────

    /// What the AG-UI server does now, as the genie's lamp said, never as the page's settings
    /// say: whether it listens, and where.
    private enum Running {
        /// It listens, at the address the lamp said.
        LISTENING,
        /// The genie is waking, and its lamp has not said yet.
        WAKING,
        /// The genie sleeps, and its lamp's file turns AG-UI on: it starts when the genie wakes.
        STARTS_WHEN_IT_WAKES,
        /// The genie sleeps, and its lamp's file turns AG-UI off.
        OFF,
        /// The genie is awake without a server: its lamp woke with AG-UI off.
        WOKE_WITH_IT_OFF
    }

    private static Running running(Genie genie) {
        HostAccess access = genie.hostAccess();
        if (access.aguiServer().isPresent()) return Running.LISTENING;
        if (genie.phase() == Genie.Phase.WAKING) return Running.WAKING;
        if (genie.phase().isAwake()) return Running.WOKE_WITH_IT_OFF;
        return access.saved().agui().serve() == HostAccess.Serving.OFF ? Running.OFF : Running.STARTS_WHEN_IT_WAKES;
    }

    /// The line on top of the part: whether the server listens now, and where, with Copy;
    /// under it, the lamp's address from anywhere, when it has one; under that, when the server runs other settings than the lamp's file has, that these take
    /// effect when the genie wakes next; and while it listens, what chat apps did with it.
    ///
    /// The address and Copy stand beside the words at every width: the address is short, and
    /// the words wrap under it.
    UIForPanel<JPanel> whatRunsNow() {
        Val<Running> now = page.genie.viewAs(Running.class, AguiPart::running);
        Val<Boolean> listening = now.viewAs(Boolean.class, it -> it == Running.LISTENING);
        Val<String> says = Viewable.of(String.class, page.genie, words, (it, w) -> switch (running(it)) {
            case LISTENING -> w.LISTENING_AT();
            case WAKING -> w.NOT_RUNNING_YET_IT_IS_WAKING(it.name());
            case STARTS_WHEN_IT_WAKES -> w.NOT_RUNNING_IT_STARTS_WHEN_WAKES(it.name());
            case OFF -> w.NOT_RUNNING_AG_UI_IS_OFF();
            case WOKE_WITH_IT_OFF -> w.NOT_RUNNING_IT_WOKE_WITH_AG_UI_OFF(it.name());
        });
        Val<String> address = page.hostAccess.viewAs(String.class, it -> it.aguiServer().map(HostAccess.AguiServer::shortAddress).orElse(""));
        Val<Boolean> differs = page.hostAccess.viewAs(Boolean.class, HostAccess::aguiServerDiffers);
        return
            panel("fillx, wrap 1, ins 10 14 12 14, gap 8, hidemode 3", "[grow]")
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.SMOKE()).borderRadius(12))
            .add("growx, wmin 0",
                box("fillx, ins 0, gap 10, hidemode 3", "[][grow][]")
                .add("aligny center", ViewPartsUtil.dot(Viewable.of(Color.class, listening, page.palette, (on, p) -> on ? p.FLAME() : ViewPartsUtil.dim(p.SUBTEXT())), 8))
                .add("growx, wmin 0, aligny center",
                    box("ins 0, gap 8, hidemode 3, fillx", "[][grow]")
                    .add("aligny center", label(says).isVisibleIf(listening).withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().FONT()).size(13).color(t.palette().TEXT()))))
                    .add("growx, wmin 0, aligny center",
                        label(address).isVisibleIf(listening)
                        .withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().MONO()).size(13).color(t.palette().BRASS())))
                    )
                    .add("span 2, growx, wmin 0", ViewPartsUtil.wrapped(theme, says, Palette::SUBTEXT, listening.viewAs(Boolean.class, it -> !it)))
                )
                .add("aligny center",
                    button(Viewable.of(String.class, addressCopied, words, (done, w) -> done ? w.COPIED() : w.COPY())).group(Skin.QUIET_BUTTON)
                    .isVisibleIf(listening)
                    .withTooltip(words.viewAsString(Lang.HostAccessPage::COPY_THE_ADDRESS))
                    .onClick(_ -> {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(address.get()), null);
                        addressCopied.set(From.VIEW, true);
                    })
                )
            )
            .add("growx, wmin 0", addressFromAnywhere())
            .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::IT_RUNS_OTHER_SETTINGS_THAN_THESE), Palette::BRASS, differs))
            .add("growx, wmin 0", recentChatApps().isVisibleIf(listening));
    }

    /// The lamp's address for the user's own devices, under the line above it, while the lamp's
    /// file serves from anywhere, or its session does, and Genies knows the address: cut short,
    /// whole to the pointer, with its QR code on request and Copy. Asleep too, for the lamp keeps
    /// it. The code holds the address alone, no token: whoever scans it signs in with a token or
    /// a login from the tokens next, so it is the code to scan for a login.
    ///
    ///     [   Address from anywhere  lamp:abcd…wxyz                         QR code  Copy ]
    ///     [   ▒▒▒▒  This code holds the address alone, and no secret. …                    ]
    private UIForBox<JBox> addressFromAnywhere() {
        Val<String> identity = page.hostAccess.viewAs(String.class, it -> it.aguiIdentity().map(id -> "lamp:" + id).orElse(""));
        Val<Boolean> shown = page.hostAccess.viewAs(Boolean.class, it -> it.aguiIdentity().isPresent()
            && (it.saved().agui().serve() == HostAccess.Serving.ANYWHERE
                || it.aguiServer().map(server -> server.settings().serve() == HostAccess.Serving.ANYWHERE).orElse(false)));
        Viewable.cast(identity).onChange(From.ALL, _ -> identityQr.show(identityCodeShown.get() ? identity.get() : ""));
        Viewable.cast(identityCodeShown).onChange(From.ALL, _ -> identityQr.show(identityCodeShown.get() ? identity.get() : ""));
        return
            box("fillx, ins 0, gap 10, hidemode 3", "[][grow][][]")
            .isVisibleIf(shown)
            .add("aligny center", ViewPartsUtil.dot(page.palette.viewAs(Color.class, Palette::TRANSPARENT), 8))
            .add("growx, wmin 0, aligny center",
                box("ins 0, gap 8, fillx", "[][grow]")
                .add("aligny center",
                    label(words.viewAsString(Lang.HostAccessPage::ADDRESS_FROM_ANYWHERE))
                    .withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().FONT()).size(13).color(t.palette().TEXT())))
                )
                .add("growx, wmin 0, aligny center",
                    label(identity.viewAs(String.class, AguiPart::cutShort)).withTooltip(identity)
                    .withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().MONO()).size(13).color(t.palette().BRASS())))
                )
            )
            .add("aligny center",
                button(Viewable.of(String.class, identityCodeShown, words, (on, w) -> on ? w.HIDE_THE_ADDRESS_CODE() : w.SHOW_THE_ADDRESS_CODE())).group(Skin.QUIET_BUTTON)
                .onClick(_ -> identityCodeShown.update(From.VIEW, it -> !it))
            )
            .add("aligny center, wrap",
                button(Viewable.of(String.class, identityCopied, words, (done, w) -> done ? w.COPIED() : w.COPY())).group(Skin.QUIET_BUTTON)
                .withTooltip(words.viewAsString(Lang.HostAccessPage::COPY_THE_ADDRESS_FROM_ANYWHERE))
                .onClick(_ -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(identity.get()), null);
                    identityCopied.set(From.VIEW, true);
                })
            )
            .add("skip 1, span 3, growx, wmin 0",
                box("ins 0, gap 12, fillx, hidemode 3", "[][grow]")
                .isVisibleIf(identityCodeShown)
                .add("aligny top", UI.of(identityQr))
                .add("growx, wmin 0, aligny top", ViewPartsUtil.wrapped(theme, words.viewAsString(Lang.HostAccessPage::THIS_CODE_HOLDS_THE_ADDRESS_ALONE), Palette::SUBTEXT, Val.of(true)))
            );
    }

    /// `lamp:` and the first and last 4 characters of the identity, enough to tell two lamps apart.
    private static String cutShort(String address) {
        return address.length() <= 18 ? address : address.substring(0, 9) + "…" + address.substring(address.length() - 4);
    }

    /// What chat apps did with the server since the genie woke, the latest first: a row each,
    /// with a dot lit for one the server took, and dim for one it refused.
    private UIForBox<JBox> recentChatApps() {
        Val<Tuple<ClientRow>> rows = Viewable.of(Tuple.classTyped(ClientRow.class), page.state, words, (state, w) ->
            state.genie().hostAccess().aguiServer().map(server -> server.clients().mapTo(ClientRow.class, client ->
                ClientRow.of(client, state.now(), w, state.lang(), state.genie().name())
            )).orElse(Tuple.of(ClientRow.class))
        );
        Val<Boolean> none = rows.viewAs(Boolean.class, Tuple::isEmpty);
        return
            box("fillx, wrap 1, ins 0, gap 4, hidemode 3", "[grow]")
            .add("growx, wmin 0, gaptop 4",
                box("fillx, ins 0", "[grow]").withStyle(page.palette, (p, it) -> it.borderAt(UI.Edge.TOP, 1, ViewPartsUtil.withAlpha(p.BORDER(), 140)))
            )
            .add("growx, wmin 0", page.heading(words.viewAsString(Lang.HostAccessPage::RECENT_CHAT_APPS), Val.of(true)))
            .add("growx, wmin 0", ViewPartsUtil.note(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::NO_CHAT_APP_HAS_REACHED_IT_SINCE_IT_WOKE), none))
            .add("growx, wmin 0",
                panel("fillx, wrap 1, ins 0, gap 0", "[grow]")
                .withMinSize(0, 0)
                .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .addAll("growx, wmin 0", rows, row -> UI.of(UI.use(page.look, () -> clientRow(row).get(JPanel.class))))
            )
            .add("growx, wmin 0", ViewPartsUtil.note(theme, Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::WHAT_CHAT_APPS_DID_SINCE_IT_WOKE), none.viewAs(Boolean.class, it -> !it)));
    }

    /// One row of the recent chat apps, worded.
    ///
    /// @param program  the program's name, or the words for a program without one; its label
    ///                 cuts it short with `…` at the width its column has, and says it all to
    ///                 the pointer
    /// @param answer   what the server did, in words
    /// @param served   whether it took them
    /// @param when     how long ago the last came, and how many, such as "2 minutes ago · ×12"
    private record ClientRow(String program, String answer, boolean served, String when) {
        static ClientRow of(HostAccess.AguiClient client, Instant now, Lang.HostAccessPage words, Lang lang, String genie) {
            String whole = client.program().isBlank() ? words.A_PROGRAM_WITHOUT_A_NAME() : client.program();
            String answer = switch (client.answer()) {
                case HostAccess.AguiAnswer.Served served -> served.username().isEmpty()
                    ? words.CONNECTED_WITH_THE_TOKEN(served.token()) : words.CONNECTED_AS(served.username());
                case HostAccess.AguiAnswer.NoToken _ -> words.REFUSED_IT_SENT_NO_TOKEN();
                case HostAccess.AguiAnswer.UnknownToken _ -> words.REFUSED_A_TOKEN_IT_DOES_NOT_KNOW(genie);
                case HostAccess.AguiAnswer.TooManyUnknownTokens _ -> words.REFUSED_TOO_MANY_WRONG_TOKENS_FROM_ITS_ADDRESS();
                case HostAccess.AguiAnswer.OriginNotAllowed refused -> words.REFUSED_THE_WEB_PAGE_MAY_NOT_USE_IT(refused.origin());
                case HostAccess.AguiAnswer.HostNotServed refused -> words.REFUSED_ADDRESSED_TO_A_NAME_IT_DOES_NOT_ANSWER_TO(refused.host());
            };
            Duration since = Duration.between(client.last(), now);
            String when = DateWordingUtil.ago(since.isNegative() ? Duration.ZERO : since, lang.DATES());
            if (client.requests() > 1) when += " · ×" + client.requests();
            return new ClientRow(whole, answer, client.answer() instanceof HostAccess.AguiAnswer.Served, when);
        }
    }

    /// A chat app: the dot, its name, what the server did, and when, as the page's width lets
    /// them stand: in one line on a wide page, and what the server did under the name on a
    /// narrower one, where it would be squeezed into a few words a line.
    ///
    ///     from CLIENT_IN_ONE_LINE_FROM   [● ChatApp/1.2 (Linux)   Connected, with the token 3f9a…   2 minutes ago]
    ///     narrower                       [● ChatApp/1.2 (Linux)                                     2 minutes ago]
    ///                                    [  Connected, with the token 3f9a…                                       ]
    private UIForPanel<JPanel> clientRow(ClientRow row) {
        return
            panel().withLayout(page.state.viewAs(Layout.class, it -> Headroom.pageWidth(it) >= CLIENT_IN_ONE_LINE_FROM ? CLIENT_IN_ONE_LINE : CLIENT_IN_TWO_LINES))
            .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add(ViewPartsUtil.dot(page.palette.viewAs(Color.class, p -> row.served() ? p.FLAME() : p.TROUBLE()), 7))
            .add(
                label(row.program()).withTooltip(row.program())
                .withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().MONO()).size(12).color(t.palette().TEXT())))
            )
            .add(ViewPartsUtil.wrapped(theme, Val.of(row.answer()), p -> row.served() ? p.SUBTEXT() : p.TROUBLE(), Val.of(true)))
            .add(
                label(row.when())
                .withStyle(theme, (t, it) -> it.componentFont(f -> f.family(t.fonts().FONT()).size(11).color(t.palette().SUBTEXT())))
            );
    }

    // ─── tokens ────────────────────────────────────────────────────────────────────────────

    /// The tokens, in a well: a row for each hash, the new token while there is one, and New
    /// token under them.
    UIForBox<JBox> tokens() {
        Val<Boolean> none = rows.viewAs(Boolean.class, Tuple::isEmpty);
        return
            box().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 8)
            .add(WHOLE, whatALoginIs.headed(page.section(words.viewAsString(Lang.HostAccessPage::TOKENS), Val.of(true)),
                words.viewAsString(Lang.HostAccessPage::TOKENS), List.of(
                    Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                    Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::A_TOKEN_IS_HARD_TO_TYPE_A_LOGIN_IS_NOT)),
                    Explanation.Paragraph.strong(words.viewAsString(Lang.HostAccessPage::THE_APP_MAKES_THE_TOKEN_FROM_YOUR_USERNAME_AND_PASSWORD)),
                    Explanation.Paragraph.plain(Viewable.of(String.class, words, page.genieName, Lang.HostAccessPage::AFTER_10_WRONG_TOKENS_FROM_ONE_ADDRESS))
                )))
            .add(WHOLE, ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::GENIES_KEEPS_ONLY_A_HASH_OF_EACH_TOKEN), Val.of(true)))
            .add(WHOLE,
                panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 0, 0)
                .withStyle(Themed.of(page.changeable, theme), (themed, it) -> {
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
                    .add("growx, wmin 0", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::NO_TOKENS_YET), Val.of(true)))
                )
                .add(WHOLE,
                    panel().withFlowLayout(UI.HorizontalAlignment.LEFT, 8, 6)
                    .withMinSize(0, 0)
                    .isVisibleIf(none.viewAs(Boolean.class, it -> !it))
                    .withStyle(page.palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()).padding(2, 4, 2, 4))
                    .addAll(rows, row -> UI.of(UI.use(page.look, () -> hashRow(row).get(JPanel.class))))
                )
                .add(WHOLE, newOne().isVisibleIf(fresh.viewAs(Boolean.class, it -> !it.isEmpty())))
                .add(WHOLE,
                    box("ins 2 12 2 8, fillx, hidemode 3", "[][grow]")
                    .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
                    .add(ViewPartsUtil.oneOf(theme, List.of(
                            ViewPartsUtil.Choice.of(HostAccess.AguiWay.TOKEN, words.viewAsString(Lang.HostAccessPage::TOKEN)),
                            ViewPartsUtil.Choice.of(HostAccess.AguiWay.LOGIN, words.viewAsString(Lang.HostAccessPage::FROM_USERNAME_AND_PASSWORD))),
                        way, page.changeable, page.state.viewAs(Boolean.class, it -> HostAccessPage.wideColumnWidth(Headroom.pageWidth(it)) >= WAYS_IN_A_ROW_FROM),
                        chosen -> way.set(From.VIEW, chosen)))
                    .add("right, aligny top",
                        button(words.viewAsString(Lang.HostAccessPage::NEW_TOKEN)).group(Skin.QUIET_BUTTON)
                        .isVisibleIf(way.viewAs(Boolean.class, it -> it == HostAccess.AguiWay.TOKEN))
                        .isEnabledIf(Viewable.of(Boolean.class, page.changeable, Viewable.of(Boolean.class, fresh, copied,
                            (text, didCopy) -> text.isEmpty() || didCopy), (can, ready) -> can && ready))
                        .onClick(_ -> newToken())
                    )
                )
                .add(WHOLE, loginForm().isVisibleIf(Viewable.of(Boolean.class, way, page.awake,
                    (chosen, awake) -> chosen == HostAccess.AguiWay.LOGIN && !awake)))
            );
    }

    /// The login form: the username, the password and the password again, masked; under them
    /// the form's first mistake, or that the login is being made, and Add. Genies makes the
    /// login from them; see [dev.gui.Genies#addAguiLogin].
    private UIForBox<JBox> loginForm() {
        Val<String> mistake = Viewable.of(String.class, page.hostAccess, Theme.langOf(page.state), (it, lang) ->
            it.aguiLogin().mistake(it.draft().agui()).map(wrong -> wrong.words(lang)).orElse(""));
        Val<Boolean> making = login.viewAs(Boolean.class, HostAccess.AguiLogin::making);
        Val<Boolean> canAdd = Viewable.of(Boolean.class, page.changeable, page.hostAccess,
            (can, it) -> can && it.aguiLogin().ready(it.draft().agui()));
        Val<Boolean> canType = Viewable.of(Boolean.class, page.changeable, login, (can, it) -> can && !it.making());
        return
            box("ins 4 12 6 8, fillx, wrap 1, gap 0 8, hidemode 3", "[grow]")
            .add("growx, wmin 0",
                box().withLayout(page.state.viewAs(Layout.class, it -> HostAccessPage.wideColumnWidth(Headroom.pageWidth(it)) >= LOGIN_FIELDS_SIDE_BY_SIDE_FROM
                    ? LOGIN_FIELDS_SIDE_BY_SIDE : LOGIN_FIELDS_ONE_UNDER_THE_OTHER))
                .add(loginField(Lang.HostAccessPage::USERNAME, textField(username).group(Skin.INPUT).isEnabledIf(canType)))
                .add(loginField(Lang.HostAccessPage::PASSWORD, passwordField(password).group(Skin.INPUT).isEnabledIf(canType)))
                .add(loginField(Lang.HostAccessPage::REPEAT_PASSWORD, passwordField(repeat).group(Skin.INPUT).isEnabledIf(canType)))
            )
            .add("growx, wmin 0",
                box("ins 0, fillx, gap 10, hidemode 3", "[grow][]")
                .add("growx, wmin 0, aligny center, split 2, flowy",
                    ViewPartsUtil.wrapped(theme, mistake, Palette::TROUBLE, mistake.viewAs(Boolean.class, it -> !it.isEmpty())))
                .add("growx, wmin 0, aligny center",
                    ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::MAKING_THE_LOGIN), making))
                .add("right",
                    button(words.viewAsString(Lang.HostAccessPage::ADD)).group(Skin.QUIET_BUTTON)
                    .isEnabledIf(canAdd)
                    .onClick(_ -> page.app.addAguiLogin(owner))
                )
            );
    }

    /// One field of the login form, with its label above it.
    private <I extends UIForAnySwing<I, C>, C extends javax.swing.JComponent> UIForBox<JBox> loginField(
        java.util.function.Function<Lang.HostAccessPage, String> label, I field
    ) {
        return
            box("ins 0, fillx, wrap 1, gap 0 4", "[grow]")
            .add(label(words.viewAsString(label)).group(Skin.META))
            .add("growx, wmin 0", field.withStyle(it -> it.padding(4, 8, 4, 8)));
    }

    /// A token's hash, cut short, or a login's username, on a chip of its own, as the chips
    /// flow side by side: with a tag while it is not saved yet, and the button that removes it
    /// while the genie sleeps.
    private UIForPanel<JPanel> hashRow(HashRow row) {
        return
            panel("ins 3 10 3 4, gap 6, hidemode 3", "[][][]")
            .withStyle(page.palette, (p, it) -> it
                .backgroundColor(p.SMOKE())
                .border(1, ViewPartsUtil.withAlpha(p.BORDER(), 140))
                .borderRadius(10))
            .add(
                label(row.login() ? row.username() : row.hash().substring(0, Math.min(HASH_SHOWN, row.hash().length())) + "…")
                .withTooltip(row.login() ? row.hash().substring(0, Math.min(HASH_SHOWN, row.hash().length())) + "…" : row.hash())
                .withStyle(Themed.of(page.changeable, theme), (themed, it) -> it.componentFont(f -> f
                    .family(row.login() ? themed.fonts().FONT() : themed.fonts().MONO()).size(12)
                    .color(themed.item() ? themed.palette().TEXT() : themed.palette().SUBTEXT())))
            )
            .add(
                box("ins 0").isVisibleIf(!row.saved())
                .add(ViewPartsUtil.tag(theme, words.viewAsString(Lang.HostAccessPage::NOT_SAVED)))
            )
            .add(
                button("×").group(Skin.ICON_BUTTON)
                .isVisibleIf(page.awake.viewAs(Boolean.class, it -> !it))
                .isEnabledIf(page.changeable)
                .withTooltip(words.viewAsString(row.login() ? Lang.HostAccessPage::REMOVE_THE_LOGIN : Lang.HostAccessPage::REMOVE_THE_TOKEN))
                .withStyle(theme, (now, it) -> it.padding(0, 6, 0, 6).componentFont(f -> f.family(now.fonts().FONT()).size(14).color(now.palette().SUBTEXT())))
                .onClick(_ -> agui.update(From.VIEW, it -> row.login() ? it.withoutLogin(row.username()) : it.withoutToken(row.hash())))
            );
    }

    /// The token just made, and how it gets into a chat app: first the link, which holds the
    /// address and the token and sets up a chat app in one go, with the address it carries,
    /// Copy the link, and its QR code on request; then, for a chat app that asks for them one by
    /// one, the token alone, masked until the user shows it. That the token is shown now or
    /// never stands first, in brass.
    ///
    ///     [Paste this link into the chat app's address field … Copy it before you save.]
    ///     [Address in the link                                                          ]
    ///     [http://127.0.0.1:7700/                                                       ]
    ///     [This address works on this computer only. …                                  ]
    ///     [(Copy the link)  Show the QR code                                            ]
    ///     [▒▒▒▒  A chat app that scans this code …                                      ]
    ///     [──────────────────────────────────────────────────────────────────────────── ]
    ///     [The token alone, for a chat app that asks for the address and the token …    ]
    ///     [•••••••••••••••••••••••••••••••••••••••••••••••••••••••••••  Show   Copy     ]
    ///
    /// The two buttons under the address stand side by side at every width: they are short.
    ///
    /// Served from anywhere, the address is the lamp's, `lamp:` and its identity. Until the lamp
    /// has one, which it makes when [HostAccess.Serving#ANYWHERE] is saved, there is no link: the
    /// first line says that saving brings it, and only the token alone is offered, in place of the
    /// address, the link and its code. The note under the code then says nothing about
    /// correcting the address, which is the lamp's own.
    private UIForPanel<JPanel> newOne() {
        Val<Boolean> hasALink = waitsForItsAddress.viewAs(Boolean.class, it -> !it);
        Val<Layout> layout = Viewable.of(Layout.class, page.state, codeShown, (it, on) -> {
            int width = HostAccessPage.wideColumnWidth(Headroom.pageWidth(it));
            if (on && width >= QR_LEFT_OF_THE_LINK_FROM) return QR_LEFT_OF_THE_LINK;
            return width >= QR_BESIDE_ITS_WORDS_FROM ? QR_BESIDE_WHAT_IT_HOLDS : QR_ABOVE_WHAT_IT_HOLDS;
        });
        return
            panel().withLayout(layout)
            .withStyle(page.palette, (p, it) -> it
                .backgroundColor(p.TRANSPARENT())
                .borderAt(UI.Edge.TOP, 1, ViewPartsUtil.withAlpha(p.BORDER(), 140))
            )
            .add(
                box("ins 0, fillx, wrap 1, gap 0, hidemode 3", "[grow]")
                .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, Viewable.of(String.class, words, serve, (w, it) -> it == HostAccess.Serving.ANYWHERE
                    ? w.SCAN_THE_CODE_WITH_YOUR_PHONE_OR_PASTE_THE_LINK() : w.PASTE_THE_LINK_INTO_THE_CHAT_APPS_ADDRESS_FIELD()), Palette::BRASS, hasALink))
                .add("growx, wmin 0", ViewPartsUtil.wrapped(theme, words.viewAsString(Lang.HostAccessPage::SAVE_AND_THE_LINK_AND_ITS_CODE_APPEAR_HERE), Palette::BRASS, waitsForItsAddress))
            )
            .add(
                label(words.viewAsString(Lang.HostAccessPage::ADDRESS_IN_THE_LINK))
                .isVisibleIf(hasALink)
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().SUBTEXT())))
            )
            .add(
                textField(address).group(Skin.INPUT)
                .isVisibleIf(hasALink)
                .withStyle(theme, (now, it) -> it.padding(4, 8, 4, 8).componentFont(f -> f.family(now.fonts().MONO()).size(12)))
            )
            .add(ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::THIS_ADDRESS_WORKS_ON_THIS_COMPUTER_ONLY),
                address.viewAs(Boolean.class, AguiPart::leadsHereOnly)))
            .add(
                box("ins 0, gap 8")
                .isVisibleIf(hasALink)
                .add(
                    button(Viewable.of(String.class, linkCopied, words, (done, w) -> done ? w.COPIED() : w.COPY_THE_LINK())).group(Skin.FLAME_BUTTON)
                    .onClick(_ -> {
                        toClipboard(addressAndToken());
                        linkCopied.set(From.VIEW, true);
                    })
                )
                .add(
                    button(Viewable.of(String.class, shown, words, (on, w) -> on ? w.HIDE_THE_CODE() : w.SHOW_THE_CODE())).group(Skin.QUIET_BUTTON)
                    .onClick(_ -> shown.update(From.VIEW, it -> !it))
                )
            )
            .add(UI.of(qr).isVisibleIf(codeShown))
            .add(ViewPartsUtil.note(theme, Viewable.of(String.class, words, serve, (w, it) -> it == HostAccess.Serving.ANYWHERE
                ? w.A_CHAT_APP_THAT_SCANS_THIS_GETS_THE_ADDRESS_AND_THE_TOKEN()
                : w.A_CHAT_APP_THAT_SCANS_THIS_GETS_THE_ADDRESS_AND_THE_TOKEN() + " " + w.CORRECT_THE_ADDRESS_IF_THE_APP_HAS_TO_USE_ANOTHER_ONE()), codeShown))
            .add(
                box("fillx, ins 0", "[grow]").withStyle(page.palette, (p, it) -> it.borderAt(UI.Edge.TOP, 1, ViewPartsUtil.withAlpha(p.BORDER(), 140)))
            )
            .add(ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::THE_TOKEN_ALONE_FOR_A_CHAT_APP_THAT_ASKS_FOR_IT_SEPARATELY), Val.of(true)))
            .add(
                box("ins 0, fillx, gap 6, hidemode 3", "[grow][][]")
                .add("growx, wmin 0",
                    passwordField(fresh).group(Skin.INPUT)
                    .peek(field -> {
                        field.setEditable(false);
                        char mask = field.getEchoChar();
                        Viewable.cast(tokenShown).onChange(From.ALL, it -> field.setEchoChar(tokenShown.get() ? (char) 0 : mask));
                    })
                    .withStyle(theme, (now, it) -> it.padding(4, 8, 4, 8).componentFont(f -> f.family(now.fonts().MONO()).size(12)))
                )
                .add(button(Viewable.of(String.class, tokenShown, words, (on, w) -> on ? w.HIDE() : w.SHOW())).group(Skin.QUIET_BUTTON)
                    .onClick(_ -> tokenShown.update(From.VIEW, it -> !it)))
                .add(
                    button(Viewable.of(String.class, tokenCopied, words, (done, w) -> done ? w.COPIED() : w.COPY())).group(Skin.QUIET_BUTTON)
                    .onClick(_ -> {
                        toClipboard(fresh.get());
                        tokenCopied.set(From.VIEW, true);
                    })
                )
            );
    }

    /// Copies `text`, which has the token in it, so the user has it now.
    private void toClipboard(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        copied.set(From.VIEW, true);
    }

    private static boolean leadsHereOnly(String address) { return address.matches("https?://(127\\.0\\.0\\.1|localhost)([:/].*)?"); }

    // ─── web pages and names ───────────────────────────────────────────────────────────────

    /// The settings few chat apps need, folded away under Advanced: the web pages that may use
    /// the server, and, while it is open to other machines, the names it answers to. Unfolded
    /// from the start for a genie whose page has some, saved or not, so that none is out of sight.
    /// The two texts stand side by side, as the allowlists do, from [#TEXTS_SIDE_BY_SIDE_FROM];
    /// the web pages alone are as wide as the page.
    UIForBox<JBox> advanced() {
        Val<Boolean> sideBySide = page.state.viewAs(Boolean.class, it -> Headroom.pageWidth(it) >= TEXTS_SIDE_BY_SIDE_FROM);
        return
            box("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .add("growx, wmin 0",
                box("ins 0, gap 10, fillx", "[][grow]")
                .add("aligny center",
                    button(Viewable.of(String.class, advanced.open(), words, (open, w) -> (open ? "▾  " : "▸  ") + w.ADVANCED())).group(Skin.QUIET_BUTTON)
                    .onClick(_ -> advanced.toggle())
                )
                .add("growx, wmin 0, aligny center", ViewPartsUtil.note(theme, words.viewAsString(Lang.HostAccessPage::WEB_PAGES_AND_NAMES_ONLY_FOR_BROWSERS_AND_PROXIES), Val.of(true)))
            )
            .add("growx, wmin 0",
                advanced.around(
                    box().withLayout(Viewable.of(Layout.class, sideBySide, open(), (wide, both) -> wide && both ? TEXTS_SIDE_BY_SIDE : TEXTS_ONE_UNDER_THE_OTHER))
                    .add(origins())
                    .add(hosts().isVisibleIf(open())),
                    16,
                    it -> it
                )
            );
    }

    /// Advanced open, at once, if the page has web pages or names for it, saved or not, so that
    /// none is out of sight, and folded otherwise; for the genie the page shows now.
    private void foldAdvancedAsUsed(Optional<Genie> shown) {
        boolean used = shown.map(it -> it.hostAccess().draft().agui()).map(it -> !it.origins().isBlank() || !it.hosts().isBlank()).orElse(false);
        advanced.be(used);
    }

    /// The web pages that may use the server: a text, one per line, with a `?` that says what
    /// a web page's origin is and when it is needed.
    private UIForBox<JBox> origins() {
        Val<String> heading = words.viewAsString(Lang.HostAccessPage::WEB_PAGES_THAT_MAY_USE_IT);
        return page.text(
            whatAnOriginIs.headed(page.section(heading, Val.of(true)), heading, List.of(
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::WHEN_YOU_NEED_THIS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::ONLY_FOR_A_CHAT_APP_THAT_IS_A_WEB_PAGE)),
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::AN_ORIGIN_IS_THE_BEGINNING_OF_AN_ADDRESS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::A_BROWSER_NAMES_THE_ORIGIN_OF_EVERY_PAGE)),
                Explanation.Paragraph.strong(words.viewAsString(Lang.HostAccessPage::THIS_IS_NOT_THE_SERVERS_OWN_ADDRESS))
            )),
            origins, words.viewAsString(Lang.HostAccessPage::ONE_PER_LINE_SUCH_AS_HTTPS_CHAT_EXAMPLE_COM), Val.of(true), LIST_HEIGHT);
    }

    /// The names the server answers to, which only a server open to other machines has: a
    /// text, one per line, with a `?` that says what they are for.
    private UIForBox<JBox> hosts() {
        Val<String> heading = words.viewAsString(Lang.HostAccessPage::NAMES_IT_ANSWERS_TO);
        return page.text(
            whatTheseNamesAreFor.headed(page.section(heading, Val.of(true)), heading, List.of(
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::WHEN_YOU_NEED_THIS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::ONLY_WHEN_IT_IS_REACHED_UNDER_A_NAME_OF_ITS_OWN)),
                Explanation.Paragraph.heading(words.viewAsString(Lang.HostAccessPage::HOW_IT_WORKS)),
                Explanation.Paragraph.plain(words.viewAsString(Lang.HostAccessPage::EVERY_REQUEST_NAMES_THE_HOST_IT_IS_ADDRESSED_TO)),
                Explanation.Paragraph.strong(words.viewAsString(Lang.HostAccessPage::WRITE_THE_HOST_NAME_ALONE))
            )),
            hosts, words.viewAsString(Lang.HostAccessPage::BESIDES_LOCALHOST_ONE_PER_LINE_SUCH_AS_AGENT_EXAMPLE_COM), Val.of(true), LIST_HEIGHT);
    }

    /// Whether the server is open to other machines, and so has names to answer to.
    Val<Boolean> open() { return serve.viewAs(Boolean.class, it -> it == HostAccess.Serving.OPEN); }
}
