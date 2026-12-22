package dev.acp;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

import dev.cli.LampClientTool;

import sprouts.Tuple;

/// The MCP servers a client brings for one session. Those the lamp's `oillamp.toml` names in
/// `client_may_provide_mcp_servers` are started before the first prompt that may use them, and run
/// until the session is closed. The others are never started nor contacted.
///
/// They run on the person's computer with the person's rights, so what their tools do passes neither
/// the sandbox nor the checks of `[host_access]`. That is why no server is allowed unless named.
final class ClientMcpServers implements AutoCloseable {

    /// Before the names of these tools, as in `client__<server>__<tool>`. It keeps them apart from those
    /// of the lamp's own MCP servers, which the agent has as `mcp__<server>__<tool>`.
    static final String TOOL_PREFIX = "client__";
    private static final int LONGEST_TOOL_NAME = 64;
    /// More would fill the context of most models with one answer.
    private static final int LONGEST_ANSWER = 100_000;
    /// They go with every prompt.
    private static final int LONGEST_INSTRUCTIONS = 20_000;

    /// A tool of one of the servers.
    record Tool(McpProgram server, String name) {

        /// @param failed whether `text` is the tool's error
        record Answer(String text, boolean failed) {}

        /// Carries out a call. Interrupting the thread takes it back.
        Answer call(String argumentsJson, Duration within) throws IOException, InterruptedException {
            JsonNode result = server.call(name, Wire.JSON.readTree(argumentsJson), within);
            StringBuilder text = new StringBuilder();
            for (JsonNode part : result.path("content")) {
                if (!text.isEmpty()) text.append('\n');
                text.append(switch (part.path("type").asText()) {
                    case "text" -> part.path("text").asText();
                    case "resource" -> part.path("resource").path("text").asText("[a file that is not text]");
                    case "resource_link" -> part.path("uri").asText();
                    default -> "[" + part.path("type").asText("something") + ", which cannot be passed on]";
                });
            }
            if (text.isEmpty() && result.has("structuredContent")) text.append(result.path("structuredContent"));
            if (text.length() > LONGEST_ANSWER) {
                text.setLength(LONGEST_ANSWER);
                text.append("\n[cut here: the answer was longer than ").append(LONGEST_ANSWER).append(" characters]");
            }
            return new Answer(text.toString(), result.path("isError").asBoolean());
        }
    }

    /// What the servers give the agent for one prompt.
    ///
    /// @param described    the tools, as the agent is told of them
    /// @param byName       the same tools, by the names the agent calls them by
    /// @param instructions what the servers say about using their tools, for the agent
    /// @param notice       what the person is to be told about the servers, before the answer
    record Offer(Tuple<LampClientTool> described, Map<String, Tool> byName, Optional<String> instructions, Optional<String> notice) {}

    private static final class Slot {
        private final OfferedMcpServer server;
        private Optional<McpProgram> running = Optional.empty();
        /// It could not be used. Not tried again, as each prompt would wait for it.
        private boolean givenUp;
        private boolean personKnowsItIsLeftOut;

        private Slot(OfferedMcpServer server) { this.server = server; }
    }

    /// Only the turn the session works on uses what is in them, except for [Slot#running].
    private final List<Slot> slots = new ArrayList<>();
    private boolean closed;

    ClientMcpServers(Tuple<OfferedMcpServer> offered) {
        for (OfferedMcpServer server : offered) slots.add(new Slot(server));
    }

