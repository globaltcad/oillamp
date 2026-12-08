package dev.lamp;

/// How a run ended.
public enum LampRunOutcome {
    /// The agent finished and said so.
    FINISHED,
    /// The agent, or the model behind it, failed. The answer says why.
    FAILED,
    /// The run took longer than `schedule.max_run_minutes` and was stopped.
    TIMED_OUT,
    /// The session ended while the agent was working.
    INTERRUPTED,
    /// Someone stopped it, with `oillamp agent <dir> cancel`, [dev.cli.CliCommand.Agent.Cancel] or [LampRunHandle#cancel()].
    CANCELLED,
    /// The run was given a [conversation head][LampConversationHead] that no longer describes its
    /// conversation: for [LampPrompt#continueFrom], because a message was added after the head's
    /// since; for it and [LampPrompt#forkFrom] alike, because the lamp was restored, reset or
    /// switched to another branch of its history since. Lamp checks this when it accepts the run,
    /// and refuses it then (`OIL-CONVERSATION-002`); this outcome is for a run that passed then,
    /// and failed the same check when its turn came. Such a run ends before it starts: the agent
    /// never sees it, and the conversation is as it was. The answer says why. A client reads the
    /// head again and decides what to submit.
    CONFLICT
}
