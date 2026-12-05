package dev.oillamp;

import sprouts.Tuple;

/// The ordered list of changes one piece of work intends to make. [StepRunnerUtil] carries it out,
/// or, in a dry run, only prints it.
///
/// A plan belongs to no phase of starting a lamp. A phase may run several plans, or none, so the
/// phase is reported around its work by [StartupPhaseUtil], not by the plans it runs.
record Plan(Tuple<Step> steps) {

    public static Plan of(Tuple<Step> steps) {
        return new Plan(steps);
    }

}
