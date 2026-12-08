package dev.lamp;

import dev.cli.LampId;

/// A tool an [answer][LampMessage.FromAgent] called.
///
/// @param name          the tool's name, such as `bash` or a client's `pick_date`
/// @param argumentsJson the arguments, as the JSON object the agent wrote, whole
public record LampToolCall(LampId.ToolCall id, String name, String argumentsJson) {
    /// @throws IllegalArgumentException when `name` is blank, or `argumentsJson` is not a JSON object
    public LampToolCall {
        if (name.isBlank()) throw new IllegalArgumentException("a tool call needs the name of its tool");
        InternalEventJsonUtil.requireObject(argumentsJson, "the arguments of a tool call");
    }

    /// What the tool was given, as a list of what the agent did shows it: the command for `bash`,
    /// the path for the file tools, otherwise the arguments as JSON.
    public String input() { return InternalToolSummaryUtil.inputOf(argumentsJson); }

    /// [#input()] on one line, its line breaks shown as " ⏎ ", at most 160 characters.
    public String summary() { return InternalToolSummaryUtil.summaryOf(input()); }
}
