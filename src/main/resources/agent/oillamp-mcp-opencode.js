// The lamp's MCP servers for opencode.
//
// oillamp writes this file into the agent's home, as ~/.config/opencode/plugins/oillamp-mcp.js,
// at the start of every session while the lamp's oillamp.toml lists [[network.mcp]] servers, and
// removes it when it lists none. opencode loads every plugin in that directory.
//
// It adds each server at oillamp's MCP relay inside the sandbox, http://127.0.0.1:3130/<name>.
// oillamp, on the host, sends each request on to the server's real address, with the server's
// token when it has one, so neither address nor token is needed here, and opencode does not try
// to sign in (oauth: false).
//
// It adds a server only where opencode's own configuration has none of that name. So a server
// the user or the agent set up in an opencode.json, under the same name, stays as they wrote it,
// and this file changes nothing else in opencode's configuration.

// The servers, filled in by oillamp as it writes the file.
const SERVERS = /* servers */[];

export default {
    id: "oillamp-mcp",
    async setup(ctx) {
        await ctx.mcp.transform((editor) => {
            for (const server of SERVERS)
                if (editor.get(server.name) === undefined)
                    editor.set(server.name, { type: "remote", url: server.url, oauth: false });
        });
    },
};
