/// The command line of oillamp as values: everything `oillamp` can be asked, one record for each
/// command, in [dev.cli.CliCommand], and the ids they hold, in [dev.cli.LampId].
///
/// The commands are values, and those values are the API: plain immutable records that say what
/// is asked, and nothing about how it runs. A command holds its arguments, its options with a
/// value, and its on/off switches as a set of its own `Flag`s; [dev.cli.CliCommand#arguments()]
/// writes it as the words `oillamp` is called with. The engine reads such words back into the
/// same command, and `dev.lamp.LampClient#run` sends the commands that have an answer.
///
/// Other packages may use this one: the engine, `dev.lamp`, Genies and the AG-UI server.
///
/// It uses nothing outside itself except the JDK, `sprouts`, and the value types of `dev.lamp`
/// that commands answer with: the records and events named in [dev.cli.CliCommand.Answered]. It never uses the engine, `dev.oillamp`, nor anything of
/// `dev.lamp` that does something, such as `Lamp` or `LampDirectory`. `The_Shape_Of_The_Code_Spec`
/// enforces this.
package dev.cli;
