package dev.acp;

import java.nio.file.Path;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampToolCall;

/// How an editor shows a call of one of the agent's tools: pi's own (`read`, `edit`, `write`,
/// `bash`, `grep`, `find`, `ls`), oillamp's for the person's computer (`host_…`), and any other.
///
/// @param title     one line that says what the call does
/// @param kind      ACP's category for the tool, which picks an icon
/// @param input     the call's arguments
/// @param locations the files on the person's computer the call is about, as ACP's `locations`
/// @param diffs     what the call changes in files, as ACP's `content`; empty for a call that
///                  changes none, or whose arguments do not say
record ToolCallView(String title, String kind, JsonNode input, ArrayNode locations, ArrayNode diffs) {

    static ToolCallView of(LampToolCall call, PathMapping paths) {
        JsonNode arguments = argumentsOf(call);
        String tool = plainName(call.name());
        Optional<String> path = text(arguments, "path");
        // The tools for the person's computer take its paths, and the others the sandbox's.
        // Those of the client's MCP servers are not known here, and what they call a path neither.
        Optional<Path> file = isOfTheClient(call.name()) ? Optional.empty()
                : isForTheComputer(tool) ? path.filter(named -> named.startsWith("/") && named.indexOf(0) < 0).map(Path::of)
                : path.flatMap(paths::onTheComputer);

        ArrayNode locations = Wire.JSON.createArrayNode();
        file.ifPresent(where -> {
            ObjectNode location = locations.addObject().put("path", where.toString());
            int line = tool.equals("read") ? arguments.path("offset").asInt(0) : 0;
            if (line > 0) location.put("line", line);
        });
        String title = switch (tool) {
            case "bash" -> call.summary();
            case "read", "edit", "write", "ls" -> tool + path.map(named -> " " + paths.shown(named)).orElse("");
            default -> (isOfTheClient(tool) ? ofTheClient(tool) : tool) + (arguments.isEmpty() ? "" : ": " + call.summary());
        };
        ArrayNode diffs = Wire.JSON.createArrayNode();
        file.ifPresent(where -> addDiffs(tool, arguments, where, diffs));
        return new ToolCallView(title, kindOf(call.name()), arguments, locations, diffs);
    }

    /// ACP's category for the tool `name`.
    static String kindOf(String name) {
        return switch (plainName(name)) {
            case "read", "host_read_file", "host_stat", "host_list_dir" -> "read";
            case "edit", "write", "host_edit_file", "host_write_file" -> "edit";
            case "bash", "host_bash" -> "execute";
            case "grep", "find", "ls" -> "search";
            default -> "other";
        };
    }

    /// The name of a tool without that of the MCP server it comes from: `host_bash` for
    /// `mcp__oillamp__host_bash`. A tool of the client's keeps its whole name, so that its `bash` is
    /// never taken for the one in the sandbox.
    static String plainName(String name) {
        int server = name.startsWith("mcp__") ? name.lastIndexOf("__") : -1;
        return server < 0 || server + 2 == name.length() ? name : name.substring(server + 2);
    }

    private static boolean isOfTheClient(String tool) { return tool.startsWith(ClientMcpServers.TOOL_PREFIX); }

    /// `bash (ide, on your computer)` for `client__ide__bash`.
    private static String ofTheClient(String tool) {
        String name = tool.substring(ClientMcpServers.TOOL_PREFIX.length());
        int server = name.indexOf("__");
        return server < 0 ? name + " (on your computer)" : name.substring(server + 2) + " (" + name.substring(0, server) + ", on your computer)";
    }

    private static JsonNode argumentsOf(LampToolCall call) {
        try {
            return Wire.JSON.readTree(call.argumentsJson());
        } catch (JsonProcessingException impossible) {
            // LampToolCall refuses arguments that are not a JSON object.
            return Wire.JSON.createObjectNode();
        }
    }

    private static boolean isForTheComputer(String tool) { return tool.startsWith("host_"); }

    private static void addDiffs(String tool, JsonNode input, Path file, ArrayNode diffs) {
        switch (tool) {
            case "edit" -> {
                addDiff(file, text(input, "oldText"), text(input, "newText"), diffs);
                for (JsonNode edit : input.path("edits")) addDiff(file, text(edit, "oldText"), text(edit, "newText"), diffs);
            }
            case "host_edit_file" -> addDiff(file, text(input, "old_text"), text(input, "new_text"), diffs);
            // What the file held before is not in the call. ACP shows it as a new file.
            case "write" -> addDiff(file, Optional.empty(), text(input, "content"), diffs);
            case "host_write_file" -> addDiff(file, Optional.empty(), text(input, "text"), diffs);
            default -> { }
        }
    }

    private static void addDiff(Path file, Optional<String> before, Optional<String> after, ArrayNode diffs) {
        after.ifPresent(text -> {
            ObjectNode diff = diffs.addObject().put("type", "diff").put("path", file.toString()).put("newText", text);
            before.ifPresent(old -> diff.put("oldText", old));
        });
    }

    private static Optional<String> text(JsonNode object, String field) {
        return Optional.ofNullable(object.path(field).textValue());
    }
}
