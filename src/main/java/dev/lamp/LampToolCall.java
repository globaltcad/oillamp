package dev.lamp;

/// A tool an [answer][LampMessage.FromAgent] called.
///
/// @param id            unique within the conversation, on all its branches, as the model service or
///                      the client chose it: 1 to 256 characters without spaces or control
///                      characters; the [result][LampMessage.ToolResult] that answers the
///                      call names it as its [LampMessage.ToolResult#toolCallId()]
/// @param name          the tool's name, such as `bash` or a client's `pick_date`
/// @param argumentsJson the arguments, as the JSON object the agent wrote, whole
public record LampToolCall(String id, String name, String argumentsJson) {
    /// @throws IllegalArgumentException when `id` is not a [message id][LampMessage#id()],
    ///                                  `name` is blank, or `argumentsJson` is not a JSON object
    public LampToolCall {
        InternalEventJsonUtil.requireId(id, "a tool call");
        if (name.isBlank()) throw new IllegalArgumentException("a tool call needs the name of its tool");
        InternalEventJsonUtil.requireObject(argumentsJson, "the arguments of a tool call");
    }

    /// What the tool was given, as a list of what the agent did shows it: the command for `bash`,
    /// the path for the file tools, otherwise the arguments as JSON.
    public String input() { return InternalToolSummaryUtil.inputOf(argumentsJson); }

    /// [#input()] on one line, its line breaks shown as " ⏎ ", at most 160 characters.
    public String summary() { return InternalToolSummaryUtil.summaryOf(input()); }
}
