/// The ACP server (`docs/ACP.md`): lets an editor that speaks the Agent Client Protocol talk to the
/// agent of a running lamp. [dev.acp.AcpServer] is the way in.
///
/// - [dev.acp.Wire] reads and writes JSON-RPC messages, and [dev.acp.Requests] answers them
/// - [dev.acp.PathMapping], [dev.acp.Prompt], [dev.acp.Translation], [dev.acp.SafeMarkdown] and
///   [dev.acp.ToolCallView] are
///   pure: they turn what the editor says into what the agent is told, and back
/// - [dev.acp.ClientMcpServers], [dev.acp.McpProgram] and [dev.acp.McpCalls] let the agent use those of
///   the client's MCP servers that `oillamp.toml` names
/// - [dev.acp.RunningLamp], [dev.acp.Turn] and [dev.acp.Permissions] hold what goes on
package dev.acp;
