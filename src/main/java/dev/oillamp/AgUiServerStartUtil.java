package dev.oillamp;

import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import dev.cli.LampAguiClient;
import dev.cli.LampAguiServer;
import dev.cli.LampAguiToken;
import dev.cli.LampProblem;

import sprouts.Tuple;

import dev.lamp.LampClient;

/// Starts the AG-UI server (`docs/AGUI.md`) for a session whose `[agui]` turns it on.
///
/// The server lives in a source set of its own, `src/agui`, and uses nothing of the engine but
/// the public `dev.lamp` API. The engine does not compile against it either: it loads its one
/// public class by name, [#SERVER], and calls `start` with JDK and public Lamp API types only. The
/// server reaches the session as any program does, through a [LampClient]; its engine
/// commands run on threads of this process ([InProcessLauncher]), against this session's
/// [Machine], rather than in Java processes of their own.
final class AgUiServerStartUtil {

    private AgUiServerStartUtil() {}

    /// The server's class, named and never imported.
    static final String SERVER = "dev.agui.AgUiServer";

    /// A started server, and the lamp's address with `serve = "anywhere"`.
    ///
    /// @param server   what stops it
    /// @param identity [dev.cli.LampConfig.Agui#identity()]
    record Started(AutoCloseable server, Optional<String> identity) {}

    /// Starts the server, and returns once it listens.
    ///
    /// @return what stops it, the problem `OIL-AGUI-001` when it cannot start, such as on a
    ///         port that is taken, or `OIL-AGUI-002` when `anywhere` finds its key unusable
    ///
    /// @param clients hears what programs did with the server lately: [LampAguiServer#clients()]
    static Result<Started> start(Machine machine, LampLayout layout, LampTomlConfig.AgUi.Serving serving,
                                 Consumer<List<LampAguiClient>> clients) {
        Path lamp = layout.root();
        Optional<KeyPair> key = Optional.empty();
        if (serving.reach() instanceof LampTomlConfig.AgUi.Reach.Anywhere) {
            Result<KeyPair> loaded = AgUiIdentityUtil.loadOrMake(layout);
            if (loaded instanceof Result.Err<KeyPair>(Tuple<LampProblem> problems)) return Result.err(problems);
            key = Optional.of(((Result.Ok<KeyPair>) loaded).value());
        }
        InetSocketAddress address = switch (serving.reach()) {
            case LampTomlConfig.AgUi.Reach.Local _ -> new InetSocketAddress(InetAddress.getLoopbackAddress(), serving.port());
            // Not Java's loopback address, which is `::1` when Java is set to prefer IPv6: the person's
            // devices come from addresses such as `127.1.0.1`, which cannot connect to that.
            case LampTomlConfig.AgUi.Reach.Anywhere _ -> new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), serving.port());
            case LampTomlConfig.AgUi.Reach.Open _ -> new InetSocketAddress(serving.port());
        };
        List<String> hosts = switch (serving.reach()) {
            case LampTomlConfig.AgUi.Reach.Local _, LampTomlConfig.AgUi.Reach.Anywhere _ -> List.of();
            case LampTomlConfig.AgUi.Reach.Open open -> open.hosts().stream().toList();
        };
        LampClient client = LampClient.launchedBy(new InProcessLauncher(machine));
        try {
            Object server = Class.forName(SERVER)
                    .getMethod("start", LampClient.class, Path.class, InetSocketAddress.class, List.class, Map.class,
                               List.class, List.class, Clock.class, Consumer.class, Optional.class)
                    .invoke(null, client, lamp, address,
                            serving.tokens().stream().map(LampTomlConfig.AgUi.TokenSha256::hex).toList(),
                            logins(serving),
                            serving.webOrigins().stream().map(LampTomlConfig.AgUi.WebOrigin::value).toList(),
                            hosts, machine.clock(), clients, key);
            return Result.ok(new Started((AutoCloseable) server, key.map(AgUiIdentityUtil::identityOf)));
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause() == null ? failed : failed.getCause();
            return Result.err(ProblemCatalogUtil.aguiNotStarted(serving.port(), ProblemCatalogUtil.reason(cause)));
        } catch (ReflectiveOperationException | ClassCastException missing) {
            return Result.err(ProblemCatalogUtil.aguiNotStarted(serving.port(),
                    "this oillamp was built without its AG-UI server (" + SERVER + " is missing: " + missing + ")"));
        }
    }

    /// The logins of `serving`, each username with the SHA-256 of its token, in the file's order.
    private static Map<String, String> logins(LampTomlConfig.AgUi.Serving serving) {
        Map<String, String> logins = new LinkedHashMap<>();
        for (LampAguiToken.Login login : serving.logins()) logins.put(login.username(), login.sha256());
        return logins;
    }
}
