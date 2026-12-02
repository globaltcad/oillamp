package dev.oillamp;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;

import sprouts.Tuple;

/// One `[[network.mcp]]` entry: an MCP server on the network that the agent's harnesses use,
/// reached through oillamp.
///
/// MCP, the Model Context Protocol, is how a harness such as pi or opencode finds tools it does
/// not have built in. A server that speaks it over HTTP ("Streamable HTTP") is a URL that takes
/// one JSON-RPC message per `POST`.
///
/// The sandbox does not connect to the server itself. Inside it, every server is a plain HTTP
/// address on the sandbox's loopback, under oillamp's MCP relay: `http://127.0.0.1:3130/<name>`
/// ([#inSandboxUrl()]). oillamp, on the host, sends each request on to [#url], over TLS when it is `https`, with the server's own host name, and
/// with the bearer token from [#bearerTokenEnv] when one is named. The token never enters the
/// sandbox, as the model key does not. Like a forward, the server is reached without the
/// network rules: the user named it, and a company's server usually has an internal address
/// that the shipped rules refuse.
///
/// What makes an entry wrong is said here once, by [#nameProblem], [#urlProblem] and
/// [#tokenEnvProblem], for the loader, for `oillamp mcp` and for the constructor alike.
///
/// @param name           what the harnesses call the server, and the start of its tools' names
/// @param url            where the server takes its requests, `http://` or `https://`
/// @param bearerTokenEnv the host environment variable that holds the token oillamp sends as
///                       `Authorization: Bearer <token>`; empty for a server without one
/// @param description    what the server offers, in a sentence, for the agent; may be empty
record McpServer(String name, URI url, String bearerTokenEnv, String description) {

    /// The longest name. The name is in a socket path, which the kernel limits to 107 bytes.
    public static final int LONGEST_NAME = 32;
    /// The longest description; it goes into the agent's guide and the harnesses' prompts.
    public static final int LONGEST_DESCRIPTION = 300;
    /// The name of oillamp's own MCP server, the host tools, which no entry may take.
    public static final String RESERVED_NAME = "oillamp";
    /// The port inside the sandbox where oillamp's MCP relay takes the harnesses' requests, for
    /// every server, each under its own name.
    public static final int RELAY_PORT = 3130;

    public McpServer {
        Optional<String> wrong = nameProblem(name).or(() -> urlProblem(url.toString()))
                .or(() -> tokenEnvProblem(bearerTokenEnv)).or(() -> descriptionProblem(description));
        if (wrong.isPresent()) throw new IllegalArgumentException("MCP server " + name + ": " + wrong.get());
    }

    /// The server's address as the harnesses inside the sandbox use it, such as
    /// `http://127.0.0.1:3130/my-knowledge-mcp`.
    public String inSandboxUrl() { return "http://127.0.0.1:" + RELAY_PORT + "/" + name; }

    /// Whether oillamp sends a bearer token with each request.
    public boolean hasToken() { return !bearerTokenEnv.isEmpty(); }

    /// Why `name` cannot name an MCP server, or empty if it can.
    static Optional<String> nameProblem(String name) {
        if (!name.matches("[a-z0-9][a-z0-9-]*") || name.length() > LONGEST_NAME)
            return Optional.of("expected a name of up to " + LONGEST_NAME
                    + " lowercase letters, digits and dashes, starting with a letter or digit");
        if (name.equals(RESERVED_NAME))
            return Optional.of("\"" + RESERVED_NAME + "\" is the name of oillamp's own MCP server, the host tools");
        return Optional.empty();
    }

    /// Why `text` cannot be an MCP server's address, or empty if it can: an absolute `http` or
    /// `https` URL with a host, and nothing in it that a request line could not carry.
    static Optional<String> urlProblem(String text) {
        String expected = "expected an http:// or https:// address, such as \"https://mcp.corp.example.com/mcp\"";
        URI url;
        try {
            url = new URI(text);
        } catch (URISyntaxException e) {
            return Optional.of(expected);
        }
        String scheme = Optional.ofNullable(url.getScheme()).orElse("").toLowerCase(Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || url.getHost() == null || url.getHost().isBlank())
            return Optional.of(expected);
        if (url.getRawUserInfo() != null)
            return Optional.of("a user name or password in the address would reach the sandbox; "
                    + "name the variable that holds a token in bearer_token_env instead");
        if (url.getRawFragment() != null)
            return Optional.of("an address with a fragment, the part after #, is not something a server takes");
        return Optional.empty();
    }

    /// Why `name` cannot name the variable that holds the token, or empty if it can. Empty means
    /// no token at all.
    static Optional<String> tokenEnvProblem(String name) {
        return name.isEmpty() || name.matches("[A-Za-z_][A-Za-z0-9_]*") ? Optional.empty()
                : Optional.of("expected the name of an environment variable, such as \"GTS_KNOWLEDGE_TOKEN\", "
                        + "or \"\" for a server without a token");
    }

    /// Why `text` cannot describe an MCP server, or empty if it can: one line, not too long.
    static Optional<String> descriptionProblem(String text) {
        if (text.length() > LONGEST_DESCRIPTION)
            return Optional.of("expected a description of at most " + LONGEST_DESCRIPTION + " characters");
        if (text.chars().anyMatch(c -> c < 0x20 || c == 0x7F))
            return Optional.of("expected a description on one line, without control characters");
        return Optional.empty();
    }

    /// Why `candidate` cannot be listed beside `before`, or empty if it can: each name once.
    static Optional<String> clash(McpServer candidate, Tuple<McpServer> before) {
        for (McpServer other : before)
            if (other.name().equals(candidate.name()))
                return Optional.of("MCP server names must be unique — \"" + candidate.name() + "\" is listed twice");
        return Optional.empty();
    }
}
