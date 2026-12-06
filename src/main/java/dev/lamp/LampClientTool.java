package dev.lamp;

/// A tool the client offers the agent for one run, with [LampPrompt#withClientTools]: the client,
/// not the sandbox, carries it out. A chat window may offer `pick_date`, which shows the person a
/// calendar, or `confirm_order`, which asks them to approve.
///
/// When the agent calls it, the run reports the call ([LampAgentProgress.ToolCallOpened] to
/// [LampAgentProgress.ToolCallClosed]) and then [LampAgentProgress.ClientToolWaiting]. The agent
/// waits until a client answers with [LampRunHandle#answerToolCall] or [Lamp#answerToolCall], or
/// until the time given with the tools has passed.
///
/// @param name           what the agent calls it by: a letter or `_`, then up to 63 letters,
///                       digits, `_` or `-`. It must not be the name of one of the agent's own tools
/// @param description    what it does, for the agent
/// @param parametersJson the JSON Schema of its arguments, a JSON object
public record LampClientTool(String name, String description, String parametersJson) {
    /// @throws IllegalArgumentException when `name` is not such a name, `description` is blank,
    ///                                  or `parametersJson` is not a JSON object
    public LampClientTool {
        if (!name.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}"))
            throw new IllegalArgumentException("not a name a tool can have: \"" + name + "\"");
        if (description.isBlank()) throw new IllegalArgumentException("a tool needs a description for the agent");
        InternalEventJsonUtil.requireObject(parametersJson, "the parameters of a tool");
    }
}
