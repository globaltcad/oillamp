package dev.oillamp;

import dev.lamp.LampEvent;

/// Three values that one run of oillamp hands to every class doing the work: [CommandExecutionUtil],
/// the phases, [StepRunnerUtil], [Supervisor] and [AgentRunner]. They are bundled only so that those classes
/// take one parameter instead of three; they have nothing else in common.
///
/// @param sink    the only way oillamp says anything. It never prints directly: everything it has
///                to say is a [LampEvent] given to this consumer, which [OilLamp#run] builds to
///                record the event for tests, render it on the console (or as JSON lines when
///                embedded) and pass it to listeners.
/// @param cliOptions the cliOptions from the command line
/// @param version oillamp's version, which `lamp.json` records
record Context(LampEventSink sink, CliOptions cliOptions, String version) { }
