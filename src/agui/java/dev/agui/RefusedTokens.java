package dev.agui;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/// When each address last sent tokens the server did not know, so that the server can hold back
/// an address that guesses: one that sent [#MOST] of them within [#WITHIN] gets no token looked at
/// until the oldest of those is [#WITHIN] old (`docs/AGUI.md`, "Guessing").
///
/// It keeps the address and the times alone, never anything made from a token, in memory, and
/// for at most [#ADDRESSES] addresses: past that, the address whose last refusal is the oldest
/// goes first. A token the server accepted is never noted here.
final class RefusedTokens {

    /// How many refused tokens within [#WITHIN] hold an address back.
    static final int MOST = 10;
    /// The time in which [#MOST] refused tokens hold an address back.
    static final Duration WITHIN = Duration.ofMinutes(1);
    /// How many addresses it keeps at most.
    static final int ADDRESSES = 4096;

    private final Clock clock;
    private final Map<InetAddress, ArrayDeque<Instant>> refused = new HashMap<>();

    RefusedTokens(Clock clock) {
        this.clock = clock;
    }

    /// How long `from` is held back still; empty when it may send a token now.
    synchronized Optional<Duration> holdBack(InetAddress from) {
        ArrayDeque<Instant> times = refused.get(from);
        if (times == null || times.size() < MOST) return Optional.empty();
        Duration left = Duration.between(clock.instant(), times.peekFirst().plus(WITHIN));
        return left.isPositive() ? Optional.of(left) : Optional.empty();
    }

    /// Notes that `from` sent a token the server did not know.
    synchronized void refused(InetAddress from) {
        Instant now = clock.instant();
        if (!refused.containsKey(from) && refused.size() >= ADDRESSES) makeRoom(now);
        ArrayDeque<Instant> times = refused.computeIfAbsent(from, _ -> new ArrayDeque<>(MOST));
        times.addLast(now);
        while (times.size() > MOST) times.removeFirst();
    }

    /// Forgets the addresses whose last refusal is more than [#WITHIN] ago, or, when there are
    /// none, the one whose last refusal is the oldest.
    private void makeRoom(Instant now) {
        refused.values().removeIf(times -> !times.peekLast().plus(WITHIN).isAfter(now));
        if (refused.size() < ADDRESSES) return;
        refused.entrySet().stream().min(Comparator.comparing(entry -> entry.getValue().peekLast()))
                .map(Map.Entry::getKey).ifPresent(refused::remove);
    }
}
