// What oillamp needs of pi's conversations that pi's RPC mode cannot do by itself.
//
// oillamp writes this file into the agent's home, as
// ~/.pi/agent/extensions/oillamp-conversations.js, at the start of every session. The session sends
// its commands as prompts, while pi is idle, and each says with a notification when it is done.
//
//   /oillamp-goto <message id>
//
// Continues the conversation from any message in it, found by the id oillamp gave it (`oillampId`),
// or else by its entry's id: pi's RPC mode can open a conversation (switch_session), but only an
// extension's command may move within one. Moving to a message to the agent leaves pi just before
// it, so the message sent next is sent instead of it. Moving to any other message, such as one of
// the agent's, continues after it. It says `oillamp: moved`, or `oillamp: could not move: <why>`.
//
//   /oillamp-begin <json>
//
// Prepares the next prompt, the one the session sends right after. The JSON holds:
//
// - `prefix`, and `questionId` if the client chose one: the ids of the run's messages. Each message
//   pi starts gets the next id, `<prefix>-<n>` from 1 on, except the question, the first one, which
//   gets `questionId` when there is one. The session counts the same way from pi's events, so that
//   the ids it reports while a message is written are the ids saved with it, as `oillampId`.
// - `state`: the conversation's shared state, as JSON text, from this question on. It is saved as a
//   custom entry `oillamp-state` when it differs from the state the conversation has here.
// - `key`: the key a client gave a new conversation, saved as a custom entry `oillamp-key`.
// - `context`: what the agent is to know during this run only, given to the model in the system
//   prompt, and saved nowhere.
// - `clientTools`: tools the client carries out, offered for this run only. A call of one asks
//   for input titled `oillamp-client-tool:{"toolCallId":…,"toolName":…}`; the session answers
//   with `{"text":…,"failed":…}`, once a client did, and with no value when the run stops. They
//   run one after another, never at once, so that the session waits for one call at a time.
//
// What `/oillamp-begin` prepares lasts until pi has settled: also through the turns pi adds after
// the agent ended, such as when it tries a failed request to the model again.
//
// It says `oillamp: began`, or `oillamp: could not begin: <why>`.
//
// The agent changes the shared state with the tool `replace_shared_state`, which saves an
// `oillamp-state` entry; the model sees the state as it is in the system prompt of each run.

import { Type } from "typebox";

const STATE = "oillamp-state";
const KEY = "oillamp-key";
const CLIENT_TOOL = "oillamp-client-tool:";
const ROLES = new Set(["user", "assistant", "toolResult"]);

