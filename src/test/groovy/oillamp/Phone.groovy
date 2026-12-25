package oillamp

import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobSettings
import dev.hobnob.core.HobnobCore

import java.time.Duration

/**
 * The person's phone, somewhere else than the lamp: it knows the lamp's address and nothing of the
 * computer the lamp runs on. It connects as the chat app Natter does, with the library Hobnob.
 */
class Phone implements Closeable {

    private final HobnobPeerId lamp
    private final Hobnob hobnob

    /**
     * @param lamp    the lamp's address, its 52 characters of base32
     * @param network where the phone looks for the lamp, and what blocks its way there
     */
    Phone(String lamp, HobnobNetwork network) {
        this.lamp = new HobnobPeerId(lamp)
        // Waiting for a way that is known to be blocked would only take time.
        var fastWay = HobnobNetwork.Obstacle.FAST_WAY_BLOCKED in network.obstacles() ? Duration.ofMillis(400) : Duration.ofSeconds(20)
        hobnob = HobnobCore.open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.http('lamp-agui/1'))
                .withNetwork(network).withPatience(new HobnobPatience(fastWay, Duration.ofSeconds(20))))
    }

    /** Connects to the lamp, and waits for how that ends. */
    HobnobConnection connect() {
        hobnob.tell(new HobnobCommand.Connect(lamp))
        connectionAfter { it instanceof HobnobConnection.Connecting }
    }

    /** The connection once `before` no longer holds for it, waiting up to a minute for that. */
    HobnobConnection connectionAfter(Closure<Boolean> before) {
        var deadline = System.currentTimeMillis() + 60_000
        while (before(connection())) {
            assert System.currentTimeMillis() < deadline : "the phone's connection is still ${connection()}"
            Thread.sleep(20)
        }
        connection()
    }

    HobnobConnection connection() { hobnob.state().connectionTo(lamp).get() }

    /** The chat app on the connected phone, which sends `token` with each request. */
    AgUiClient chatApp(String token) {
        new AgUiClient(((connection() as HobnobConnection.Connected).door() as HobnobDoor.Http).base(), token)
    }

    @Override void close() { hobnob.close() }
}
