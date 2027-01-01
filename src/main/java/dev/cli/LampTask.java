package dev.cli;

/// A command the agent runs in the background with its tool `background_start`, detached from the
/// turn that started it, so that the agent can answer the person meanwhile. The session runs it in
/// the sandbox, writes what it prints to `~/.genie/tasks/<id>.log` in the agent's home, and reports
/// each change with [LampEvent.TaskChanged]. Tasks last as long as the session: stopping the lamp
/// stops them.
///
/// When a task ends by itself, the session tells the agent in the conversation it was started in:
/// as a message that joins the run in progress there, or else in a run of its own, whose
/// [LampRun#cause()] is [LampRun.Cause.TaskEnded].
///
/// @param id           the task's id, such as `task-3`
/// @param conversation the conversation of the run that started it, where its end is reported
/// @param startedIn    the run that started it
/// @param toolCall     the agent's `background_start` call that started it, in that conversation
/// @param command      the shell command, as the agent wrote it
/// @param label        the short name the agent gave it; empty when it gave none
/// @param state        whether it still runs, and how it ended
public record LampTask(LampId.Task id, LampId.Conversation.Full conversation, LampId.Run startedIn,
                       LampId.ToolCall toolCall, String command, String label, State state) {

    /// Whether a task still runs, and how it ended. The agent is told when a task ends as
    /// [Exited] or [Lost]; not when it was [Stopped].
    public sealed interface State {
        /// It runs.
        record Running() implements State {}
        /// Its command ended by itself.
        ///
        /// @param exitCode the command's exit status: 0 for success
        record Exited(int exitCode) implements State {}
        /// It was stopped: by the agent, with `background_stop`, or because the session ended.
        record Stopped() implements State {}
        /// The session lost it: the connection into the sandbox that ran it broke.
        ///
        /// @param why what happened, in words
        record Lost(String why) implements State {}
    }

    /// @throws IllegalArgumentException when `command` is blank
    public LampTask {
        if (command.isBlank()) throw new IllegalArgumentException("a task needs a command");
    }

    public boolean running() { return state instanceof State.Running; }

    /// The same task in another state.
    public LampTask in(State next) { return new LampTask(id, conversation, startedIn, toolCall, command, label, next); }
}
