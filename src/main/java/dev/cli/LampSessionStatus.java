package dev.cli;

import java.time.Duration;
import java.util.Optional;

import sprouts.Tuple;

/// What a session is doing, as [LampEvent.SessionStateChanged] reports it each time it changes.
///
/// It describes the supervisor's internal state rather than exposing it, so that those states
/// can change without changing this type.
///
/// @param state       one of `starting`, `awaiting-terminal`, `running`, `shutting-down` and
///                    `stopped`
/// @param detail      the same in a sentence for people, such as "waiting for your terminal window"
/// @param uptime      how long ago the session started
/// @param extraShells how many shells are attached besides the terminal window, such as
///                    `oillamp shell` or a command run with `Lamp#exec`
/// @param webPorts    the web servers in the sandbox the browser can open, as `[web]` publishes
///                    them; empty before the session has opened them, and when it publishes none
/// @param agui        the AG-UI server the session runs, from when it listens until the session
///                    begins to shut down; empty while it runs none, as when `[agui]` has it off
public record LampSessionStatus(String state, String detail, Duration uptime, int extraShells,
                                Tuple<LampWebPort> webPorts, Optional<LampAguiServer> agui) {

    /// The status of a session that runs no AG-UI server.
    public LampSessionStatus(String state, String detail, Duration uptime, int extraShells, Tuple<LampWebPort> webPorts) {
        this(state, detail, uptime, extraShells, webPorts, Optional.empty());
    }
}
