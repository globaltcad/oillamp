package dev.lamp;

import com.fasterxml.jackson.databind.JsonNode;

/// How a tool call is summed up for a list of what the agent did: the `summary()` of
/// [LampToolCall] and of [LampConversation.ToolCall], worked out from their input.
final class InternalToolSummaryUtil {

    private InternalToolSummaryUtil() {}

    /// How long a summary may be, in characters.
    private static final int LENGTH = 160;

    /// The input of a call with these arguments: the first of the fields `command`, `path`,
    /// `file_path`, `pattern` and `url` that is text, otherwise the arguments as JSON.
    static String inputOf(String argumentsJson) {
        JsonNode arguments = InternalEventJsonUtil.requireJson(argumentsJson, "the arguments of a tool call");
        for (String field : new String[] {"command", "path", "file_path", "pattern", "url"})
            if (arguments.path(field).isTextual()) return arguments.path(field).asText();
        return argumentsJson;
    }

    /// `input` on one line, each line break with the space around it shown as " ⏎ ", and cut
    /// short with "…" when it is longer than [#LENGTH].
    static String summaryOf(String input) {
        String line = input.strip().replaceAll("\\s*\\n\\s*", " ⏎ ");
        return line.length() <= LENGTH ? line : line.substring(0, LENGTH - 1) + "…";
    }
}
