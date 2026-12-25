package dev.gui.model;

import java.net.URI;
import java.time.Instant;
import java.util.Optional;

import dev.cli.LampAguiToken;
import sprouts.Tuple;

/// A genie's host access as its page shows it: what its agent may do on this computer, what
/// guards each of its requests, the folders it may read and change, the instructions for the
/// checker, and which web servers in its sandbox this computer's browser may open.
///
/// All live in the genie's lamp, as `may`, `guards`, `read_allowlist`, `change_allowlist` and
/// `checker_instructions` under `[host_access]` in its `oillamp.toml`, and `publish` and `ports`
/// under `[web]`. [Rules] has one value for each, with the same names, as the Lamp API's
/// `LampConfig.HostAccess` and `LampConfig.Web` have them. There is no permission system here: oillamp
/// checks the allowlists itself, and the checker, another AI model, reads the instructions as
/// the user wrote them.
///
/// The lamp's file can only be changed while the genie sleeps, since a session reads it as it
/// starts; the page says so while it is awake. While it is awake, its lamp has web servers open
/// to this computer's browser: [#webPorts], the ones the file lists and the ones the agent
/// opened.
///
/// @param read      whether the settings were read from the lamp yet
/// @param lamp      whether the genie has a lamp yet. One that never woke has none, so there is
///                  no file to keep the settings in
/// @param saved     the rules as the lamp's file has them
/// @param draft     the rules as the page shows them, which the user changes until they save
/// @param busy      whether a save is on its way to the lamp
/// @param problem   what failed last, the reading or the save, with why in the lamp's words; empty
///                  when it did not
/// @param webPorts  the web servers in its sandbox that this computer's browser can open now, as
///                  the lamp's session said last; none while the lamp is out
/// @param userWideMcp the MCP servers `~/.config/oillamp/config.toml` lists for every lamp of
///                  the user, which Genies shows and does not change
/// @param aguiServer the AG-UI server the lamp's session runs, as it said last; empty while it
///                  runs none, and while the lamp is out
/// @param wakeWaits whether the user asked the genie to wake while the page had changes that
///                  are not saved, and it waits until they save or discard them. Never while
///                  there are none
/// @param aguiWay   how the AG-UI part adds a way in for a chat app: a token or a login
/// @param aguiLogin the AG-UI part's login form, as the user fills it in. Neither it nor
///                  [#aguiWay] is a change to save: they are not in the lamp's file
/// @param aguiIdentity the lamp's address for the user's own devices, with [Serving#ANYWHERE]:
///                  its identity, 52 base32 characters, as the lamp's configuration said last,
///                  read or saved, or its running session. The lamp makes its key when
///                  [Serving#ANYWHERE] is saved, so it is known from then on, asleep too; empty
///                  while the lamp's file serves otherwise
public record HostAccess(
    boolean read,
    boolean lamp,
    Rules saved,
    Rules draft,
    boolean busy,
    Optional<Problem> problem,
    Tuple<WebPort> webPorts,
    Tuple<McpServer> userWideMcp,
    Optional<AguiServer> aguiServer,
    boolean wakeWaits,
    AguiWay aguiWay,
    AguiLogin aguiLogin,
    Optional<String> aguiIdentity
) {

    public HostAccess {
        wakeWaits = wakeWaits && !saved.equals(draft);
    }

    /// What failed last, which the page says until the next save. Each says why in `reason`, in
    /// the words of the lamp, which stay as oillamp put them; what failed is said in the language
    /// Genies speaks with [#words(Lang)].
    public sealed interface Problem {
        /// Why it failed, as oillamp said.
        String reason();

        /// Reading the settings from the lamp's file.
        record CouldNotRead(String reason) implements Problem {}
        /// Saving them to it.
        record CouldNotSave(String reason) implements Problem {}

        /// What failed and why, in `lang`.
        default String words(Lang lang) {
            Lang.HostAccessPage words = lang.HOST_ACCESS_PAGE();
            return switch (this) {
                case CouldNotRead it -> words.THE_HOST_ACCESS_COULD_NOT_BE_READ(it.reason());
                case CouldNotSave it -> words.OILLAMP_COULD_NOT_SAVE_IT(it.reason());
            };
        }
    }

    public static final HostAccess UNREAD = new HostAccess(false, false, Rules.DEFAULTS, Rules.DEFAULTS, false, Optional.empty(), Tuple.of(WebPort.class), Tuple.of(McpServer.class), Optional.empty(), false, AguiWay.TOKEN, AguiLogin.EMPTY, Optional.empty());

    /// What the agent may do on this computer: `may` in the lamp's file. A ladder: each step
    /// allows everything the one before it does, and more.
    public enum May {
        /// Nothing: host access is off, and the agent has no tools to reach this computer.
        NOTHING,
        /// List folders, read files, copy a file into the sandbox, show a document.
        READ,
        /// Also write and edit files, copy a file out of the sandbox, open a web page, show a
        /// notification.
        READ_CHANGE,
        /// Also run commands, which can do anything the user can.
        READ_CHANGE_RUN
    }

    /// What every request passes before it happens: `guards` in the lamp's file. A chain, always
    /// in this order, each value adding one guard to the one before it: the allowlists, which
    /// oillamp checks itself; the checker, another AI model, which judges the request against
    /// the checker instructions; the user, asked about every command, and about a path outside
    /// the allowlists.
    public enum Guards {
        /// The allowlists alone. No model judges anything, and nobody is asked.
        ALLOWLISTS,
        /// The allowlists, then the checker.
        ALLOWLISTS_CHECKER,
        /// The allowlists, then the checker, then the user.
        ALLOWLISTS_CHECKER_USER;

        /// Whether the checker judges each request.
        public boolean checks() { return this != ALLOWLISTS; }
    }

    /// The user's settings for the genie, as the page edits them: one value for each a person
    /// decides on in the lamp's file. The allowlists are text, one folder per line, as the page
    /// shows them; [#readFolders()] and [#changeFolders()] are the folders the file lists.
    ///
    /// @param may                 what the agent may do on this computer
    /// @param guards              what each request passes before it happens
    /// @param readAllowlist       the folders it may read, one per line, such as `~/Documents`
    /// @param changeAllowlist     the folders it may read and change, and start commands in, one
    ///                            per line
    /// @param checkerInstructions what the checker judges each request against, in the user's
    ///                            own words, as they wrote them; unused with [Guards#ALLOWLISTS]
    /// @param web                 which web servers in its sandbox this computer's browser may open
    /// @param network             where its sandbox may connect to: `[network]`
    /// @param mcpServers          the lamp's own MCP servers, `[[network.mcp]]`, each with the
    ///                            token the user pasted for it, which Genies keeps apart
    /// @param agui                whether other chat apps may talk to it while it is awake: `[agui]`
    /// @param acp                 what an editor that works with it over ACP may do: `[acp]`
    public record Rules(May may, Guards guards, String readAllowlist, String changeAllowlist, String checkerInstructions, Web web,
                        Network network, Tuple<McpServer> mcpServers, Agui agui, Acp acp) {

        /// What oillamp's file says when nobody changed it: off, with the checker among the
        /// guards should it be turned on, and the whole home folder in both allowlists; and
        /// opencode's web server listed; and oillamp's own network rules.
        public static final Rules DEFAULTS = new Rules(May.NOTHING, Guards.ALLOWLISTS_CHECKER, "~", "~", "", Web.DEFAULTS);

        /// The host access and the web servers, with the other tables as oillamp's file has them
        /// when nobody changed them.
        public Rules(May may, Guards guards, String readAllowlist, String changeAllowlist, String checkerInstructions, Web web) {
            this(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, Network.DEFAULTS, Tuple.of(McpServer.class), Agui.DEFAULTS, Acp.DEFAULTS);
        }

        public Rules withMay(May may)                                 { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withGuards(Guards guards)                        { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withReadAllowlist(String readAllowlist)          { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withChangeAllowlist(String changeAllowlist)      { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withCheckerInstructions(String checkerInstructions) { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withWeb(Web web)                                 { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withNetwork(Network network)                     { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withMcpServers(Tuple<McpServer> mcpServers)      { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withAgui(Agui agui)                              { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }
        public Rules withAcp(Acp acp)                                 { return new Rules(may, guards, readAllowlist, changeAllowlist, checkerInstructions, web, network, mcpServers, agui, acp); }

        /// With `server` in place of the one at `index`.
        public Rules withMcpServer(int index, McpServer server) { return withMcpServers(mcpServers.setAt(index, server)); }

        /// These rules with the `[host_access]` table of `other`.
        public Rules withHostAccessOf(Rules other) {
            return new Rules(other.may, other.guards, other.readAllowlist, other.changeAllowlist, other.checkerInstructions, web, network, mcpServers, agui, acp);
        }

        /// These rules with the tables of the Web part, `[web]` and `[network]`, of `other`.
        public Rules withWebOf(Rules other) { return withWeb(other.web).withNetwork(other.network); }

        /// The rules as the lamp's file lists them: each allowlist one folder per line.
        public static Rules of(May may, Guards guards, Tuple<String> readFolders, Tuple<String> changeFolders, String checkerInstructions, Web web) {
            return new Rules(may, guards, String.join("\n", readFolders), String.join("\n", changeFolders), checkerInstructions, web);
        }

        /// The folders of the read allowlist: its lines, without blank ones and the spaces around each.
        public Tuple<String> readFolders() { return folders(readAllowlist); }

        /// The folders of the change allowlist, as [#readFolders()].
        public Tuple<String> changeFolders() { return folders(changeAllowlist); }

        /// Whether the agent may do anything on this computer at all.
        public boolean on() { return may != May.NOTHING; }

        /// Whether commands would run with nothing but the allowlists in their way: no checker,
        /// and nobody asked. Allowed, since it is the user's computer, but the page warns about it
        /// loudly, as oillamp does.
        public boolean runsCommandsUnchecked() {
            return may == May.READ_CHANGE_RUN && !guards.checks();
        }

        /// What keeps these rules from being saved, as oillamp would refuse them; empty when
        /// nothing does. The first one found: in `[host_access]`, then in `[network]` and `[web]`,
        /// then in the lamp's own MCP servers, then in `[agui]`.
        public Optional<Mistake> mistake() {
            return hostAccessMistake().or(this::webMistake).or(this::mcpMistake).or(agui::mistake);
        }

        /// What keeps the `[agui]` table from being saved: see [Agui#mistake()].
        public Optional<Mistake> aguiMistake() { return agui.mistake(); }

        /// What keeps the lamp's own MCP servers from being saved: the first server, from the
        /// top, with a name, an address, a token variable or a description that oillamp would
        /// refuse, or with the name of one above it.
        public Optional<Mistake> mcpMistake() {
            for (int i = 0; i < mcpServers.size(); i++) {
                McpServer server = mcpServers.get(i);
                String name = server.name().strip();
                if (!name.matches(McpServer.NAME) || name.equals("oillamp")) return Optional.of(new Mistake.NotAServerName(name));
                for (int j = 0; j < i; j++)
                    if (mcpServers.get(j).name().strip().equals(name)) return Optional.of(new Mistake.ServerListedTwice(name));
                if (server.address().isEmpty()) return Optional.of(new Mistake.NotAServerAddress(server.url().strip()));
                if (!server.tokenEnv().isBlank() && !server.tokenEnv().strip().matches(McpServer.VARIABLE))
                    return Optional.of(new Mistake.NotAVariable(server.tokenEnv().strip()));
                if (server.description().strip().contains("\n") || server.description().strip().length() > McpServer.LONGEST_DESCRIPTION)
                    return Optional.of(new Mistake.DescriptionTooLong(name));
            }
            return Optional.empty();
        }

        /// What keeps the `[host_access]` table of these rules from being saved, as
        /// [#mistake()]: a folder of the read allowlist, then of the change allowlist, then the
        /// checker instructions.
        public Optional<Mistake> hostAccessMistake() {
            for (String folder : readFolders().addAll(changeFolders())) {
                if (folder.contains(":")) return Optional.of(new Mistake.HoldsAColon(folder));
                if (!folder.equals("~") && !folder.startsWith("~/") && !folder.startsWith("/"))
                    return Optional.of(new Mistake.NotAFolder(folder));
            }
            if (on() && guards.checks() && checkerInstructions.isBlank())
                return Optional.of(new Mistake.NoCheckerInstructions());
            return Optional.empty();
        }

        /// What keeps the tables of the Web part, `[network]` and `[web]`, of these rules from
        /// being saved, as [#mistake()]: a rule, from the top, then the name of a listed port.
        public Optional<Mistake> webMistake() {
            Optional<Mistake> network = this.network.mistake();
            if (network.isPresent()) return network;
            for (ListedPort port : web.ports())
                if (!port.name().matches(ListedPort.NAME))
                    return Optional.of(new Mistake.NotAPortName(port.name()));
            return Optional.empty();
        }

        private static Tuple<String> folders(String lines) { return HostAccess.lines(lines); }
    }

    /// The lines of `text`, without blank ones and the spaces around each: a list as the page
    /// shows it, one item per line.
    public static Tuple<String> lines(String text) {
        Tuple<String> lines = Tuple.of(String.class);
        for (String line : text.split("\n", -1))
            if (!line.isBlank()) lines = lines.add(line.strip());
        return lines;
    }

    /// `items`, one per line, as the page shows a list.
    public static String lines(Tuple<String> items) { return String.join("\n", items); }

    /// What keeps rules from being saved, said in the language Genies speaks with
    /// [#words(Lang)].
    public sealed interface Mistake {
        /// A line of an allowlist that is not `~`, does not start with `~/`, and is not absolute.
        record NotAFolder(String line) implements Mistake {}
        /// A line of an allowlist with a colon in it, which oillamp keeps between folders.
        record HoldsAColon(String line) implements Mistake {}
        /// No checker instructions, while the checker is among the guards of a genie that may do
        /// something: the checker would have nothing to judge against.
        record NoCheckerInstructions() implements Mistake {}
        /// A listed port's name that is not [ListedPort#NAME]. A comma or an equals sign could not
        /// even be sent to oillamp, which keeps them between the ports and their names.
        record NotAPortName(String name) implements Mistake {}
        /// A network rule, the `number`th from the top, counted from 1, without a name, which the
        /// network log and a refused program's `403` would quote.
        record NoRuleLabel(int number) implements Mistake {}
        /// A host of a network rule that is neither a name, `*.` and a name, nor `*`.
        record NotAHost(String line) implements Mistake {}
        /// A port of a network rule that is neither a number nor a range such as `8000-8100`.
        record NotAPortOrRange(String line) implements Mistake {}
        /// A network of a network rule that is not an address with a prefix length, such as
        /// `10.0.0.0/8`.
        record NotANetwork(String line) implements Mistake {}
        /// An MCP server's name that is not up to 32 lowercase letters, digits and dashes, or is
        /// `oillamp`, which oillamp's own tools have.
        record NotAServerName(String name) implements Mistake {}
        /// Two MCP servers of the lamp with the same name.
        record ServerListedTwice(String name) implements Mistake {}
        /// An MCP server's address that is not `http://` or `https://` with a host.
        record NotAServerAddress(String url) implements Mistake {}
        /// A token variable that is not the name of an environment variable.
        record NotAVariable(String name) implements Mistake {}
        /// A description of the MCP server `name` of more than one line or 300 characters.
        record DescriptionTooLong(String name) implements Mistake {}
        /// An AG-UI port that is not a number from 1024 to 65535.
        record NotAPortNumber(String port) implements Mistake {}
        /// An AG-UI server with no token: no chat app could sign in.
        record NoTokenYet() implements Mistake {}
        /// A web page allowed to use the AG-UI server that is not `http://` or `https://` with a
        /// host and maybe a port.
        record NotAnOrigin(String line) implements Mistake {}
        /// A name the AG-UI server answers to that is not a lowercase host name.
        record NotAHostName(String line) implements Mistake {}

        /// What is wrong, in `lang`.
        default String words(Lang lang) {
            Lang.HostAccessPage words = lang.HOST_ACCESS_PAGE();
            return switch (this) {
                case NotAFolder it -> words.IS_NOT_A_FOLDER_WRITE_ONE_STARTING_WITH_A_TILDE_OR_A_SLASH(it.line());
                case HoldsAColon it -> words.HOLDS_A_COLON_WHICH_A_FOLDER_HERE_CANNOT(it.line());
                case NoCheckerInstructions _ -> words.THE_CHECKER_NEEDS_INSTRUCTIONS_WRITE_THEM_OR_CHOOSE_ALLOWLISTS_ALONE();
                case NotAPortName it -> words.CANNOT_NAME_A_PORT_USE_LOWERCASE_LETTERS_DIGITS_AND_DASHES(it.name());
                case NoRuleLabel it -> words.RULE_HAS_NO_NAME_GIVE_IT_ONE(it.number());
                case NotAHost it -> words.IS_NOT_A_HOST_WRITE_A_NAME_A_STAR_DOT_AND_A_NAME_OR_A_STAR(it.line());
                case NotAPortOrRange it -> words.IS_NOT_A_PORT_WRITE_A_NUMBER_OR_A_RANGE(it.line());
                case NotANetwork it -> words.IS_NOT_A_NETWORK_WRITE_AN_ADDRESS_WITH_ITS_PREFIX(it.line());
                case NotAServerName it -> words.CANNOT_NAME_AN_MCP_SERVER(it.name());
                case ServerListedTwice it -> words.TWO_MCP_SERVERS_ARE_CALLED(it.name());
                case NotAServerAddress it -> words.IS_NOT_AN_MCP_SERVERS_ADDRESS(it.url());
                case NotAVariable it -> words.IS_NOT_THE_NAME_OF_AN_ENVIRONMENT_VARIABLE(it.name());
                case DescriptionTooLong it -> words.THE_DESCRIPTION_OF_IS_TOO_LONG(it.name());
                case NotAPortNumber it -> words.IS_NOT_A_PORT_FOR_AG_UI(it.port());
                case NoTokenYet _ -> words.MAKE_A_TOKEN_FIRST_WITHOUT_ONE_NO_CHAT_APP_CAN_SIGN_IN();
                case NotAnOrigin it -> words.IS_NOT_A_WEB_PAGES_ORIGIN(it.line());
                case NotAHostName it -> words.IS_NOT_A_HOST_NAME(it.line());
            };
        }
    }

    public HostAccess withDraft(Rules draft)       { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    /// With `saved` as what the lamp's file has, and the page still showing its draft.
    public HostAccess withSaved(Rules saved)       { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    public HostAccess withBusy(boolean busy)       { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    public HostAccess withProblem(Problem problem) { return new HostAccess(read, lamp, saved, draft, busy, Optional.of(problem), webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    public HostAccess noProblem()                  { return new HostAccess(read, lamp, saved, draft, busy, Optional.empty(), webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    public HostAccess withWebPorts(Tuple<WebPort> webPorts) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    /// With `server` as the AG-UI server the lamp's session runs now, as it said last.
    public HostAccess withAguiServer(Optional<AguiServer> server) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, server, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }
    /// With `identity` as the lamp's address for the user's own devices: [#aguiIdentity].
    public HostAccess withAguiIdentity(Optional<String> identity) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, aguiLogin, identity); }

    /// The address a chat app probably reaches the AG-UI server at, as the page shows it: with
    /// [Serving#ANYWHERE], `lamp:` and the lamp's [#aguiIdentity], the same wherever the chat app
    /// is, and empty while Genies does not know it yet; otherwise [Agui#likelyAddress()].
    public String likelyAguiAddress() {
        if (draft.agui().serve() == Serving.ANYWHERE) return aguiIdentity.map(it -> "lamp:" + it).orElse("");
        return draft.agui().likelyAddress();
    }

    /// Whether the page serves [Serving#ANYWHERE] and Genies does not know the lamp's address
    /// yet, so a link to it cannot be made until [Serving#ANYWHERE] is saved: the lamp makes its
    /// key then, and the answer to saving names the address.
    public boolean waitsForItsAguiAddress() {
        return draft.agui().serve() == Serving.ANYWHERE && aguiIdentity.isEmpty();
    }
    /// With the genie waiting, or not, to wake until the changes on the page are saved or
    /// discarded. It cannot wait while there are none.
    /// With `way` chosen for adding a way in on the AG-UI part. Leaving [AguiWay#LOGIN]
    /// forgets what the login form held, the passwords above all.
    public HostAccess withAguiWay(AguiWay way) {
        return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, way,
            way == AguiWay.LOGIN ? aguiLogin : AguiLogin.EMPTY, aguiIdentity);
    }
    /// With the AG-UI part's login form as the user filled it in.
    public HostAccess withAguiLogin(AguiLogin login) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, wakeWaits, aguiWay, login, aguiIdentity); }
    public HostAccess withWakeWaiting(boolean waits) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, userWideMcp, aguiServer, waits, aguiWay, aguiLogin, aguiIdentity); }

    /// Read from the lamp, or saved to it: what the page shows is what the file has.
    public HostAccess readAs(boolean lamp, Rules rules) {
        return new HostAccess(true, lamp, rules, rules, false, Optional.empty(), webPorts, userWideMcp, aguiServer, false, aguiWay, aguiLogin, aguiIdentity);
    }

    /// The parts of the page whose changes are not saved yet, in the order of their buttons:
    /// [GeniesState.AccessTab#HOST], [GeniesState.AccessTab#WEB], [GeniesState.AccessTab#MCP],
    /// [GeniesState.AccessTab#AGUI] and [GeniesState.AccessTab#ACP]. Empty when the page shows what the lamp has.
    public Tuple<GeniesState.AccessTab> unsaved() {
        var parts = Tuple.of(GeniesState.AccessTab.class);
        if (hostAccessChanged()) parts = parts.add(GeniesState.AccessTab.HOST);
        if (webChanged()) parts = parts.add(GeniesState.AccessTab.WEB);
        if (mcpChanged()) parts = parts.add(GeniesState.AccessTab.MCP);
        if (aguiChanged()) parts = parts.add(GeniesState.AccessTab.AGUI);
        if (acpChanged()) parts = parts.add(GeniesState.AccessTab.ACP);
        return parts;
    }

    /// What keeps the changes of all the [#unsaved()] parts from being saved together: the first
    /// mistake of one of them, in their order.
    public Optional<Mistake> unsavedMistake() {
        if (hostAccessChanged() && draft.hostAccessMistake().isPresent()) return draft.hostAccessMistake();
        if (webChanged() && draft.webMistake().isPresent()) return draft.webMistake();
        if (mcpChanged() && draft.mcpMistake().isPresent()) return draft.mcpMistake();
        if (aguiChanged() && draft.aguiMistake().isPresent()) return draft.aguiMistake();
        return Optional.empty();
    }

    /// With every part on the page as the lamp's file has it: the user's changes discarded, and
    /// so nothing for a wake to wait for.
    public HostAccess withoutChanges() { return withDraft(saved); }

    /// Whether the AG-UI server that runs serves other settings than the lamp's file has, as
    /// after the file was changed by hand while the genie was awake: they take effect when it
    /// wakes next.
    public boolean aguiServerDiffers() {
        return aguiServer.map(server -> !server.settings().equals(saved.agui())).orElse(false);
    }

    /// Whether the page shows an `[agui]` table the lamp's file does not have yet: the AG-UI part.
    public boolean aguiChanged() { return !draft.agui().equals(saved.agui()); }

    /// With the `[agui]` table on the page as the lamp's file has it, and the others as the user
    /// left them.
    public HostAccess withoutAguiChanges() { return withDraft(draft.withAgui(saved.agui())); }

    /// Whether the page shows an `[acp]` table the lamp's file does not have yet: the ACP part.
    public boolean acpChanged() { return !draft.acp().equals(saved.acp()); }

    /// With the `[acp]` table on the page as the lamp's file has it, and the others as the user
    /// left them.
    public HostAccess withoutAcpChanges() { return withDraft(draft.withAcp(saved.acp())); }

    /// With `servers` as the user-wide MCP servers, which every lamp of the user gets.
    public HostAccess withUserWideMcp(Tuple<McpServer> servers) { return new HostAccess(read, lamp, saved, draft, busy, problem, webPorts, servers, aguiServer, wakeWaits, aguiWay, aguiLogin, aguiIdentity); }

    /// Whether the page shows MCP servers, or tokens for them, that the lamp and Genies do not
    /// keep yet: the MCP part.
    public boolean mcpChanged() { return !draft.mcpServers().equals(saved.mcpServers()); }

    /// With the lamp's own MCP servers and their tokens on the page as they are kept, and the
    /// other tables as the user left them.
    public HostAccess withoutMcpChanges() { return withDraft(draft.withMcpServers(saved.mcpServers())); }

    /// Whether the page shows rules the lamp's file does not have yet.
    public boolean changed() { return !draft.equals(saved); }

    /// Whether the page shows a `[host_access]` table the lamp's file does not have yet: one of
    /// the five settings in it differs.
    public boolean hostAccessChanged() { return !saved.withHostAccessOf(draft).equals(saved); }

    /// Whether the page shows a `[web]` or a `[network]` table the lamp's file does not have
    /// yet: the tables of the Web part.
    public boolean webChanged() { return !draft.web().equals(saved.web()) || !draft.network().equals(saved.network()); }

    /// With the `[host_access]` table on the page as the lamp's file has it, and the `[web]`
    /// table as the user left it: Undo changes on the part of the page that shows the first.
    public HostAccess withoutHostAccessChanges() { return withDraft(draft.withHostAccessOf(saved)); }

    /// With the tables of the Web part, `[web]` and `[network]`, on the page as the lamp's file
    /// has them, and the others as the user left them.
    public HostAccess withoutWebChanges() { return withDraft(draft.withWebOf(saved)); }

    /// Where this computer's browser opens `listed`, a port the lamp's file lists, while its
    /// session published it; empty while it did not, such as with publishing off.
    public Optional<WebPort> published(ListedPort listed) {
        return webPorts.stream().filter(listed::names).findFirst();
    }

    /// The web servers the agent opened this session, which the lamp's file does not list: each
    /// open port that none of the listed ports names. The file as the lamp read it is [#saved()],
    /// since it cannot change while the lamp is lit.
    public Tuple<WebPort> openedThisSession() {
        return webPorts.removeIf(port -> saved.web().ports().any(listed -> listed.names(port)));
    }

    // ─── web servers ───────────────────────────────────────────────────────────────────────

    /// Which web servers in the genie's sandbox this computer's browser may open: `publish` and
    /// `ports` under `[web]` in the lamp's file.
    ///
    /// @param publish which ports the lamp publishes
    /// @param ports   the listed ports, which it publishes each time it wakes, unless `publish`
    ///                is [Publish#OFF]
    public record Web(Publish publish, Tuple<ListedPort> ports) {

        /// What oillamp's file says when nobody changed it: the listed ports, which are opencode's
        /// on 4096.
        public static final Web DEFAULTS = new Web(Publish.LISTED, Tuple.of(ListedPort.class, new ListedPort("opencode", 4096)));

        public Web withPublish(Publish publish) { return new Web(publish, ports); }

        /// With `port` listed after the others.
        public Web with(ListedPort port) { return new Web(publish, ports.add(port)); }

        /// Without `port` among the listed ones.
        public Web without(ListedPort port) { return new Web(publish, ports.remove(port)); }
    }

    /// Which web servers the lamp publishes to this computer's browser: `publish` in the lamp's
    /// file. A ladder: each step publishes what the one before it does, and more. A page opened
    /// from a published port runs in the user's browser, where it can reach their other local
    /// web servers; that is why [#OFF] exists.
    public enum Publish {
        /// Nothing, whatever the file lists.
        OFF,
        /// The listed ports, and no others.
        LISTED,
        /// The listed ports, and each port the agent opens while it is awake, once the user
        /// allowed it.
        ASK,
        /// The listed ports, and every port the agent opens while it is awake, unasked.
        ANY
    }

    /// A port the lamp's file lists under `[web]`: a name that says what it is for, and the
    /// port inside the sandbox it names.
    ///
    /// @param name        such as `opencode`
    /// @param sandboxPort such as `4096`
    public record ListedPort(String name, int sandboxPort) {

        /// What a name may be, as oillamp has it: up to 32 lowercase letters, digits and dashes.
        public static final String NAME = "[a-z0-9-]{1,32}";

        /// The port the user typed: `name`, without the spaces around it, and `port`, a whole
        /// number. Empty while either is missing, or the port is not a number a port can be.
        /// Whether oillamp accepts them, it says as the page is saved.
        public static Optional<ListedPort> typed(String name, String port) {
            String number = port.strip();
            if (name.isBlank() || !number.matches("[0-9]{1,5}")) return Optional.empty();
            return Optional.of(new ListedPort(name.strip(), Integer.parseInt(number)));
        }

        /// Whether this is the listed port that `open` is.
        boolean names(WebPort open) { return name.equals(open.name()) && sandboxPort == open.sandboxPort(); }
    }

    /// A web server in the genie's sandbox that this computer's browser can open while its lamp
    /// is lit: an opening into the sandbox, not a promise that anything answers there.
    ///
    /// @param name        what the lamp calls it: the name the file lists it by, such as
    ///                    `opencode`, or, for one the agent opened, such as `port-5173`
    /// @param sandboxPort the port inside the sandbox, such as `4096`
    /// @param link        what to open in a browser, such as `http://k3v7x2ab.localhost:41237/`
    /// @param program     the command line of the program that listened on a port the agent
    ///                    opened, as the lamp found it, such as `python3 -m http.server 5173`;
    ///                    empty for a listed port, whose name says what it is for, and when the
    ///                    lamp could not tell
    public record WebPort(String name, int sandboxPort, URI link, String program) {}

    // ─── where the sandbox may connect to ──────────────────────────────────────────────────

    /// What the network policy does with a connection from the sandbox: `default`, for one no
    /// rule matches, and each rule's `action`.
    public enum Decision {
        /// The connection goes through.
        ALLOW,
        /// The connection is refused.
        DENY
    }

    /// Where the genie's sandbox may connect to: the `[network]` table of the lamp's file.
    ///
    /// Every connection from the sandbox goes through oillamp's proxy on this computer, which
    /// checks [#rules()] from the top; the first rule that matches decides, and [#byDefault()]
    /// decides for a connection no rule matches. The model service, the MCP servers and the
    /// [#forwards()] are not connections of that kind: oillamp makes them itself, apart from the
    /// rules, so they work whatever the rules say.
    ///
    /// @param byDefault     `default`: what happens to a connection no rule matches
    /// @param logAllowed    `log_allowed`: whether the network log records allowed connections
    ///                      too, not only refused ones
    /// @param consoleDenied `console_denied`: whether a refused connection is reported as it
    ///                      happens
    /// @param rules         `[[network.rules]]`, in the order they are checked
    /// @param forwards      `[[network.forwards]]`
    public record Network(Decision byDefault, boolean logAllowed, boolean consoleDenied, Tuple<Rule> rules, Tuple<Forward> forwards) {

        /// What a lamp's file says when nobody changed it: the internet allowed, except Eden AI's
        /// global endpoint and the private, internal and loopback networks, as oillamp ships it.
        public static final Network DEFAULTS = new Network(Decision.ALLOW, true, true, Tuple.of(Rule.class,
            new Rule("Eden AI only through its EU endpoint", Decision.DENY, "api.edenai.run", "", ""),
            new Rule("block private, internal and loopback ranges", Decision.DENY, "", "",
                lines(Tuple.of(String.class, "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "127.0.0.0/8",
                    "169.254.0.0/16", "0.0.0.0/8", "0:0:0:0:0:0:0:1/128", "0:0:0:0:0:0:0:0/128", "fc00:0:0:0:0:0:0:0/7", "fe80:0:0:0:0:0:0:0/10")))
        ), Tuple.of(Forward.class));

        public Network withByDefault(Decision byDefault)    { return new Network(byDefault, logAllowed, consoleDenied, rules, forwards); }
        public Network withLogAllowed(boolean logAllowed)   { return new Network(byDefault, logAllowed, consoleDenied, rules, forwards); }
        public Network withConsoleDenied(boolean consoleDenied) { return new Network(byDefault, logAllowed, consoleDenied, rules, forwards); }
        public Network withRules(Tuple<Rule> rules)         { return new Network(byDefault, logAllowed, consoleDenied, rules, forwards); }
        public Network withForwards(Tuple<Forward> forwards) { return new Network(byDefault, logAllowed, consoleDenied, rules, forwards); }

        /// With `rule` in place of the one at `index`, counted from 0 at the top.
        public Network withRule(int index, Rule rule) { return withRules(rules.setAt(index, rule)); }

        /// With `rule` added at the bottom, where it is checked last.
        public Network withRuleAdded(Rule rule) { return withRules(rules.add(rule)); }

        /// Without the rule at `index`.
        public Network withoutRule(int index) { return withRules(rules.removeAt(index)); }

        /// With the rule at `index` moved to `to`, the others keeping their order around it, so
        /// that it is checked earlier or later. An index outside the list changes nothing.
        public Network withRuleMoved(int index, int to) {
            if (index < 0 || index >= rules.size() || to < 0 || to >= rules.size()) return this;
            Rule moved = rules.get(index);
            return withRules(rules.removeAt(index).addAt(to, moved));
        }

        /// With `forward` after the others.
        public Network with(Forward forward) { return withForwards(forwards.add(forward)); }

        /// Without `forward`.
        public Network without(Forward forward) { return withForwards(forwards.remove(forward)); }

        /// What keeps this table from being saved: the first rule, from the top, without a name,
        /// or with a host, a port or a network that oillamp would refuse.
        public Optional<Mistake> mistake() {
            for (int i = 0; i < rules.size(); i++) {
                Rule rule = rules.get(i);
                if (rule.label().isBlank()) return Optional.of(new Mistake.NoRuleLabel(i + 1));
                for (String host : rule.hostList())
                    if (!host.matches(Rule.HOST)) return Optional.of(new Mistake.NotAHost(host));
                for (String port : rule.portList())
                    if (!Rule.isPortOrRange(port)) return Optional.of(new Mistake.NotAPortOrRange(port));
                for (String cidr : rule.cidrList())
                    if (!cidr.matches(Rule.NETWORK)) return Optional.of(new Mistake.NotANetwork(cidr));
            }
            return Optional.empty();
        }
    }

    /// One rule of the network policy, as the page edits it: its lists are text, one item per
    /// line. Every list it has must match a connection for the rule to match; an empty list is
    /// no criterion, and a rule with none matches every connection.
    ///
    /// @param label  what the network log and a refused program's `403` quote
    /// @param action what happens to a connection the rule matches
    /// @param hosts  the host names it matches, one per line, such as `pypi.org` or
    ///               `*.pythonhosted.org`
    /// @param ports  the ports it matches, one per line, such as `443` or `8000-8100`
    /// @param cidrs  the networks it matches, one per line, such as `10.0.0.0/8`
    public record Rule(String label, Decision action, String hosts, String ports, String cidrs) {

        /// A host as oillamp takes it: a name, `*.` and a name, or `*`.
        static final String HOST = "\\*|(\\*\\.)?[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*";
        /// An address with a prefix length, IPv4 or IPv6.
        static final String NETWORK = "[0-9A-Fa-f:.]+/[0-9]{1,3}";

        /// A new rule, at the bottom of the list, which the user names and fills in.
        public static final Rule NEW = new Rule("", Decision.ALLOW, "", "", "");

        public Rule withLabel(String label)        { return new Rule(label, action, hosts, ports, cidrs); }
        public Rule withAction(Decision action)    { return new Rule(label, action, hosts, ports, cidrs); }
        public Rule withHosts(String hosts)        { return new Rule(label, action, hosts, ports, cidrs); }
        public Rule withPorts(String ports)        { return new Rule(label, action, hosts, ports, cidrs); }
        public Rule withCidrs(String cidrs)        { return new Rule(label, action, hosts, ports, cidrs); }

        public Tuple<String> hostList() { return lines(hosts); }
        public Tuple<String> portList() { return lines(ports); }
        public Tuple<String> cidrList() { return lines(cidrs); }

        static boolean isPortOrRange(String text) {
            if (!text.matches("[0-9]{1,5}(-[0-9]{1,5})?")) return false;
            int dash = text.indexOf('-');
            int first = Integer.parseInt(dash < 0 ? text : text.substring(0, dash));
            int last = dash < 0 ? first : Integer.parseInt(text.substring(dash + 1));
            return first >= 1 && first <= last && last <= 65535;
        }
    }

    /// A fixed way from a port inside the sandbox to one address this computer can reach, such
    /// as a company's model server: one of `[[network.forwards]]`. The rules do not apply to it.
    ///
    /// @param name   what it is for, such as `llm`
    /// @param port   its port inside the sandbox
    /// @param target where it leads, as `host:port`, such as `llm.corp.example.com:8000`
    public record Forward(String name, int port, String target) {

        /// The forward the user typed: `name` and `target` without the spaces around them, and
        /// `port` a whole number. Empty while one is missing, the port is not a number, or the
        /// target is not `host:port`. Whether oillamp accepts it, it says as the page is saved.
        public static Optional<Forward> typed(String name, String port, String target) {
            String number = port.strip();
            String to = target.strip();
            String label = name.strip();
            if (!label.matches("[a-z0-9-]+") || !number.matches("[0-9]{1,5}")
                    || !to.matches("(?:[^\\s:]+|\\[[0-9a-fA-F:.]+\\]):[0-9]{1,5}")) return Optional.empty();
            int local = Integer.parseInt(number);
            int remote = Integer.parseInt(to.substring(to.lastIndexOf(':') + 1));
            if (local < 1024 || local > 65535 || local == 3128 || local == 3129 || local == 3130
                    || remote < 1 || remote > 65535) return Optional.empty();
            return Optional.of(new Forward(label, local, to));
        }
    }

    // ─── MCP servers ───────────────────────────────────────────────────────────────────────

    /// An MCP server, as the page edits it: one `[[network.mcp]]` entry, and the token the user
    /// pasted for it in Genies, if any.
    ///
    /// oillamp, on this computer, sends the agent's requests on to [#url()], and adds the token
    /// there: the pasted [#token()] if there is one, otherwise the one in the variable
    /// [#tokenEnv()] names in oillamp's environment as the genie wakes. The pasted token is never
    /// written into the lamp's file; Genies keeps it in a file only this user can read.
    ///
    /// @param name        what the agent's harnesses call it, such as `wiki`
    /// @param url         where oillamp sends the requests, as the user typed it
    /// @param description what it offers, in a sentence, for the agent; may be empty
    /// @param tokenEnv    `bearer_token_env`: the variable that holds its token; may be empty
    /// @param token       the token the user pasted; empty when there is none
    public record McpServer(String name, String url, String description, String tokenEnv, String token) {

        /// A name oillamp takes: up to 32 lowercase letters, digits and dashes.
        public static final String NAME = "[a-z0-9][a-z0-9-]{0,31}";
        static final String VARIABLE = "[A-Za-z_][A-Za-z0-9_]*";
        static final int LONGEST_DESCRIPTION = 300;

        /// A new server, at the bottom of the list, which the user fills in.
        public static final McpServer NEW = new McpServer("", "", "", "", "");

        public McpServer withName(String name)               { return new McpServer(name, url, description, tokenEnv, token); }
        public McpServer withUrl(String url) {
            McpServer changed = new McpServer(name, url, description, tokenEnv, "");
            return address().equals(changed.address()) ? changed.withToken(token) : changed;
        }
        public McpServer withDescription(String description) { return new McpServer(name, url, description, tokenEnv, token); }
        public McpServer withTokenEnv(String tokenEnv)       { return new McpServer(name, url, description, tokenEnv, token); }
        public McpServer withToken(String token)             { return new McpServer(name, url, description, tokenEnv, token); }

        /// Its address, if what the user typed is one oillamp takes: `http://` or `https://`
        /// with a host.
        public Optional<URI> address() {
            try {
                URI uri = new URI(url.strip());
                String scheme = uri.getScheme();
                if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")) || uri.getHost() == null
                        || uri.getUserInfo() != null || uri.getFragment() != null) return Optional.empty();
                return Optional.of(uri);
            } catch (java.net.URISyntaxException notOne) {
                return Optional.empty();
            }
        }

        /// Whether oillamp has a token to send it: a pasted one, or a variable to read one from.
        public boolean hasToken() { return !token.isBlank() || !tokenEnv.isBlank(); }

        @Override public String toString() { return "McpServer[name=" + name + "]"; }
    }

    // ─── AG-UI ─────────────────────────────────────────────────────────────────────────────

    /// Whether a lamp's session serves its agent over AG-UI, to chat apps other than Genies,
    /// and to whom: `serve` in `[agui]`.
    public enum Serving {
        /// No server: no other chat app can reach the genie.
        OFF,
        /// A server for this computer alone, on `localhost`.
        LOCAL,
        /// A server on this computer, which the user's own devices reach from anywhere through
        /// a meeting point, under the lamp's address: [HostAccess#aguiIdentity()].
        ANYWHERE,
        /// A server other machines can reach too. It speaks plain HTTP, so HTTPS belongs in
        /// front of it, from a reverse proxy or a tunnel.
        OPEN
    }

    /// Whether other chat apps may talk to the genie while it is awake: the `[agui]` table of
    /// the lamp's file. Whoever holds one of its tokens can do whatever the genie can, host
    /// access included.
    ///
    /// The file never holds a token, only its SHA-256, so neither does the page: a new token is
    /// made with [AguiToken#generate()], shown to the user once, and only its hash added here. A
    /// login is made from a username and a password with [AguiLogin], and only the username and
    /// the SHA-256 of its token are added here, never the password.
    ///
    /// @param serve   `serve`
    /// @param port    `port`, as the user typed it: the port on this computer it listens on
    /// @param hashes  `tokens_as_sha256`: the SHA-256 of each random token a chat app may sign in
    ///                with, as 64 lowercase hexadecimal digits
    /// @param logins  `logins_as_sha256`: the logins a chat app may sign in with, each a username
    ///                and the SHA-256 of the token made from it and a password
    /// @param origins `allowed_web_origins`, one per line: the web pages that may use it
    /// @param hosts   `hosts`, one per line: with [Serving#OPEN], the names it answers to
    ///                besides `localhost`; with [Serving#LOCAL] and [Serving#ANYWHERE] not
    ///                written, as oillamp refuses them there
    public record Agui(Serving serve, String port, Tuple<String> hashes, Tuple<LampAguiToken.Login> logins,
                       String origins, String hosts) {

        /// What a lamp's file says when nobody changed it: no server, on port 7700 should it be
        /// turned on, with no tokens and no logins.
        public static final Agui DEFAULTS = new Agui(Serving.OFF, "7700", Tuple.of(String.class),
                Tuple.of(LampAguiToken.Login.class), "", "");

        public Agui withServe(Serving serve)        { return new Agui(serve, port, hashes, logins, origins, hosts); }
        public Agui withPort(String port)           { return new Agui(serve, port, hashes, logins, origins, hosts); }
        public Agui withHashes(Tuple<String> hashes) { return new Agui(serve, port, hashes, logins, origins, hosts); }
        public Agui withLogins(Tuple<LampAguiToken.Login> logins) { return new Agui(serve, port, hashes, logins, origins, hosts); }
        public Agui withOrigins(String origins)     { return new Agui(serve, port, hashes, logins, origins, hosts); }
        public Agui withHosts(String hosts)         { return new Agui(serve, port, hashes, logins, origins, hosts); }

        /// With `login` after the other logins.
        public Agui withLogin(LampAguiToken.Login login) { return withLogins(logins.add(login)); }

        /// Without the login of `username`: a chat app that signs in with it no longer can.
        public Agui withoutLogin(String username) { return withLogins(logins.removeIf(it -> it.username().equals(username))); }

        /// Whether a login of `username`, as a login makes it from what a person typed, is here.
        public boolean hasLogin(String username) {
            String made = LampAguiToken.username(username);
            return logins.stream().anyMatch(it -> it.username().equals(made));
        }

        /// With the SHA-256 `hash` of a new token after the others.
        public Agui withToken(String hash) { return withHashes(hashes.add(hash)); }

        /// Without the token whose SHA-256 is `hash`: a chat app that signs in with it no longer can.
        public Agui withoutToken(String hash) { return withHashes(hashes.remove(hash)); }

        /// The port, if what the user typed is one oillamp takes: a number from 1024 to 65535.
        public Optional<Integer> portNumber() {
            String number = port.strip();
            if (!number.matches("[0-9]{4,5}")) return Optional.empty();
            int value = Integer.parseInt(number);
            return value >= 1024 && value <= 65535 ? Optional.of(value) : Optional.empty();
        }

        /// The address at which a chat app probably reaches the server: this computer for
        /// [Serving#LOCAL], and the first of [#hosts()] for [Serving#OPEN]. A name with a dot is
        /// taken for a domain with HTTPS in front, and an IP address, or a name of the local
        /// network, for this computer itself. Empty when nothing tells, and for
        /// [Serving#ANYWHERE], whose address is the lamp's own: [HostAccess#likelyAguiAddress()].
        /// Only a guess, for the user to correct: the lamp's file does not say how a reverse
        /// proxy passes it on.
        public String likelyAddress() {
            return switch (serve) {
                case OFF, ANYWHERE -> "";
                case LOCAL -> "http://127.0.0.1:" + port.strip();
                case OPEN -> lines(hosts).stream().findFirst().map(host -> {
                    boolean direct = !host.contains(".") || host.matches("[0-9.]+") || host.endsWith(".local") || host.endsWith(".lan");
                    return direct ? "http://" + host + ":" + port.strip() : "https://" + host;
                }).orElse("");
            };
        }

        /// What keeps this table from being saved, as oillamp would refuse it: nothing while
        /// there is no server, whose values oillamp keeps unchecked; otherwise the port, no
        /// token, an origin, then a host the server answers to with [Serving#OPEN].
        public Optional<Mistake> mistake() {
            if (portNumber().isEmpty()) return Optional.of(new Mistake.NotAPortNumber(port.strip()));
            if (serve == Serving.OFF) return Optional.empty();
            if (hashes.isEmpty() && logins.isEmpty()) return Optional.of(new Mistake.NoTokenYet());
            for (String origin : lines(origins))
                if (!origin.matches("https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?")) return Optional.of(new Mistake.NotAnOrigin(origin));
            if (serve == Serving.OPEN)
                for (String host : lines(hosts))
                    if (!host.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*")) return Optional.of(new Mistake.NotAHostName(host));
            return Optional.empty();
        }
    }

    /// How the AG-UI part adds a way in for a chat app.
    public enum AguiWay {
        /// A random token Genies makes, which the user copies, or scans, into the chat app.
        TOKEN,
        /// A token the chat app makes from a username and a password, which the user can type
        /// into a chat app on a phone: a login.
        LOGIN
    }

    /// The AG-UI part's form for a new login, as the user fills it in. The password is written
    /// nowhere: while the login is made from it, which takes a moment, the form holds the
    /// username alone, and once the login is in the draft, the form is empty. Only the username
    /// and the SHA-256 of the login's token go into the lamp's file.
    ///
    /// @param username the username, as typed
    /// @param password the password, as typed; empty while [#making()]
    /// @param repeat   the password typed again; empty while [#making()]
    /// @param making   whether the login is being made from them
    public record AguiLogin(String username, String password, String repeat, boolean making) {

        /// Nothing typed.
        public static final AguiLogin EMPTY = new AguiLogin("", "", "", false);

        /// The fewest characters a password Genies writes a login for has, counted as Unicode
        /// code points.
        public static final int PASSWORD_LEAST = 12;

        public AguiLogin withUsername(String username) { return new AguiLogin(username, password, repeat, making); }
        public AguiLogin withPassword(String password) { return new AguiLogin(username, password, repeat, making); }
        public AguiLogin withRepeat(String repeat)     { return new AguiLogin(username, password, repeat, making); }

        /// The form while its login is made: the username alone, the passwords forgotten.
        public AguiLogin makingIt() { return new AguiLogin(username, "", "", true); }

        /// What keeps the login from being added to `agui`, in the order the form shows its
        /// fields: the username, which a chat app must be able to make and `agui` must not have
        /// yet; then the password, at least [#PASSWORD_LEAST] characters; then its repetition,
        /// which must be the same. A field the user has not typed into yet says nothing, so an
        /// empty form has no mistake, and nor has one whose login is being made.
        public Optional<LoginMistake> mistake(Agui agui) {
            if (making) return Optional.empty();
            if (!username.isEmpty() && !LampAguiToken.usernameFits(username)) return Optional.of(new LoginMistake.UsernameDoesNotFit());
            if (!username.isEmpty() && agui.hasLogin(username)) return Optional.of(new LoginMistake.UsernameTaken());
            if (!password.isEmpty() && password.codePointCount(0, password.length()) < PASSWORD_LEAST)
                return Optional.of(new LoginMistake.PasswordTooShort());
            if (!repeat.isEmpty() && !repeat.equals(password)) return Optional.of(new LoginMistake.PasswordsDiffer());
            return Optional.empty();
        }

        /// Whether Add may make the login: every field typed into, no [#mistake], and no login
        /// being made from the form already.
        public boolean ready(Agui agui) {
            return !making && !username.isEmpty() && !password.isEmpty() && !repeat.isEmpty() && mistake(agui).isEmpty();
        }

        /// The username and whether the login is being made; never the passwords.
        @Override public String toString() {
            return "AguiLogin[username=" + username + ", password=" + (password.isEmpty() ? "" : "•••")
                 + ", repeat=" + (repeat.isEmpty() ? "" : "•••") + ", making=" + making + "]";
        }
    }

    /// What the AG-UI part's login form says is wrong with what the user typed.
    public sealed interface LoginMistake {
        /// The username has no character, more than 64, a `|` or a control character, once the
        /// spaces around it are left out.
        record UsernameDoesNotFit() implements LoginMistake {}
        /// The lamp's file, or the page, has a login of that username already.
        record UsernameTaken() implements LoginMistake {}
        /// The password has fewer than [AguiLogin#PASSWORD_LEAST] characters.
        record PasswordTooShort() implements LoginMistake {}
        /// The password typed again is another.
        record PasswordsDiffer() implements LoginMistake {}

        /// The mistake in the user's language.
        default String words(Lang lang) {
            Lang.HostAccessPage words = lang.HOST_ACCESS_PAGE();
            return switch (this) {
                case UsernameDoesNotFit _ -> words.A_USERNAME_HAS_1_TO_64_CHARACTERS_WITHOUT_A_BAR();
                case UsernameTaken _ -> words.THIS_USERNAME_IS_TAKEN();
                case PasswordTooShort _ -> words.A_PASSWORD_HAS_AT_LEAST_12_CHARACTERS();
                case PasswordsDiffer _ -> words.TYPE_THE_PASSWORD_TWICE_THE_SAME();
            };
        }
    }

    /// A new AG-UI token, and its SHA-256, which is all the lamp's file and the page keep of it.
    /// The token itself is shown to the user once, to copy into their chat app, and kept
    /// nowhere.
    ///
    /// @param token  32 random bytes, as 64 lowercase hexadecimal digits
    /// @param sha256 the SHA-256 of the token's text, as 64 lowercase hexadecimal digits
    public record AguiToken(String token, String sha256) {

        private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

        /// A token from 32 bytes of a [java.security.SecureRandom], with its SHA-256.
        public static AguiToken generate() {
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            String token = java.util.HexFormat.of().formatHex(bytes);
            return new AguiToken(token, sha256(token));
        }

        /// All a chat app needs, in one text to scan or paste: `address`, and the token after
        /// `#token=`. No browser sends what is after the `#` to a server. Without an address, it is
        /// the token alone.
        public String withAddress(String address) {
            return address.isBlank() ? token : address.strip().replaceFirst("#.*$", "") + "#token=" + token;
        }

        /// The SHA-256 of `text`, in UTF-8, as 64 lowercase hexadecimal digits, as oillamp
        /// checks a token a chat app sends.
        public static String sha256(String text) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException never) {
                throw new IllegalStateException("every Java has SHA-256", never);
            }
        }

        @Override public String toString() { return "AguiToken[sha256=" + sha256 + "]"; }
    }

    // ─── ACP ───────────────────────────────────────────────────────────────────────────────

    /// Which of the genie's conversations an editor may see, open, rename and delete:
    /// `client_may_see_conversations` in `[acp]`.
    public enum AcpConversations {
        /// Those begun over ACP, by whichever editor.
        BEGUN_OVER_ACP,
        /// Also those begun in Genies, at a terminal or in a chat app.
        ALL
    }

    /// What an editor, or another program on this computer that works with the genie over the
    /// Agent Client Protocol with `oillamp acp`, may do: the `[acp]` table of the lamp's file.
    /// oillamp takes every value of these, so nothing here keeps the table from being saved.
    ///
    /// @param connect           `client_may_connect`: whether one may work with the genie at all.
    ///                          Without it, the others are kept and not used
    /// @param conversations     `client_may_see_conversations`
    /// @param pictures          `client_may_send_pictures`: whether a prompt may have pictures
    /// @param fileContents      `client_may_send_file_contents`: whether a prompt may have the
    ///                          contents of files, and not only links to them
    /// @param approveHostAccess `client_may_approve_host_access`: whether the editor asks the user
    ///                          about the genie's requests to this computer too
    /// @param mcpServers        `client_may_provide_mcp_servers`, one per line: the names of the
    ///                          editor's MCP servers the genie may use. They run on this computer,
    ///                          outside the sandbox and the guards of its host access
    public record Acp(boolean connect, AcpConversations conversations, boolean pictures, boolean fileContents,
                      boolean approveHostAccess, String mcpServers) {

        /// What a lamp's file says when nobody changed it.
        public static final Acp DEFAULTS = new Acp(true, AcpConversations.BEGUN_OVER_ACP, true, true, true, "");

        public Acp withConnect(boolean connect)                      { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }
        public Acp withConversations(AcpConversations conversations) { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }
        public Acp withPictures(boolean pictures)                    { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }
        public Acp withFileContents(boolean fileContents)            { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }
        public Acp withApproveHostAccess(boolean approveHostAccess)  { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }
        public Acp withMcpServers(String mcpServers)                 { return new Acp(connect, conversations, pictures, fileContents, approveHostAccess, mcpServers); }

        /// Whether an editor that connects may give the genie MCP servers of its own, which lead
        /// out of the sandbox: the page warns about it.
        public boolean leadsOutOfTheSandbox() { return connect && !lines(mcpServers).isEmpty(); }
    }

    // ─── the AG-UI server that runs ────────────────────────────────────────────────────────

    /// The AG-UI server a lamp's session runs, as it said last.
    ///
    /// @param address  where a chat app on this computer reaches it, such as
    ///                 `http://127.0.0.1:7700/`; always plain `http`
    /// @param settings the `[agui]` table the session started it with, as the page shows such a
    ///                 table; the lamp's file may have changed since
    /// @param clients  what chat apps did with it lately, the latest first
    public record AguiServer(String address, Agui settings, Tuple<AguiClient> clients) {

        /// The address without the `/` at its end, as a chat app's address field takes it, such
        /// as `http://127.0.0.1:7700`.
        public String shortAddress() { return address.endsWith("/") ? address.substring(0, address.length() - 1) : address; }
    }

    /// The requests of one chat app, or other program, to the AG-UI server that ended the same
    /// way, as the lamp's session said.
    ///
    /// @param program  what the program calls itself in its requests, such as
    ///                 `ChatApp/1.2 (Linux)`, as it sent it; empty when it said nothing
    /// @param answer   what the server did with them
    /// @param requests how many there were
    /// @param last     when the last of them came
    public record AguiClient(String program, AguiAnswer answer, int requests, Instant last) {}

    /// What the AG-UI server did with a chat app's requests.
    public sealed interface AguiAnswer {
        /// It took them, with the token whose SHA-256 begins with `token`, 8 hexadecimal digits:
        /// that of the login of `username`, or a random token's when `username` is empty.
        record Served(String token, String username) implements AguiAnswer {}
        /// It refused them: they carried no token.
        record NoToken() implements AguiAnswer {}
        /// It refused them: their token is none of the lamp's.
        record UnknownToken() implements AguiAnswer {}
        /// It refused them without looking at their tokens: their address had sent too many
        /// tokens it did not know within a minute, so it takes none from there until the minute
        /// has passed.
        record TooManyUnknownTokens() implements AguiAnswer {}
        /// It refused them: they came from a web page whose `origin` is not among those that may use it.
        record OriginNotAllowed(String origin) implements AguiAnswer {}
        /// It refused them: they were addressed to `host`, a name it does not answer to.
        record HostNotServed(String host) implements AguiAnswer {}
    }
}
