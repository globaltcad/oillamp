package dev.agui;

import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.KeyPair;
import java.util.Optional;
import java.util.stream.Stream;

import dev.hobnob.api.Hobnob;
import dev.hobnob.api.HobnobCommand;
import dev.hobnob.api.HobnobHosting;
import dev.hobnob.api.HobnobListeners;
import dev.hobnob.api.HobnobNetwork;
import dev.hobnob.api.HobnobPeerSecret;
import dev.hobnob.api.HobnobProtocol;
import dev.hobnob.api.HobnobReadiness;
import dev.hobnob.api.HobnobSettings;
import dev.hobnob.core.HobnobCore;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// How a lamp with `serve = "anywhere"` is found by the person's other devices (`docs/AGUI.md`,
/// "Reaching a lamp from anywhere"): the way in from outside to a server that listens on this
/// machine alone.
///
/// [Hobnob] does the work. It lets devices in under the lamp's identity, on a fast way (Iroh) and on
/// a slow one (Tor) for networks that block the fast one, and brings each of their connections to a
/// server on this machine. It encrypts to the identity's key, so the plain HTTP the server speaks
/// stays inside it. When a way does not work, such as while the machine is offline, it tries again by
/// itself, and this class writes that to the log.
final class MeetingPoint implements AutoCloseable {

    /// What a device has to speak to get in. Natter speaks it too, also in versions without Hobnob.
    private static final HobnobProtocol PROTOCOL = HobnobProtocol.http("lamp-agui/1");
    /// The system property that, for trials, names a directory in which the lamp and its devices find
    /// each other, all on this machine. Nothing then uses the internet.
    private static final String TRIAL_NETWORK = "oillamp.anywhere.trial_network";
    private static final Logger LOG = LoggerFactory.getLogger(MeetingPoint.class);

    private final Hobnob hobnob;
    private HobnobReadiness loggedOfFastWay = new HobnobReadiness.Preparing();
    private HobnobReadiness loggedOfSlowWay = new HobnobReadiness.Preparing();

    private MeetingPoint(Hobnob hobnob) {
        this.hobnob = hobnob;
    }

    /// Lets the person's devices in, and returns without waiting for the network.
    ///
    /// @param identity the lamp's Ed25519 key pair
    /// @param fastWay  the server for devices that come on the fast way. Each has an address of its own
    ///                 there, such as `127.1.0.1`
    /// @param slowWay  the server for devices that come on the slow way. They all have the same address
    /// @throws IllegalArgumentException when a server does not listen on an IPv4 loopback address, or
    ///                                  `identity` is another kind of key
    static MeetingPoint open(KeyPair identity, InetSocketAddress fastWay, InetSocketAddress slowWay) {
        HobnobListeners servers = new HobnobListeners(fastWay, slowWay);
        HobnobSettings settings = HobnobSettings.of(HobnobPeerSecret.of(identity), PROTOCOL).withNetwork(network());
        MeetingPoint opened = new MeetingPoint(HobnobCore.open(torProgram().map(settings::withSlowWayProgram).orElse(settings)));
        opened.hobnob.watch(opened::logWhatChanged);
        opened.hobnob.tell(new HobnobCommand.StartHosting(servers));
        return opened;
    }

    private static HobnobNetwork network() {
        String directory = System.getProperty(TRIAL_NETWORK);
        return directory == null ? HobnobNetwork.internet() : HobnobNetwork.onThisDevice(Path.of(directory));
    }

    /// The program that Hobnob starts for the slow way: the one the person names in
    /// `OILLAMP_ANYWHERE_TOR` or in the system property `oillamp.anywhere.tor`, the one shipped with
    /// oillamp, or the one installed on this machine. Without any, there is only the fast way.
    private static Optional<Path> torProgram() {
        return named(System.getenv("OILLAMP_ANYWHERE_TOR"))
                .or(() -> named(System.getProperty("oillamp.anywhere.tor")))
                .or(() -> Stream.concat(shippedTorPrograms(), Stream.of(Path.of("/usr/bin/tor")))
                        .filter(program -> Files.isRegularFile(program) && Files.isExecutable(program)).findFirst());
    }

    private static Optional<Path> named(@Nullable String path) {
        return Optional.ofNullable(path).filter(text -> !text.isBlank()).map(Path::of);
    }

    /// Where the Tor program may be in a package of oillamp's or of Genies', next to the jar with this class.
    private static Stream<Path> shippedTorPrograms() {
        CodeSource source = MeetingPoint.class.getProtectionDomain().getCodeSource();
        if (source == null) return Stream.empty();
        try {
            Path jar = Path.of(source.getLocation().toURI());
            return Stream.of("tor/tor", "../libexec/tor/tor", "../../libexec/tor/tor").map(jar::resolveSibling).map(Path::normalize);
        } catch (URISyntaxException | RuntimeException notAFile) {
            return Stream.empty();
        }
    }

    /// Hobnob calls this on a thread of its own whenever its state changed.
    private synchronized void logWhatChanged() {
        if (!(hobnob.state().hosting() instanceof HobnobHosting.On(_, HobnobReadiness fastWay, HobnobReadiness slowWay))) return;
        if (!fastWay.equals(loggedOfFastWay)) log("fast way (Iroh)", fastWay);
        if (!slowWay.equals(loggedOfSlowWay)) log("slow way (Tor)", slowWay);
        loggedOfFastWay = fastWay;
        loggedOfSlowWay = slowWay;
    }

    private static void log(String way, HobnobReadiness readiness) {
        switch (readiness) {
            case HobnobReadiness.Preparing _ -> {}
            case HobnobReadiness.Ready _ ->
                    LOG.info("Anywhere: devices can find the lamp on the {}; whether a network blocks it shows when one connects", way);
            case HobnobReadiness.TryingAgain(var why) ->
                    LOG.warn("Anywhere: the {} does not work now; retrying while local AG-UI keeps running: {}", way, why.details());
            case HobnobReadiness.Unavailable(var why) ->
                    LOG.warn("Anywhere: the {} cannot be used on this machine; local AG-UI keeps running: {}", way, why.details());
        }
    }

    /// Lets nobody in any more. When this returns, no device reaches the servers, and the Tor program has ended.
    @Override public void close() { hobnob.close(); }
}
