package dev.oillamp;

import dev.lamp.LampStartupPhase;
import sprouts.Tuple;

/// The ordered list of changes one phase intends to make. [StepRunnerUtil] carries it out, or,
/// in a dry run, only prints it.
record Plan(LampStartupPhase phase, Tuple<Step> steps) {

    public static Plan of(LampStartupPhase phase, Tuple<Step> steps) {
        return new Plan(phase, steps);
    }

}
