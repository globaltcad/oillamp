package dev.lamp;

/// Who wrote a [LampMessage].
///
/// There is no role for instructions: what the agent is told to follow comes from the lamp
/// ([Lamp#useInstructions]), not from a conversation, and the model's thinking is part of the
/// [ASSISTANT] message it led to ([LampMessage#reasoning()]).
public enum LampMessageRole {
    /// A question or other message to the agent, from a person, a job or a client.
    USER,
    /// A message of the agent's: its text, what it thought, and the tools it called.
    ASSISTANT,
    /// The result of one tool call, which [LampMessage#toolCallId()] names.
    TOOL
}
