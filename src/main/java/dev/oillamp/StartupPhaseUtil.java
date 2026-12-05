package dev.oillamp;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Predicate;
import java.util.function.Supplier;

import dev.lamp.LampEvent;
import dev.lamp.LampStartupPhase;

/// Reports one phase of starting a lamp around all the work it does: [LampEvent.PhaseStarted]
/// before it, and [LampEvent.PhaseFinished] after it, with how long the whole phase took.
///
/// The phase is reported exactly once, however many plans its work runs, including none: a host
/// that needs nothing and an image that already exists are still checked, and a follower sees that.
/// A phase that fails reports no [LampEvent.PhaseFinished]; its problems say why it ended.
final class StartupPhaseUtil {

    private StartupPhaseUtil() {}

    static <T> Result<T> report(
            Machine machine,
            Context context,
            LampStartupPhase phase,
            Supplier<Result<T>> work
    ) {
        return report(machine, context, phase, work, Result::isOk);
    }

    static <T> T report(
            Machine machine,
            Context context,
            LampStartupPhase phase,
            Supplier<T> work,
            Predicate<T> succeeded
    ) {
        context.sink().accept(new LampEvent.PhaseStarted(phase));
        Instant started = machine.now();
        T outcome = work.get();

        if (succeeded.test(outcome))
            context.sink().accept(new LampEvent.PhaseFinished(phase, Duration.between(started, machine.now())));

        return outcome;
    }
}
