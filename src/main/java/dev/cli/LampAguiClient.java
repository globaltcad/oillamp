package dev.cli;

import java.time.Instant;

/// The requests of one program to a lamp's AG-UI server that ended the same way, as the server
/// remembers them while it runs, in [LampAguiServer#clients()]: those it served with one token,
/// or those it refused for one reason. So that a person can see whether their chat app reached
/// the server, and if not, why.
///
/// The server keeps them in memory only, for as long as it runs, and only the
/// [most recent][#MOST]: the one whose last request is the oldest goes first. It keeps no token,
/// nor anything made from a token it refused.
///
/// @param program  the program, as the requests' `User-Agent` header names it, such as
///                 `ChatApp/1.2 (Linux)`; empty when they had none. It is the client's own text:
///                 one line, without control characters, at most [#LONGEST] characters, ending in
///                 `…` where it was cut
/// @param answer   what the server did with them
/// @param requests how many there were
/// @param last     when the last of them came
public record LampAguiClient(String program, Answer answer, int requests, Instant last) {

    /// How many the server keeps.
    public static final int MOST = 16;
    /// The most characters of a client's own text kept: its program, and the origin or the host
    /// name it was refused for.
    public static final int LONGEST = 120;

    /// What the server did with a client's requests.
    public sealed interface Answer {

        /// It took them past its checks: they carried a token it accepts. Whether each then went
        /// well, such as a run the agent was busy for, the client knows and shows.
        ///
        /// @param token    the first 8 hexadecimal digits of the token's SHA-256, as
        ///                 `tokens_as_sha256` or `logins_as_sha256` lists it, which tell a person
        ///                 which of their tokens the client uses
        /// @param username the username of the login whose token it is, so that a person sees who
        ///                 signed in; empty for a random token
        record Served(String token, String username) implements Answer {}

        /// It refused them with `401`: they carried no token.
        record NoToken() implements Answer {}

        /// It refused them with `401`: their token is not one whose SHA-256 `tokens_as_sha256` or
        /// `logins_as_sha256` lists, such as one that was taken out of the list, mistyped, or made
        /// from a wrong password. Ten of them from one address within a minute hold that address
        /// back: [TooManyUnknownTokens].
        record UnknownToken() implements Answer {}

        /// It refused them with `429`, without looking at their tokens: the address they came
        /// from had sent 10 tokens it did not know within a minute, so it takes none from there
        /// until that minute has passed. Someone may be guessing a password, or a client keeps
        /// sending a token that was taken out of the list. Behind a reverse proxy every client
        /// comes from the proxy's address, so they are all held back together.
        record TooManyUnknownTokens() implements Answer {}

        /// It refused them with `403`: they came from a web page whose origin
        /// `allowed_web_origins` does not list.
        ///
        /// @param origin the page's origin, such as `https://chat.example.com`, as the browser
        ///               sent it, kept as [LampAguiClient#program()] is
        record OriginNotAllowed(String origin) implements Answer {}

        /// It refused them with `421`: they were addressed to a host name the server does not
        /// answer to, neither `localhost`, `127.0.0.1` nor `[::1]`, nor one of `hosts`.
        ///
        /// @param host the `Host` header they carried, such as `agent.example.com:7700`; empty
        ///             when they carried none. Kept as [LampAguiClient#program()] is
        record HostNotServed(String host) implements Answer {}
    }
}
