/// The command line of oillamp as values: everything `oillamp` can be asked, one record for each
/// command, in [dev.cli.CliCommand], and the ids they hold, in [dev.cli.LampId].
///
/// The commands are values, and those values are the API: plain immutable records that say what
/// is asked, and nothing about how it runs. A command holds its arguments, its options with a
/// value, and its on/off switches as a set of its own `Flag`s; [dev.cli.CliCommand#arguments()]
/// writes it as the words `oillamp` is called with. The engine reads such words back into the
/// same command, and `dev.lamp.LampClient#run` sends the commands that have an answer.
///
/// The inputs and outputs of the system are values as well, and they are here too: the events the
/// engine reports ([dev.cli.LampEvent]), the problems and exit statuses, the saves, branches,
/// jobs, runs, prompts and conversations that commands and events hold. Each is a public,
/// immutable record, enum or sealed interface.
///
/// Other packages may use this one: the engine, `dev.lamp`, Genies and the AG-UI server.
///
/// It uses nothing outside itself except the JDK and `sprouts`. It never uses the engine,
/// `dev.oillamp`, nor `dev.lamp`, which starts the engine and follows sessions; even the JSON
/// an event travels in is written and read here, with what the JDK gives.
/// `The_Shape_Of_The_Code_Spec` enforces this and lists the public types.
package dev.cli;
