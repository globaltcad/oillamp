package dev.agui;

import java.util.Optional;

/// Who watches the lamp's desktop over AG-UI. The desktop takes the size of the panel the watching
/// client shows it in, and it has one size at a time, so one client watches it at a time: the one
/// whose `GET /desktop` [took][#take] it, until its stream ends.
///
/// A client may name itself as a `watcher`. When the client that watches comes again under the same
/// name, such as to watch at another size, its new stream replaces its old one at once: the server
/// would learn that the old connection is gone only when a write to it fails, seconds later.
final class Desktop {

    /// One client's stream of the desktop.
    ///
    /// @param watcher the name the client gave itself, if it did
    /// @param end     ends the stream, for a stream of the same watcher that replaces it
    record Watch(Optional<String> watcher, Runnable end) {}

    private Optional<Watch> current = Optional.empty();

    /// Lets a client watch the desktop, unless another one does.
    ///
    /// @return the client's watch, which it [leaves][#leave] once it stops; empty when another
    ///         client watches
    synchronized Optional<Watch> take(Optional<String> watcher, Runnable end) {
        if (current.isPresent()) {
            if (watcher.isEmpty() || !current.get().watcher().equals(watcher)) return Optional.empty();
            current.get().end().run();
        }
        current = Optional.of(new Watch(watcher, end));
        return current;
    }

    /// The client of `watch` stopped watching.
    ///
    /// @return whether the desktop was still the client's, rather than taken over by its next stream:
    ///         only then does the desktop get its own size back
    synchronized boolean leave(Watch watch) {
        if (current.filter(now -> now == watch).isEmpty()) return false;
        current = Optional.empty();
        return true;
    }
}
