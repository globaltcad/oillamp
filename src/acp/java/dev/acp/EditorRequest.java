package dev.acp;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

import dev.cli.LampConversation;
import dev.cli.LampConversationTags;

import sprouts.Tuple;

/// A request of the editor's, read and checked as far as that is possible without the lamp.
sealed interface EditorRequest {

    /// @param editorName the name the editor gives itself; `acp` when it gives none that can be a tag
    record Initialize(String editorName) implements EditorRequest {}

    record NewSession(SessionSetup setup) implements EditorRequest {}

    /// @param replay whether the editor is sent the conversation so far
    record ReopenSession(String sessionId, SessionSetup setup, boolean replay) implements EditorRequest {}

    /// @param content the parts of the prompt. [Prompt] reads them, once it is known how the session's
    ///                paths differ on the two sides
    record SendPrompt(String sessionId, JsonNode content) implements EditorRequest {}

    /// `_session/steering`: a message to join the turn in progress, or, when idle, to start a new
    /// turn or be refused according to `promptRequired`.
    ///
    /// @param content        the parts of the prompt
    /// @param promptRequired whether to answer `promptRequired` instead of starting a new turn
    ///                       when no turn is running (`_meta.steering.idleBehavior`)
    record Steer(String sessionId, JsonNode content, boolean promptRequired) implements EditorRequest {}

    /// @param cwd  only the sessions of this directory
    /// @param from how many sessions the pages before this one had
    record ListSessions(Optional<Path> cwd, int from) implements EditorRequest {}

    /// @param title one line that is not blank, no longer than a conversation's name can be
    record RenameSession(String sessionId, String title) implements EditorRequest {}

    record DeleteSession(String sessionId) implements EditorRequest {}

    record CloseSession(String sessionId) implements EditorRequest {}

    /// What a session is begun or reopened with.
    ///
    /// @param cwd            the directory the editor has open: absolute, without `.` and `..`
    /// @param mcpServers     the MCP servers it wants the agent to use
    record SessionSetup(Path cwd, Tuple<OfferedMcpServer> mcpServers) {

        private static SessionSetup of(JsonNode params) throws Refused {
            if (!params.path("cwd").isTextual()) throw Refused.params("`cwd` must be a path, as text");
            if (!params.path("additionalDirectories").isEmpty())
                throw Refused.params("this agent sees one directory, the lamp's workspace, and no additional ones");
            Tuple<OfferedMcpServer> servers = Tuple.of(OfferedMcpServer.class);
            for (JsonNode server : params.path("mcpServers")) servers = servers.add(OfferedMcpServer.of(server));
            return new SessionSetup(directory(params.path("cwd").textValue()), servers);
        }
    }

    /// @throws Refused when this server has no such method, or `params` is not what it takes
    static EditorRequest of(String method, JsonNode params) throws Refused {
        return switch (method) {
            case "initialize" -> new Initialize(editorName(params));
            case "session/new" -> new NewSession(SessionSetup.of(params));
            case "session/load" -> new ReopenSession(sessionId(params), SessionSetup.of(params), true);
            case "session/resume" -> new ReopenSession(sessionId(params), SessionSetup.of(params), false);
            case "session/prompt" -> new SendPrompt(sessionId(params), params.path("prompt"));
            case "_session/steering" -> new Steer(sessionId(params), params.path("prompt"),
                    params.path("_meta").path("steering").path("idleBehavior").asText("").equals("promptRequired"));
            case "session/list" -> new ListSessions(
                    params.path("cwd").isTextual() ? Optional.of(directory(params.path("cwd").textValue())) : Optional.empty(), cursor(params));
            case "session/set_title" -> new RenameSession(sessionId(params), title(params));
            case "session/delete" -> new DeleteSession(sessionId(params));
            case "session/close" -> new CloseSession(sessionId(params));
            default -> throw new Refused(Refused.METHOD_NOT_FOUND, "this agent has no method `" + method + "`");
        };
    }

    private static String editorName(JsonNode params) {
        String name = params.path("clientInfo").path("name").asText();
        boolean canBeATag = !name.isBlank() && name.length() <= LampConversationTags.LONGEST_VALUE && name.chars().noneMatch(Character::isISOControl);
        return canBeATag ? name : "acp";
    }

    private static String sessionId(JsonNode params) throws Refused {
        if (!params.path("sessionId").isTextual()) throw Refused.params("`sessionId` must be text");
        return params.path("sessionId").textValue();
    }

    private static Path directory(String cwd) throws Refused {
        try {
            Path directory = Path.of(cwd);
            if (!directory.isAbsolute()) throw Refused.params("`cwd` must be an absolute path, not " + cwd);
            return directory.normalize();
        } catch (InvalidPathException notAPath) {
            throw Refused.params("`cwd` is not a path");
        }
    }

    private static int cursor(JsonNode params) throws Refused {
        if (!params.path("cursor").isTextual()) return 0;
        try {
            int from = Integer.parseInt(params.path("cursor").textValue());
            if (from >= 0) return from;
        } catch (NumberFormatException notANumber) {
            // Refused below, as a negative one is.
        }
        throw Refused.params("not a cursor `session/list` gave");
    }

    private static String title(JsonNode params) throws Refused {
        if (!params.path("title").isTextual()) throw Refused.params("`title` must be text");
        String title = params.path("title").textValue().replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        if (title.isEmpty()) throw Refused.params("a title cannot be blank");
        return title.length() > LampConversation.LONGEST_NAME ? title.substring(0, LampConversation.LONGEST_NAME).strip() : title;
    }
}