export default function (pi) {
    // The run the session began: its ids, its context and its client tools. Gone when it ends.
    let run = null;
    // The client tools registered so far, by name, and those of the run, which are active.
    const registered = new Set();
    let offered = [];

    const stateHere = (ctx) => {
        let state;
        for (const entry of ctx.sessionManager.getBranch())
            if (entry.type === "custom" && entry.customType === STATE && typeof entry.data?.state === "string") state = entry.data.state;
        return state;
    };

    const failure = (failed) => (failed && failed.message ? failed.message : String(failed));

    pi.registerCommand("oillamp-goto", {
        description: "Continue the conversation from an earlier entry (used by oillamp)",
        handler: async (args, ctx) => {
            const id = args.trim();
            try {
                await ctx.waitForIdle();
                const found = ctx.sessionManager.getEntries().find((entry) => entry.type === "message"
                    && (entry.message?.oillampId ?? entry.id) === id);
                if (!found) throw new Error("no message " + id);
                const result = await ctx.navigateTree(found.id, { summarize: false });
                if (result.cancelled) ctx.ui.notify("oillamp: could not move: an extension said no", "error");
                else ctx.ui.notify("oillamp: moved", "info");
            } catch (failed) {
                ctx.ui.notify("oillamp: could not move: " + failure(failed), "error");
            }
        },
    });

    pi.registerCommand("oillamp-begin", {
        description: "Prepare the next prompt (used by oillamp)",
        handler: async (args, ctx) => {
            try {
                await ctx.waitForIdle();
                const begin = JSON.parse(args);
                const tools = Array.isArray(begin.clientTools) ? begin.clientTools : [];
                const theirs = new Set(pi.getAllTools().map((tool) => tool.name ?? tool));
                for (const tool of tools)
                    if (theirs.has(tool.name) && !registered.has(tool.name))
                        throw new Error("the agent has a tool called " + tool.name + " already");
                if (typeof begin.key === "string"
                        && !ctx.sessionManager.getEntries().some((entry) => entry.type === "custom" && entry.customType === KEY))
                    pi.appendEntry(KEY, { key: begin.key });
                if (typeof begin.state === "string" && stateHere(ctx) !== begin.state) pi.appendEntry(STATE, { state: begin.state });
                for (const tool of tools) {
                    pi.registerTool({
                        name: tool.name,
                        label: tool.name,
                        description: tool.description,
                        parameters: Type.Unsafe(tool.parameters ?? { type: "object" }),
                        executionMode: "sequential",
                        async execute(toolCallId, params, signal, onUpdate, toolCtx) {
                            const value = await toolCtx.ui.input(CLIENT_TOOL + JSON.stringify({ toolCallId, toolName: tool.name }), "");
                            if (value === undefined || value === null) throw new Error("the run was stopped before the client answered");
                            const answer = JSON.parse(value);
                            if (answer.failed) throw new Error(String(answer.text ?? ""));
                            return { content: [{ type: "text", text: String(answer.text ?? "") }], details: {} };
                        },
                    });
                    registered.add(tool.name);
                }
                const active = pi.getActiveTools().filter((name) => !registered.has(name));
                offered = tools.map((tool) => tool.name);
                pi.setActiveTools([...new Set([...active, ...offered])]);
                run = {
                    prefix: String(begin.prefix),
                    questionId: typeof begin.questionId === "string" ? begin.questionId : null,
                    count: 0,
                    current: null,
                    context: Array.isArray(begin.context) ? begin.context : [],
                };
                ctx.ui.notify("oillamp: began", "info");
            } catch (failed) {
                ctx.ui.notify("oillamp: could not begin: " + failure(failed), "error");
            }
        },
    });

    pi.registerTool({
        name: "replace_shared_state",
        label: "Shared state",
        description: "Replace the JSON document this conversation shares with the person's application, "
            + "such as a plan you both edit. Give the whole new document as JSON text.",
        promptSnippet: "Replace the conversation's shared JSON state",
        promptGuidelines: ["Use replace_shared_state to change the shared state shown in the system prompt, rather than describing the change in your answer."],
        parameters: Type.Object({ state: Type.String({ description: "the whole new state, as JSON text" }) }),
        async execute(toolCallId, params) {
            JSON.parse(params.state);
            pi.appendEntry(STATE, { state: params.state });
            return { content: [{ type: "text", text: "The shared state is replaced." }], details: { state: params.state } };
        },
    });

    pi.on("before_agent_start", async (event, ctx) => {
        const sections = event.systemPromptOptions?.sections;
        if (!sections) return;
        const state = stateHere(ctx);
        if (state === undefined) delete sections["shared-state"];
        else sections["shared-state"] = "The JSON document this conversation shares with the person's application:\n" + state;
        const context = run ? run.context : [];
        if (context.length === 0) delete sections["oillamp-context"];
        else sections["oillamp-context"] = context.map((one) => one.description + ": " + one.value).join("\n");
    });

    pi.on("message_start", async (event) => {
        if (!run || !ROLES.has(event.message?.role)) return;
        run.count++;
        run.current = run.count === 1 && event.message.role === "user" && run.questionId ? run.questionId : run.prefix + "-" + run.count;
    });

    pi.on("message_end", async (event) => {
        if (!run || !run.current || !ROLES.has(event.message?.role)) return;
        return { message: { ...event.message, oillampId: run.current } };
    });

    pi.on("agent_settled", async () => {
        if (offered.length > 0) pi.setActiveTools(pi.getActiveTools().filter((name) => !offered.includes(name)));
        offered = [];
        run = null;
    });
}
