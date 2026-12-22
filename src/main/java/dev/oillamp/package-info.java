/// oillamp gives an AI coding agent its own sandboxed Linux machine with a graphical desktop.
///
/// ## This package is internal
///
/// **Everything here is internal, except [dev.oillamp.OilLamp] and [dev.oillamp.Machine].** An
/// application must not rely on anything else in this package: it can change or disappear in any
/// version. The API for applications is elsewhere, and consists of values and a thin layer of
/// behaviour:
///
/// - `dev.cli`: what goes in and out, as immutable values, such as [dev.cli.CliCommand],
///   [dev.cli.LampEvent], [dev.cli.LampProblem] and [dev.cli.LampExitStatus]
/// - `dev.lamp`: how an application starts the engine and talks to it, beginning with
///   [dev.lamp.LampClient]
///
/// ## Package-private by default
///
/// When you add code here, write no `public`:
///
/// - A **class** in this package is package-private. Java then keeps other packages from using
///   it, so it can be changed without breaking any caller. That is also why all the engine's code
///   is in one package: sub-packages would need public types to talk to each other, and those
///   would be visible to everyone.
/// - A **member** of such a class is package-private too, or `private` if only its own class uses
///   it. `public` there would give no one access, but make the member look like API. It is written
///   only where Java demands it, as on a method that implements one of an interface.
/// - What an application needs to **know** becomes a value in `dev.cli`, not a public class here.
///
/// A package-private class therefore needs no comment saying that it is internal. The two public
/// types each say why they are public:
///
/// - [dev.oillamp.OilLamp]: the entry point, `OilLamp.on(machine).run(argv)`
/// - [dev.oillamp.Machine]: everything oillamp does to the outside world goes through it
///
/// `The_Shape_Of_The_Code_Spec` fails the build when a third type becomes public, or when an
/// internal one declares a needless `public` member. Before changing that, read the reasons of
/// the two, and say in the commit why a third is needed.
///
/// ## The tests use only the public types
///
/// The Spock scenarios are in package `oillamp`, outside this one, so they can only call
/// [dev.oillamp.OilLamp#run(java.lang.String...)] and check events, problems and exit codes,
/// as any other caller would.
///
/// ## Deciding and doing
///
/// Most classes only decide: they take values and return values, with no file access,
/// processes, clock or randomness. Only the classes on the allowlist in
/// `The_Shape_Of_The_Code_Spec` actually do things. The phases gather facts, pass them to a pure
/// planner, and hand the resulting plan to [StepRunnerUtil]. A dry run builds the same
/// plan and only prints it, so what `--dry-run` shows is what a real run would do.
///
/// ## Values and places
///
/// A value is a fact that never changes, such as a record describing what `podman info` said. A
/// place is something whose content changes over time: a file, a socket path, a container, a
/// field. The code decides with values and keeps its places few:
///
/// - Data is immutable records, validated in their constructors. Collections in them are Sprouts
///   persistent collections, where adding returns a new collection. There is no `null`.
/// - Starting up, places are read once into fact records ([dev.oillamp.HostFacts],
///   [dev.oillamp.LampState], [LampTomlConfig]), a pure planner turns them into a
///   [dev.oillamp.Plan], and only [StepRunnerUtil] writes to places.
/// - During a session, everything that happens becomes a [dev.oillamp.SessionEvent] on one queue.
///   [dev.oillamp.SessionMachine] turns state and event into a new state and a list of
///   [dev.oillamp.SessionAction]s, all values. The one field that changes,
///   `Supervisor.state`, has one writer: the event loop.
///
/// The places themselves, with who writes them and how long they last:
///
/// - the lamp directory: configuration, identity, lock, keys, session files, the socket
///   directories the container uses, recordings, the network log and the agent's home
///   ([dev.oillamp.LampLayout]);
/// - the runtime directory `$XDG_RUNTIME_DIR/oillamp/<agent id>/`, outside the lamp and in memory:
///   the host-only sockets and a short symlink to the lamp's sockets;
/// - podman's storage: the image and, during a session, the container;
/// - the supervisor's memory, and the terminal it reports to. No session log is written.
///
/// When the code needs a fact, it asks the place that is authoritative for it rather than a copy:
/// the lock rather than `session.json`, podman's labels rather than a registry, a connection
/// attempt rather than the existence of a socket file.
///
/// `docs/ARCHITECTURE.md` describes the whole design; its section "Where state lives" lists every
/// place.
package dev.oillamp;
