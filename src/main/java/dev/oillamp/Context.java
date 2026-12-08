package dev.oillamp;

import dev.lamp.LampEvent;

import sprouts.ValueSet;

/// The values that one run of oillamp hands to every class doing the work: [CommandExecutionUtil],
/// the phases, [StepRunnerUtil], [Supervisor] and [AgentRunner]. They are bundled only so that those classes
/// take one parameter instead of four; they have nothing else in common.
///
/// @param sink         the only way oillamp says anything. It never prints directly: everything it has
///                     to say is a [LampEvent] given to this consumer, which [OilLamp#run] builds to
///                     record the event for tests, render it on the console (or as JSON lines when
///                     embedded) and pass it to listeners.
/// @param presentation how the command line asked for things to be shown
/// @param dryRun       whether the command only shows what it would change: `--dry-run`, or a
///                     command such as `doctor` that never changes the host
/// @param version      oillamp's version, which `lamp.json` records
record Context(LampEventSink sink, ValueSet<Presentation> presentation, boolean dryRun, String version) {

    /// `--embedded`: an application started oillamp and reads its events.
    boolean embedded() {
        return presentation.contains(Presentation.EMBEDDED);
    }

    /// This context, for a part of the work that only shows what it would change.
    Context showingOnly() {
        return new Context(sink, presentation, true, version);
    }
}
