package dev.oillamp;

import dev.lamp.LampEvent;
import dev.lamp.LampProblem;
import sprouts.Tuple;

import java.util.Objects;

/// Instead of logging plain strings, Oillamp deliberately
/// models descriptive event message objects (see [LampEvent]).
/// Depending on how Oillamp is used, these events may be
/// shown in the CLI, or received and interpreted by an embedded
/// Java application built on top of [dev.lamp.Lamp].
@FunctionalInterface
interface LampEventSink {
    void accept(LampEvent event);

    /// Each problem as a [LampEvent.Failure] if it is an error, otherwise as a [LampEvent.Warning].
    default void acceptProblems(Tuple<LampProblem> problems) {
        for (LampProblem problem : problems)
            this.accept(problem.isError()
                    ? new LampEvent.Failure(problem)
                    : new LampEvent.Warning(problem));
    }

    /// Returns a composed `LampEventSink` that performs, in sequence, this
    /// operation followed by the `after` operation. If performing either
    /// operation throws an exception, it is relayed to the caller of the
    /// composed operation.  If performing this operation throws an exception,
    /// the `after` operation will not be performed.
    ///
    /// @param after the operation to perform after this operation
    /// @return a composed `LampEventSink` that performs in sequence this
    /// operation followed by the `after` operation
    /// @throws NullPointerException if `after` is null
    default LampEventSink andThen(LampEventSink after) {
        Objects.requireNonNull(after);
        return (LampEvent e) -> { accept(e); after.accept(e); };
    }
}
