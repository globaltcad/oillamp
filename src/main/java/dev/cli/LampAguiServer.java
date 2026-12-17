package dev.cli;

import java.net.URI;

import sprouts.Tuple;

/// A lamp's AG-UI server, as its running session reports it in [LampSessionStatus#agui()]: where
/// it listens, what it serves, and which clients used it lately (`docs/AGUI.md`).
///
/// It is what the session runs, not what the lamp's file says. The session reads `[agui]` as it
/// starts, so a change to the file takes effect at its next start; until then, [#settings()] and
/// the file may differ.
///
/// @param address  where a program on this machine reaches the server, such as
///                 `http://127.0.0.1:7700/`. The server speaks plain HTTP; HTTPS is the job of a
///                 reverse proxy in front of it
/// @param settings the `[agui]` table the session started the server with, as
///                 [LampConfig#agui()] has it; its `serve` is never [LampAguiServing#OFF]
///                 With [LampAguiServing#ANYWHERE], its [LampConfig.Agui#identity()] is the
///                 lamp's address for the person's own devices
/// @param clients  what programs did with the server lately, the latest first: [LampAguiClient]
public record LampAguiServer(URI address, LampConfig.Agui settings, Tuple<LampAguiClient> clients) {}