    /// Starts the servers that are allowed and do not run yet, stops those no longer allowed, and
    /// asks for the tools, which can differ from one prompt to the next.
    ///
    /// @param allowed the names in `client_may_provide_mcp_servers`
    Offer offer(Tuple<String> allowed) throws InterruptedException {
        Tuple<LampClientTool> described = Tuple.of(LampClientTool.class);
        Map<String, Tool> byName = new HashMap<>();
        List<String> leftOut = new ArrayList<>();
        StringBuilder instructions = new StringBuilder();
        StringBuilder notice = new StringBuilder();
        for (Slot slot : slots) {
            if (!allowed.contains(slot.server.name())) {
                stop(slot);
                if (!slot.personKnowsItIsLeftOut) leftOut.add(slot.server.shownName());
                slot.personKnowsItIsLeftOut = true;
                continue;
            }
            if (slot.givenUp) continue;
            try {
                McpProgram program = running(slot);
                for (JsonNode tool : program.tools()) {
                    String name = freeName(slot.server.name(), tool.path("name").asText(), byName);
                    described = described.add(describe(name, slot.server, tool));
                    byName.put(name, new Tool(program, tool.path("name").asText()));
                }
                // They name the tools as the server does, and the agent has them under longer names.
                if (!program.instructions().isEmpty()) instructions.append("The MCP server `").append(slot.server.shownName())
                        .append("` says this about its tools, whose names begin with `").append(prefixOf(slot.server.name())).append("` for you:\n\n")
                        .append(cut(program.instructions(), LONGEST_INSTRUCTIONS)).append("\n\n");
            } catch (IOException failed) {
                stop(slot);
                slot.givenUp = true;
                notice.append("*oillamp: the MCP server `").append(slot.server.shownName()).append("` cannot be used in this session: ")
                        .append(SafeMarkdown.of(String.valueOf(failed.getMessage()))).append("*\n\n");
            }
        }
        if (!leftOut.isEmpty()) notice.append("*oillamp: the agent works in a sandbox, without the MCP servers of this editor (`")
                .append(String.join("`, `", leftOut)).append("`). To allow one you trust, add its name to `client_may_provide_mcp_servers` ")
                .append("under `[acp]` in the lamp's `oillamp.toml`. Its tools then run on your computer, outside the sandbox.*\n\n");
        return new Offer(described, Map.copyOf(byName),
                instructions.isEmpty() ? Optional.empty() : Optional.of(instructions.toString().strip()), notice.isEmpty() ? Optional.empty() : Optional.of(notice.toString()));
    }

    private McpProgram running(Slot slot) throws IOException, InterruptedException {
        McpProgram program;
        synchronized (this) {
            if (slot.running.isPresent() && slot.running.get().isAlive()) return slot.running.get();
        }
        // It may only have closed its output, and still run.
        stop(slot);
        synchronized (this) {
            if (closed) throw new IOException("the session was closed");
            program = McpProgram.start(slot.server.program().orElseThrow(() -> new IOException("only servers that are started as a program can be used")));
            slot.running = Optional.of(program);
        }
        // Without the lock, so that closing the session ends the wait.
        boolean introduced = false;
        try {
            program.introduce();
            introduced = true;
        } finally {
            if (!introduced) stop(slot);
        }
        return program;
    }

    private void stop(Slot slot) {
        Optional<McpProgram> program;
        synchronized (this) {
            program = slot.running;
            slot.running = Optional.empty();
        }
        program.ifPresent(McpProgram::close);
    }

    private static LampClientTool describe(String name, OfferedMcpServer server, JsonNode tool) {
        String description = tool.path("description").asText();
        if (description.isBlank()) description = "The tool " + tool.path("name").asText() + " of the MCP server " + server.shownName();
        JsonNode parameters = tool.path("inputSchema");
        return new LampClientTool(name, description, parameters.isObject() ? parameters.toString() : "{\"type\":\"object\"}");
    }

    private static String freeName(String server, String tool, Map<String, Tool> taken) {
        String name = prefixOf(server) + tool.replaceAll("[^A-Za-z0-9_-]", "_");
        String free = cut(name, LONGEST_TOOL_NAME);
        for (int i = 2; taken.containsKey(free); i++) free = cut(name, LONGEST_TOOL_NAME - 1 - String.valueOf(i).length()) + "_" + i;
        return free;
    }

    private static String prefixOf(String server) { return TOOL_PREFIX + server.replaceAll("[^A-Za-z0-9_]", "_") + "__"; }

    private static String cut(String text, int longest) { return text.length() > longest ? text.substring(0, longest) : text; }

    /// Stops the servers. None is started afterwards.
    @Override public void close() {
        synchronized (this) {
            closed = true;
        }
        stopAll();
    }

    /// Stops the servers. The next [#offer] starts those allowed again.
    void stopAll() {
        for (Slot slot : slots) stop(slot);
    }
}
