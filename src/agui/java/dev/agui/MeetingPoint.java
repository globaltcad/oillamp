package dev.agui;

import java.net.InetSocketAddress;
import java.security.KeyPair;

/// How a lamp with `serve = "anywhere"` is found by the person's other devices (`docs/AGUI.md`,
/// "Reaching a lamp from anywhere"): the way in from outside to a server that listens on this
/// machine alone.
///
/// An implementation opens a way in under the lamp's identity, and hands each connection that comes
/// through it to the server at `local`. It encrypts to the identity's key, so the plain HTTP the
/// server speaks stays inside it. It never fails the server: when the network is down it tries again.
interface MeetingPoint {

    /// Opens the way in for the lamp whose identity is `identity`.
    ///
    /// @param identity the lamp's Ed25519 key pair
    /// @param local    where the AG-UI server listens
    /// @return what closes it, together with the server
    AutoCloseable open(KeyPair identity, InetSocketAddress local);

    /// The meeting point of this version: it is given the key and does nothing on the network.
    ///
    /// The transport arrives in a later step: Iroh first, through n0's published `computer.iroh:iroh`
    /// jar, whose native library it reaches through JNA, with Tor as the fallback, the Tor Project's
    /// `tor` program run as a child process and driven over its control port. oillamp writes no
    /// native code of its own. The transport replaces this stand-in here, and nothing else changes.
    static MeetingPoint standIn() {
        return (identity, local) -> () -> {};
    }
}
