package dev.cli;

import java.util.Optional;

import sprouts.Tuple;

/// One time the agent is woken, by a job or by someone asking. Runs happen one at a time.
///
/// @param id           `run-` and a number counted per lamp, such as `run-12`. The snapshots
///                     taken as the run began and ended carry it too
/// @param job          the job that woke the agent; empty when someone asked
/// @param prompt       the job's prompt, or the question, as written; blank for a question that is
///                     only files
/// @param conversation the conversation the run continues; empty for a new one
/// @param files        the files attached to the question, as the lamp keeps them
public record LampRun(LampId.Run id, Optional<LampId.Job> job, String prompt, Optional<LampId.Conversation.Full> conversation,
                      Tuple<LampFile> files) {

    /// A run whose prompt has no files.
    public LampRun(LampId.Run id, Optional<LampId.Job> job, String prompt, Optional<LampId.Conversation.Full> conversation) {
        this(id, job, prompt, conversation, Tuple.of(LampFile.class));
    }
}
