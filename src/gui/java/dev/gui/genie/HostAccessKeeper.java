package dev.gui.genie;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import dev.gui.model.Genie;
import dev.gui.model.HostAccess;
import dev.gui.model.Notifications;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.lamp.LampClient;
import dev.cli.CliCommand;
import dev.cli.LampConfig;
import dev.lamp.LampFailedException;
import dev.cli.LampHostVerdict;

import sprouts.Tuple;

/// Reads a genie's host access from its lamp, and writes the rules its page shows into it, with
/// [LampSettingsPage]. Each tab saves only its own changes.
/// Writing needs the genie asleep; the page only offers it then. Also hears the requests the
/// genie's lamp asks the user while it is awake, the web servers it published, and its AG-UI
/// server. The lamp's address for the user's own devices comes with its configuration, as it is
/// read or saved, and with its session's AG-UI server.
///
/// Each call starts an engine process that ends by itself, which takes a moment, so the work is
/// done one piece after the other on a thread of its own, and the calls return at once.
public final class HostAccessKeeper {

    private final Path directory;
    private final LampSettingsPage settings;
    private final McpTokens tokens;
    private final Consumer<UnaryOperator<Genie>> changes;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("host-access").factory());

    /// @param client sends the commands to the genie's lamp, unlit: [LampLighter#client]
    public HostAccessKeeper(Path directory, LampClient client, McpTokens tokens, Consumer<UnaryOperator<Genie>> changes) {
        this.directory = directory;
        this.settings = new LampSettingsPage(client, directory);
        this.tokens = tokens;
        this.changes = changes;
    }

    /// Reads the rules from the lamp's file: what the genie may do, its guards, its allowlists,
    /// the checker instructions, and which web servers the browser may open. A genie that never
    /// woke has no lamp yet, and so no file: its host access is off, as oillamp's defaults have it.
    public void read() {
        work.execute(() -> {
            if (Lamp.agentHome(directory).isEmpty()) {
                change(it -> it.readAs(false, HostAccess.Rules.DEFAULTS));
                return;
            }
            try {
                LampConfig all = settings.config();
                var pasted = tokens.of(directory);
                change(it -> refreshed(it, all, pasted));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem(new HostAccess.Problem.CouldNotRead(reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Saves the selected tab with one config patch. Pasted tokens go to the private shelf,
    /// not the config. If keeping them fails, reflect the TOML that did save and retain the draft.
    ///
    /// @param done hears, on the thread that saves, whether everything was saved
    public void save(HostAccess.Rules saved, HostAccess.Rules wanted, Consumer<Boolean> done) {
        if (wanted.equals(saved)) return;
        work.execute(() -> {
            try {
                var pasted = tokens.of(directory);
                var patch = LampApiConversionUtil.accessPatch(saved, wanted);
                var written = patch.toToml().isEmpty() ? settings.config() : settings.apply(patch);
                if (!saved.mcpServers().equals(wanted.mcpServers())) {
                    var next = LampApiConversionUtil.tokens(wanted.mcpServers());
                    try {
                        if (!pasted.equals(next)) tokens.keep(directory, next);
                    } catch (IOException failed) {
                        var kept = pasted;
                        change(it -> refreshed(it, written, kept).withDraft(it.draft()).withBusy(false)
                            .withProblem(new HostAccess.Problem.CouldNotSave(reason(failed))));
                        done.accept(false);
                        return;
                    }
                    pasted = next;
                }
                var kept = pasted;
                change(it -> {
                    // Mark only the submitted draft clean, before merging the canonical answer.
                    var clean = it.draft();
                    if (!saved.withHostAccessOf(wanted).equals(saved)) clean = clean.withHostAccessOf(saved);
                    if (!saved.withWebOf(wanted).equals(saved)) clean = clean.withWebOf(saved);
                    if (!saved.mcpServers().equals(wanted.mcpServers())) clean = clean.withMcpServers(saved.mcpServers());
                    if (!saved.agui().equals(wanted.agui())) clean = clean.withAgui(saved.agui());
                    if (!saved.acp().equals(wanted.acp())) clean = clean.withAcp(saved.acp());
                    return refreshed(it.withDraft(clean), written, kept).withBusy(false);
                });
                done.accept(true);
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withBusy(false).withProblem(new HostAccess.Problem.CouldNotSave(reason(failed))));
                done.accept(false);
            } catch (RuntimeException invalid) {
                // Do not display an exception that may quote draft or credential input.
                change(it -> it.withBusy(false).withProblem(new HostAccess.Problem.CouldNotSave("Invalid configuration draft")));
                done.accept(false);
            } catch (InterruptedException interrupted) {
                change(it -> it.withBusy(false));
                Thread.currentThread().interrupt();
            }
        });
    }

    private static HostAccess refreshed(HostAccess access, LampConfig config, Map<String, McpTokens.Credential> pasted) {
        var saved = LampApiConversionUtil.rules(config, pasted);
        var draft = saved;
        if (access.hostAccessChanged()) draft = draft.withHostAccessOf(access.draft());
        if (access.webChanged()) draft = draft.withWebOf(access.draft());
        if (access.mcpChanged()) draft = draft.withMcpServers(access.draft().mcpServers());
        if (access.aguiChanged()) draft = draft.withAgui(access.draft().agui());
        if (access.acpChanged()) draft = draft.withAcp(access.draft().acp());
        return access.readAs(true, saved).withDraft(draft).withBusy(access.busy()).withUserWideMcp(
            LampApiConversionUtil.mcpServers(config.network().userWideMcp(), Map.of()))
            .withAguiIdentity(config.agui().identity());
    }

    /// Lets a save already on its way finish before the application closes.
    public void awaitPending(long seconds) throws InterruptedException {
        var done = new CountDownLatch(1);
        work.execute(done::countDown);
        done.await(seconds, TimeUnit.SECONDS);
    }

    /// What the agent asked of each tool in each run, as [LampEvent.HostAccessRequested] said,
    /// until the checker decided: [LampEvent.HostAccessDecided] does not say it again. A lamp
    /// with no checker among its guards decides nothing, so there each tool's next request in
    /// the run takes the place of the one before; the lamp going out forgets them all.
    private final Map<String, String> requested = new ConcurrentHashMap<>();

    /// While the genie is awake: its lamp asks the user to allow a request, a host tool's or
    /// publishing a web server, or tells them it published one, what the checker model decided
    /// about a request, that one was refused, or that something went wrong. Each is kept in the
    /// genie's [Notifications]. Its session says which web servers are open whenever that
    /// changes; the host access page lists them as it said last.
    void onLampEvent(LampEvent event, Instant now) {
        switch (event) {
            case LampEvent.SessionStateChanged changed -> {
                // Said again whenever anything in the session changes, such as who used its AG-UI
                // server; the page changes only when what it shows did.
                var ports = LampApiConversionUtil.webPorts(changed.status().webPorts());
                var agui = LampApiConversionUtil.aguiServer(changed.status().agui());
                // A session that serves otherwise reports no identity, and leaves the one the
                // lamp's configuration said.
                var identity = changed.status().agui().flatMap(server -> server.settings().identity());
                change(it -> {
                    var known = identity.isPresent() ? identity : it.aguiIdentity();
                    return it.webPorts().equals(ports) && it.aguiServer().equals(agui) && it.aguiIdentity().equals(known) ? it
                         : it.withWebPorts(ports).withAguiServer(agui).withAguiIdentity(known);
                });
            }
            case LampEvent.HostAccessRequested asked -> requested.put(asked.run() + " " + asked.tool(), asked.said());
            case LampEvent.HostAccessDecided decided -> {
                String said = Optional.ofNullable(requested.remove(decided.run() + " " + decided.tool())).orElse("");
                LampHostVerdict verdict = decided.verdict();
                changeNotifications(it -> it.told(new Notifications.Judged(decided.tool(), said, verdict.allowed(), verdict.risk().name(), verdict.reason()), now));
            }
            case LampEvent.HostAccessRefused refused -> changeNotifications(it -> it.told(new Notifications.Refused(refused.tool(), refused.why()), now));
            case LampEvent.Warning warning -> changeNotifications(it -> it.told(new Notifications.Warned(warning.problem().title(), warning.problem().whatHappened()), now));
            case LampEvent.HostAccessAsked asked -> changeNotifications(it -> it.asked(new Notifications.HostTool(asked.question().value(), asked.tool(), asked.what()), now));
            case LampEvent.WebPortAsked asked -> changeNotifications(it -> it.asked(new Notifications.WebPort(asked.question().value(), asked.sandboxPort(), asked.what()), now));
            case LampEvent.WebPublished published -> changeNotifications(it -> it.published(new Notifications.Published(
                    published.port().name(), published.port().sandboxPort(), published.port().link(), published.openedByTheAgent()), now));
            default -> {}
        }
    }

    /// The genie's lamp went out: no question it asked waits any more, and no web server it
    /// published can be opened.
    void wentOut() {
        requested.clear();
        changeNotifications(Notifications::wentOut);
        change(it -> it.withWebPorts(Tuple.of(HostAccess.WebPort.class)).withAguiServer(Optional.empty()));
    }

    private void change(UnaryOperator<HostAccess> change) {
        changes.accept(genie -> genie.withHostAccess(change.apply(genie.hostAccess())));
    }

    private void changeNotifications(UnaryOperator<Notifications> change) {
        changes.accept(genie -> genie.withNotifications(change.apply(genie.notifications())));
    }

    private static String reason(Exception failed) {
        if (failed instanceof LampFailedException refused) return refused.problem().whatHappened();
        return Optional.ofNullable(failed.getMessage()).filter(message -> !message.isBlank()).orElse(failed.toString());
    }
}
