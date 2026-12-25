about 'Access: MCP servers', 'The tool servers a genie can use.'

scenario('No servers')    { access('mcp') }
scenario('One server')    { access('mcp'); mcpServers(1) }
scenario('Four servers')  { access('mcp'); mcpServers(4) }
