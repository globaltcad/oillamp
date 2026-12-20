package dev.cli;

import java.util.Optional;

/// One subagent of the agent's `spawn_agents` call, as [LampAgentProgress.SubagentsChanged]
/// reports it while the call runs: a `pi` of its own in the same sandbox, working on one task.
///
/// @param name     the name the agent gave it in the call, unique in that call
/// @param state    how far it is
/// @param lastTool the tool it used last, such as `bash`; empty before its first
/// @param turns    how many answers its model gave so far
/// @param tokens   how many tokens those answers took, as the model service counted them
/// @param error    why it failed, or that it was stopped; empty otherwise
public record LampSubagent(String name, State state, String lastTool, int turns, long tokens, Optional<String> error) {

    /// How far a subagent is.
    public enum State {
        /// It waits for a free place: at most `agent_tools.max_parallel_subagents` run at once.
        WAITING,
        /// Its `pi` runs.
        RUNNING,
        /// It finished, and its report is in the call's result.
        DONE,
        /// Its `pi` or its model failed.
        FAILED,
        /// The run was stopped before it finished.
        STOPPED
    }

    /// @throws IllegalArgumentException when `name` is blank, or a count is negative
    public LampSubagent {
        if (name.isBlank()) throw new IllegalArgumentException("a subagent needs a name");
        if (turns < 0 || tokens < 0) throw new IllegalArgumentException("a subagent's counts cannot be negative");
    }
}
