/// oillamp's client API: what a Java application uses to run lamps from its own code, rather
/// than from a shell with `oillamp`.
///
/// The engine, `dev.oillamp`, runs the sandbox in a process of its own. This package starts that
/// process, talks to it and receives what it reports. The way in is [dev.lamp.LampClient#local]:
///
/// - [dev.lamp.LampClient]: sends a [dev.cli.CliCommand] to the engine and returns its answer,
///   starts a session with a [dev.cli.CliCommand.At], and joins one that runs
/// - [dev.lamp.Lamp]: a session the application started or joined, until it closes it
/// - [dev.lamp.LampFailedException]: a command the engine refused, with the [dev.cli.LampProblem]
/// - [dev.lamp.LampRunHandle] and [dev.lamp.LampLauncher]: a run a session follows, and how the
///   engine's process is started
///
/// This package is behaviour only. What goes in and out are values, in `dev.cli`: the commands,
/// [dev.cli.LampEvent], everything the engine reports and passed to the listeners, and what
/// these carry, such as [dev.cli.LampSave], [dev.cli.LampRun] and [dev.cli.LampPrompt].
///
/// Every public type here starts with `Lamp` and every other one with `Internal`, so that a name
/// says whether it is a promise to applications. The engine uses these types too, but this
/// package never imports `dev.oillamp`: an application depends on the engine's words, not on the
/// engine. `The_Shape_Of_The_Code_Spec` enforces both.
///
/// `docs/DECISIONS.md`, "Other applications embed oillamp through `dev.lamp`", says why the engine
/// runs in a process of its own.
package dev.lamp;
