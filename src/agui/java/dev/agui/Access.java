package dev.agui;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import dev.cli.LampAguiClient;
import dev.cli.LampAguiToken;

/// Who may use the server: a request must be addressed to one of its host names, come from no web
/// page or from one of the allowed origins, and carry one of the tokens. Pure: it is given a
/// request's method and headers, and says what to do with it.
///
/// The order of the checks follows what each protects against:
///
/// 1. `Host`, against DNS rebinding: a web page whose own host name was made to point at this
///    machine would otherwise reach the server as if it were its own site. Requests addressed
///    to `localhost`, `127.0.0.1` or `[::1]` are answered, and those to `hosts`, the names a
///    reverse proxy serves it under.
/// 2. `Origin`, which browsers add to every request a web page makes, and which the page cannot
///    change: a page from anywhere but `webOrigins` is refused, even with a token. Apps and
///    scripts send no origin.
/// 3. The browser's preflight (`OPTIONS`), which carries no token, for an allowed origin.
/// 4. `Authorization: Bearer <token>`, whose SHA-256 must be that of one of `tokens`, a random
///    token's or a login's alike. A token from an address that is held back for sending too
///    many unknown tokens is not looked at: so a guess that is right is told apart from one
///    that is wrong no sooner than the others.
///
/// @param hosts      the host names the server answers to besides the loopback names, in lowercase
/// @param webOrigins the origins of the web pages that may use it
/// @param tokens     the SHA-256 of each token, random or a login's
record Access(Set<String> hosts, Set<String> webOrigins, List<LampAguiToken> tokens) {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    Access {
        hosts = Set.copyOf(hosts);
        webOrigins = Set.copyOf(webOrigins);
        tokens = List.copyOf(tokens);
    }

    /// What to do with a request.
    sealed interface Verdict {
        /// Serve it. `origin` is the web page's, which the response names so that the browser
        /// lets the page read it; empty for an app or a script. `token` is the one of `tokens`
        /// whose SHA-256 is that of the request's token.
        record Serve(Optional<String> origin, LampAguiToken token) implements Verdict {}

        /// Answer the browser's preflight for `origin`: it may send the request itself next.
        record Preflight(String origin) implements Verdict {}

        /// Refuse it with an HTTP status, and why, for the client, and for the person in
        /// `answer`. `origin` as for [Serve], so that an allowed web page can read why.
        record Refuse(int status, String why, Optional<String> origin, LampAguiClient.Answer answer) implements Verdict {}

        /// Refuse it with `429`, without looking at its token: its address sent too many tokens
        /// the server did not know, and may send one again in `retryAfter`. `origin` as for [Serve].
        record HoldBack(Duration retryAfter, Optional<String> origin) implements Verdict {}
    }

    /// @param host          the `Host` header, if any
    /// @param origin        the `Origin` header, if any
    /// @param authorization the `Authorization` header, if any
    /// @param holdBack      how long the request's address is held back still, for sending too
    ///                      many unknown tokens; empty when it is not
    Verdict judge(String method, Optional<String> host, Optional<String> origin, Optional<String> authorization,
                  Optional<Duration> holdBack) {
        Optional<String> name = host.map(Access::hostName);
        if (name.isEmpty() || !(LOOPBACK.contains(name.get()) || hosts.contains(name.get())))
            return new Verdict.Refuse(421, "this server does not answer requests addressed to \"" + host.orElse("") + "\"", Optional.empty(),
                    new LampAguiClient.Answer.HostNotServed(Clients.clientText(host.orElse(""))));
        if (origin.isPresent() && !webOrigins.contains(origin.get()))
            return new Verdict.Refuse(403, "web pages from " + origin.get() + " may not use this server", Optional.empty(),
                    new LampAguiClient.Answer.OriginNotAllowed(Clients.clientText(origin.get())));
        if (method.equals("OPTIONS") && origin.isPresent()) return new Verdict.Preflight(origin.get());
        Optional<String> token = authorization.filter(value -> value.regionMatches(true, 0, "Bearer ", 0, 7))
                .map(value -> value.substring(7).strip()).filter(value -> !value.isEmpty());
        if (token.isEmpty())
            return new Verdict.Refuse(401, "the request carries no token this server accepts", origin, new LampAguiClient.Answer.NoToken());
        if (holdBack.isPresent()) return new Verdict.HoldBack(holdBack.get(), origin);
        Optional<LampAguiToken> known = known(token.get());
        if (known.isEmpty())
            return new Verdict.Refuse(401, "the request carries no token this server accepts", origin, new LampAguiClient.Answer.UnknownToken());
        return new Verdict.Serve(origin, known.get());
    }

    /// The one of `tokens` whose SHA-256 is `token`'s, if any: the first, should two have the
    /// same. It compares with every one of them, whatever it found, and each comparison takes as
    /// long as any other, so that how long a refusal takes tells nothing about the hashes. A
    /// login's username plays no part.
    private Optional<LampAguiToken> known(String token) {
        byte[] hash = sha256(token);
        LampAguiToken known = null;
        for (LampAguiToken expected : tokens)
            if (MessageDigest.isEqual(hash, HexFormat.of().parseHex(expected.sha256())) && known == null) known = expected;
        return Optional.ofNullable(known);
    }

    /// The host name of a `Host` header, without its port, in lowercase.
    static String hostName(String header) {
        String host = header.strip().toLowerCase(Locale.ROOT);
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            return end < 0 ? host : host.substring(0, end + 1);
        }
        int colon = host.indexOf(':');
        return colon < 0 ? host : host.substring(0, colon);
    }

    private static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java runtime has SHA-256", impossible);
        }
    }

    /// The methods and headers a preflight allows.
    static final List<String> ALLOWED_METHODS = List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS");
    static final List<String> ALLOWED_HEADERS = List.of("authorization", "content-type", "accept", "range", "if-range", "if-none-match");
}
