package dev.agui;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import dev.cli.LampAguiClient;

/// What programs did with the server lately, for the person: the requests of each program that
/// ended the same way, as [LampAguiClient]s, at most [LampAguiClient#MOST] of them, in memory only.
///
/// The server tells the session about them through a listener, at most every [#EVERY_SECONDS]
/// seconds, and only when something changed: a chat app sends many requests, and each would
/// otherwise be news.
final class Clients implements AutoCloseable {

    /// How often, at most, the listener hears of a change.
    static final int EVERY_SECONDS = 2;

    private final Consumer<List<LampAguiClient>> listener;
    private final ScheduledExecutorService telling;
    private final Object lock = new Object();
    private List<LampAguiClient> latestFirst = List.of();
    private boolean changed;

    Clients(Consumer<List<LampAguiClient>> listener) {
        this.listener = listener;
        this.telling = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("agui-clients").factory());
        telling.scheduleWithFixedDelay(this::tell, EVERY_SECONDS, EVERY_SECONDS, TimeUnit.SECONDS);
    }

    /// Notes a request of `userAgent`'s, and what the server did with it.
    void heard(String userAgent, LampAguiClient.Answer answer, Instant at) {
        synchronized (lock) {
            latestFirst = with(latestFirst, clientText(userAgent), answer, at);
            changed = true;
        }
    }

    /// `clients` with one more request of `program`'s answered with `answer`, the latest first,
    /// and no more than [LampAguiClient#MOST]. Pure.
    static List<LampAguiClient> with(List<LampAguiClient> clients, String program, LampAguiClient.Answer answer, Instant at) {
        List<LampAguiClient> next = new ArrayList<>(clients.size() + 1);
        int requests = 1;
        Instant last = at;
        for (LampAguiClient client : clients) {
            if (client.program().equals(program) && client.answer().equals(answer)) {
                requests = client.requests() == Integer.MAX_VALUE ? client.requests() : client.requests() + 1;
                if (client.last().isAfter(last)) last = client.last();
            } else next.add(client);
        }
        next.add(new LampAguiClient(program, answer, requests, last));
        next.sort(Comparator.comparing(LampAguiClient::last).reversed());
        return List.copyOf(next.subList(0, Math.min(next.size(), LampAguiClient.MOST)));
    }

    /// A client's own text as it is kept: one line, without control characters, at most
    /// [LampAguiClient#LONGEST] characters, ending in `…` where it was cut.
    static String clientText(String text) {
        StringBuilder kept = new StringBuilder();
        text.strip().codePoints().forEach(c -> kept.appendCodePoint(Character.isISOControl(c) ? ' ' : c));
        String line = kept.toString().strip();
        if (line.codePointCount(0, line.length()) <= LampAguiClient.LONGEST) return line;
        return line.substring(0, line.offsetByCodePoints(0, LampAguiClient.LONGEST - 1)).strip() + "…";
    }

    private void tell() {
        List<LampAguiClient> now;
        synchronized (lock) {
            if (!changed) return;
            changed = false;
            now = latestFirst;
        }
        try {
            listener.accept(now);
        } catch (RuntimeException ignored) {
            // The session's trouble; the server goes on serving.
        }
    }

    @Override
    public void close() {
        telling.shutdownNow();
    }
}
