package dev.acp;

import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

import sprouts.Association;
import sprouts.Tuple;

/// An MCP server the client wants the agent to use.
///
/// @param name    its name, as the client gives it, and `client_may_provide_mcp_servers` lists it
/// @param program what starts it; empty for a server at an address, and for one without a usable command
record OfferedMcpServer(String name, Optional<Program> program) {

    private static final int LONGEST_SHOWN_NAME = 60;

    /// @param command     the program and its arguments
    /// @param environment what it gets besides this process's environment
    record Program(Tuple<String> command, Association<String, String> environment) {
        /// Without the values, which can be passwords.
        @Override public String toString() { return "Program[" + command.first() + "]"; }
    }

    static OfferedMcpServer of(JsonNode server) {
        return new OfferedMcpServer(server.path("name").asText(), programOf(server));
    }

    private static Optional<Program> programOf(JsonNode server) {
        String command = server.path("command").asText();
        if (command.isBlank()) return Optional.empty();
        Tuple<String> line = Tuple.of(command);
        for (JsonNode argument : server.path("args")) line = line.add(argument.asText());
        Association<String, String> environment = Association.between(String.class, String.class);
        for (JsonNode variable : server.path("env")) environment = environment.put(variable.path("name").asText(), variable.path("value").asText());
        return Optional.of(new Program(line, environment));
    }

    /// The name as the person is shown it, within a Markdown code span.
    String shownName() {
        String shown = name.replaceAll("[\\p{Cntrl}`]+", " ").strip();
        if (shown.isEmpty()) return "?";
        return shown.length() > LONGEST_SHOWN_NAME ? shown.substring(0, LONGEST_SHOWN_NAME) + "…" : shown;
    }
}
