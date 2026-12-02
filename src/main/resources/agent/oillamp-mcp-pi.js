// The lamp's MCP servers for pi.
//
// oillamp writes this file into the agent's home, as ~/.pi/agent/extensions/oillamp-mcp.js, at
// the start of every session while the lamp's oillamp.toml lists [[network.mcp]] servers, and
// removes it when it lists none. pi loads every extension in that directory.
//
// It only tells pi where the servers are: each at oillamp's MCP relay inside the sandbox,
// http://127.0.0.1:3130/<name>. oillamp, on the host, sends each request on to the server's real
// address, with the server's token when it has one, so neither address nor token is needed here.
//
// A server the user or the agent configured in pi's own mcp.json under the same name takes
// precedence over the one registered here: pi says so in its documentation, and /mcp shows it.

// The servers, filled in by oillamp as it writes the file.
const SERVERS = /* servers */[];

export default function (pi) {
    for (const server of SERVERS) {
        pi.registerMcpServer(server.name, {
            type: "http",
            url: server.url,
            ...(server.description ? { description: server.description } : {}),
        });
    }
}
