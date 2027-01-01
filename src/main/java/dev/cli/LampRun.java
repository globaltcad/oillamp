package dev.cli;

import java.util.Optional;

import sprouts.Tuple;

/// One time the agent is woken: by someone asking, by a job, or by the end of its own background
/// task. Runs happen one at a time.
///
/// @param id           `run-` and a number counted per lamp, such as `run-12`. The snapshots
///                     taken as the run began and ended carry it too
/// @param cause        why the agent was woken
/// @param prompt       the question, as written, the job's prompt, or the session's notice of the
///                     task's end; blank for a question that is only files
/// @param conversation the conversation the run continues; empty for a new one
/// @param files        the files attached to the question, as the lamp keeps them
public record LampRun(LampId.Run id, Cause cause, String prompt, Optional<LampId.Conversation.Full> conversation,
                      Tuple<LampFile> files) {

    /// Why the agent was woken for a run.
    public sealed interface Cause {
        /// Someone asked: a person, or a program, with [LampPrompt].
        record Asked() implements Cause {}
        /// A job on the schedule came due.
        record JobDue(LampId.Job job) implements Cause {}
        /// A background task of the agent's ended while the agent was not working in the task's
        /// conversation. The run goes on with the work of the run that started the task.
        record TaskEnded(LampId.Task task) implements Cause {}
    }

    /// A run for a job, or for someone who asked, as runs were before [Cause] said more.
    public LampRun(LampId.Run id, Optional<LampId.Job> job, String prompt, Optional<LampId.Conversation.Full> conversation,
                   Tuple<LampFile> files) {
        this(id, job.<Cause>map(Cause.JobDue::new).orElseGet(Cause.Asked::new), prompt, conversation, files);
    }

    /// The same, for a prompt without files.
    public LampRun(LampId.Run id, Optional<LampId.Job> job, String prompt, Optional<LampId.Conversation.Full> conversation) {
        this(id, job, prompt, conversation, Tuple.of(LampFile.class));
    }

    /// The job that woke the agent; empty when it was not a job.
    public Optional<LampId.Job> job() {
        return cause instanceof Cause.JobDue due ? Optional.of(due.job()) : Optional.empty();
    }
}
