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
//   /oillamp-recover <json>
//
// Continues a run after a request to the model failed, without adding a message of the person's: the
// JSON holds `text`, which is given to the model as a hidden custom message, `oillamp-recovery`, that
// starts a turn. The run's ids, context and client tools go on as they were, so the session does not
// begin the run again. It says `oillamp: recovering`, or `oillamp: could not recover: <why>`.
//
//   /oillamp-message-id <id or ->
//
// The id the next message sent to join the run in progress (pi's `steer` and `follow_up`) is saved
// under, as `oillampId`; `-` keeps the id the run's count gives it. Kept until the next
// `/oillamp-begin`.
//
//   /oillamp-continue <json>
//
// Goes on with the run that just settled, with a message to the agent, `text` and `images`, which
// came as pi settled and so was never taken in. The run's ids, context and client tools go on as
// they were, as with `/oillamp-recover`. It says `oillamp: continuing`, or
// `oillamp: could not continue: <why>`.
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
// - `tags`: the tags a client gave a new conversation, an object of texts, saved as a custom entry
//   `oillamp-tags`, once.
// - `context`: what the agent is to know during this run only, given to the model in the system
//   prompt, and saved nowhere.
// - `clientTools`: tools the client carries out, offered for this run only. A call of one asks
//   for input titled `oillamp-client-tool:{"toolCallId":…,"toolName":…}`; the session answers
//   with `{"text":…,"failed":…}`, once a client did, and with no value when the run stops. They
//   run one after another, never at once, so that the session waits for one call at a time.
// - `questionText` and `questionFiles`, for a question with files: its text as the person wrote it,
//   and the files, as a list of `{"id", "mediaType"}`. They are saved with the question as
//   `oillampText` and `oillampFiles`. What pi is given, and saves as the question's content, also lists
//   the files for the model, and pi adds what it has to say about pictures.
// - `acceptsFiles`: whether the client can take files from the agent. The agent then has the tool
//   `send_file` during this run.
//
// What `/oillamp-begin` prepares lasts until pi has settled: also through the turns pi adds after
// the agent ended, such as when it tries a failed request to the model again.
//
// It says `oillamp: began`, or `oillamp: could not begin: <why>`.
//
// The agent changes the shared state with the tool `replace_shared_state`, which saves an
// `oillamp-state` entry; the model sees the state as it is in the system prompt of each run.
//
// The agent puts a file into the conversation with the tool `send_file`, which copies it to
// `~/.oillamp/files/<hash>/<name>`, where the files of questions are too. The session and the
// conversation take the file from the result's details, `oillampFile`, which is saved with the result's
// message as `oillampFiles`. This has nothing to do with `lamp show`, with which the agent asks the
// person to look at its desktop.
//
// When an assistant message ends with an error that says the request had too many images and names
// the model's maximum, the extension remembers that maximum for the message's provider and model.
// Before a later request to that model, the `context` hook keeps the newest images within the limit
// and replaces each older image block with a short text note. A model that has never refused an
// image keeps all its images.

import { createHash, randomUUID } from "node:crypto";
import { constants } from "node:fs";
import { chmod, mkdir, open, rename, rm, writeFile } from "node:fs/promises";
import { homedir } from "node:os";
import { basename, isAbsolute, join, resolve } from "node:path";
import { Type } from "typebox";

const STATE = "oillamp-state";
const KEY = "oillamp-key";
const TAGS = "oillamp-tags";
const CLIENT_TOOL = "oillamp-client-tool:";
const RECOVERY = "oillamp-recovery";
const ROLES = new Set(["user", "assistant", "toolResult"]);
const SEND_FILE = "send_file";
const LARGEST_FILE = 64 * 1024 * 1024;
const imageLimit = (text) => {
    if (typeof text !== "string") return null;
    const limitOf = (digits) => {
        const limit = Number(digits);
        return Number.isInteger(limit) && limit >= 0 ? limit : null;
    };
    const named = text.match(/\b(?:maximum|max|limit)\b[^.\n]{0,40}?\b(\d+)\s+images?\b/i)
        || text.match(/\b(?:maximum|max|limit)(?:\s+number)?(?:\s+of)?\s+images?\s*(?:is|of|=|:)?\s*(\d+)\b/i)
        || text.match(/\b(?:at most|up to)\s+(\d+)\s+images?\b/i);
    if (named) return limitOf(named[1]);
    if (!/\b(?:too many|exceeds?|exceeded|exceeding|more than|over)\b/i.test(text) || !/\b\d+\s+images?\b/i.test(text))
        return null;
    const stated = text.match(/\b(?:maximum|max|limit)(?:\s+(?:of|is))?\s*(?:is\s+)?(\d+)\b/i);
    return stated ? limitOf(stated[1]) : null;
};
const MEDIA_TYPES = {
    png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif", webp: "image/webp", svg: "image/svg+xml",
    pdf: "application/pdf", txt: "text/plain", log: "text/plain", md: "text/markdown", csv: "text/csv", html: "text/html",
    json: "application/json", xml: "application/xml", zip: "application/zip",
    mp3: "audio/mpeg", wav: "audio/wav", ogg: "audio/ogg", m4a: "audio/mp4",
    mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime",
    docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
};

// A plain file name, by the rules of oillamp's `InternalFileNameUtil`, which refuses any other.
function safeName(name) {
    const last = name.slice(Math.max(name.lastIndexOf("/"), name.lastIndexOf("\\")) + 1)
        .replace(/[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/gu, "").trim();
    const dot = last.lastIndexOf(".");
    const extension = dot > 0 && last.length - dot <= 20 ? last.slice(dot) : "";
    let stem = [...last.slice(0, last.length - extension.length)];
    const room = 200 - Buffer.byteLength(extension);
    while (Buffer.byteLength(stem.join("")) > room) stem = [...stem.slice(0, -1).join("").trim()];
    const safe = stem.join("") + extension;
    return safe === "" || safe === "." || safe === ".." ? "file" : safe;
}

// Reads the file once it is known to be a plain one of a size that can be sent, through one open handle.
async function contentOf(path, given) {
    let file;
    try {
        // Not blocking, as opening a named pipe would otherwise wait for someone to write into it.
        file = await open(path, constants.O_RDONLY | constants.O_NONBLOCK);
    } catch (failed) {
        if (failed.code === "ENOENT" || failed.code === "ENOTDIR") throw new Error("There is no file " + given + ".");
        throw new Error("The file " + given + " cannot be read: " + failed.message);
    }
    try {
        const found = await file.stat();
        if (found.isDirectory()) throw new Error(given + " is a directory. Send a file, such as a zip archive of it.");
        if (!found.isFile()) throw new Error(given + " is not a plain file.");
        if (found.size > LARGEST_FILE) throw new Error(given + " is too large to send: it has " + found.size + " bytes, and 64 MiB is the most.");
        return await file.readFile();
    } finally {
        await file.close();
    }
}

async function sendFile(params, cwd) {
    const given = params.path;
    const path = given === "~" || given.startsWith("~/") ? join(homedir(), given.slice(1)) : isAbsolute(given) ? given : resolve(cwd, given);
    const content = await contentOf(path, given);
    const name = safeName(basename(path));
    const hash = createHash("sha256").update(content).digest("hex").slice(0, 32);
    const folder = join(homedir(), ".oillamp", "files", hash);
    await mkdir(folder, { recursive: true });
    const temporary = join(folder, ".oillamp-" + randomUUID() + ".tmp");
    try {
        await writeFile(temporary, content, { flag: "wx" });
        await chmod(temporary, 0o444);
        await rename(temporary, join(folder, name));
    } finally {
        await rm(temporary, { force: true });
    }
    const ending = name.slice(name.lastIndexOf(".") + 1).toLowerCase();
    const mediaType = Object.hasOwn(MEDIA_TYPES, ending) ? MEDIA_TYPES[ending] : "application/octet-stream";
    const title = typeof params.title === "string" && params.title.trim() !== "" ? " (" + params.title.trim() + ")" : "";
    return {
        content: [{ type: "text", text: "A copy of " + name + title + " is in the conversation now, where the person can open and save it." }],
        details: { oillampFile: { id: hash + "/" + name, mediaType } },
    };
}

export default function (pi) {
    // The run the session began: its ids, its context and its client tools. Gone when it ends.
    let run = null;
    // The client tools registered so far, by name, and those of the run, which are active.
    const registered = new Set();
    let offered = [];
    // The run and its client tools as pi settled, which a recovery from a failed request goes on with.
    let settled = null;
    // Image limits learned from a model's own error, by provider and model.
    const imageLimits = new Map();
    const limitKey = (provider, model) => provider + "\u0000" + model;

    const stateHere = (ctx) => {
        let state;
        for (const entry of ctx.sessionManager.getBranch())
            if (entry.type === "custom" && entry.customType === STATE && typeof entry.data?.state === "string") state = entry.data.state;
        return state;
    };

    const failure = (failed) => (failed && failed.message ? failed.message : String(failed));

    // The ids the messages sent to join a run are to be saved under, in the order they are sent;
    // null keeps the generated id for that message. Kept until the next run begins, so that a
    // message pi settled before taking in, which `/oillamp-continue` gives it then, keeps its id.
    const nextUserIds = [];

    pi.registerCommand("oillamp-message-id", {
        description: "Give the next steering message the client's id (used by oillamp)",
        handler: async (args) => {
            const id = args.trim();
            if (id === "-") nextUserIds.push(null);
            else if (id !== "") nextUserIds.push(id);
        },
    });

    pi.registerCommand("oillamp-continue", {
        description: "Continue a run with a message to the agent that came as it settled (used by oillamp)",
        handler: async (args, ctx) => {
            try {
                await ctx.waitForIdle();
                const given = JSON.parse(args);
                if (typeof given.text !== "string") throw new Error("no message to continue with");
                if (!settled) throw new Error("no run to continue");
                run = settled.run;
                offered = settled.offered;
                pi.setActiveTools([...new Set([...pi.getActiveTools(), ...offered])]);
                const images = Array.isArray(given.images) ? given.images : [];
                ctx.ui.notify("oillamp: continuing", "info");
                pi.sendUserMessage(images.length === 0 ? given.text : [{ type: "text", text: given.text }, ...images]);
            } catch (failed) {
                ctx.ui.notify("oillamp: could not continue: " + failure(failed), "error");
            }
        },
    });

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
                if (begin.acceptsFiles === true && tools.some((tool) => tool.name === SEND_FILE))
                    throw new Error("the agent has a tool called " + SEND_FILE + " already");
                for (const tool of tools)
                    if (theirs.has(tool.name) && !registered.has(tool.name))
                        throw new Error("the agent has a tool called " + tool.name + " already");
                if (typeof begin.key === "string"
                        && !ctx.sessionManager.getEntries().some((entry) => entry.type === "custom" && entry.customType === KEY))
                    pi.appendEntry(KEY, { key: begin.key });
                if (begin.tags !== null && typeof begin.tags === "object"
                        && !ctx.sessionManager.getEntries().some((entry) => entry.type === "custom" && entry.customType === TAGS))
                    pi.appendEntry(TAGS, { tags: begin.tags });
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
                if (begin.acceptsFiles === true) {
                    // Registered for each such run, as a client's tool may have had the name in between.
                    pi.registerTool({
                        name: SEND_FILE,
                        label: "Send a file",
                        description: "Put a copy of a file into this conversation, where the person can open and save it. "
                            + "Use it to give the person a file you made or found, such as a report, a picture or an archive. "
                            + "It does not open anything on your desktop, as `lamp show` does. To send a picture of your screen, "
                            + "send a screenshot from `lamp screenshot`.",
                        promptSnippet: "Put a copy of a file into this conversation, for the person to open and save",
                        parameters: Type.Object({
                            path: Type.String({ description: "the file, such as ~/workspace/report.pdf; a relative path starts at the working directory" }),
                            title: Type.Optional(Type.String({ description: "what the file is, in a few words" })),
                        }),
                        async execute(toolCallId, params, signal, onUpdate, toolCtx) { return sendFile(params, toolCtx.cwd); },
                    });
                    registered.add(SEND_FILE);
                }
                const active = pi.getActiveTools().filter((name) => !registered.has(name));
                offered = tools.map((tool) => tool.name);
                if (begin.acceptsFiles === true) offered.push(SEND_FILE);
                pi.setActiveTools([...new Set([...active, ...offered])]);
                nextUserIds.length = 0;
                run = {
                    prefix: String(begin.prefix),
                    questionId: typeof begin.questionId === "string" ? begin.questionId : null,
                    count: 0,
                    current: null,
                    isQuestion: false,
                    question: Array.isArray(begin.questionFiles)
                        ? { oillampText: String(begin.questionText ?? ""), oillampFiles: begin.questionFiles } : {},
                    sends: begin.acceptsFiles === true,
                    context: Array.isArray(begin.context) ? begin.context : [],
                };
                ctx.ui.notify("oillamp: began", "info");
            } catch (failed) {
                ctx.ui.notify("oillamp: could not begin: " + failure(failed), "error");
            }
        },
    });

    pi.registerCommand("oillamp-recover", {
        description: "Continue a run after a failed request to the model (used by oillamp)",
        handler: async (args, ctx) => {
            try {
                await ctx.waitForIdle();
                const text = JSON.parse(args).text;
                if (typeof text !== "string" || text.trim() === "") throw new Error("no text to recover with");
                if (settled) {
                    run = settled.run;
                    offered = settled.offered;
                    pi.setActiveTools([...new Set([...pi.getActiveTools(), ...offered])]);
                }
                ctx.ui.notify("oillamp: recovering", "info");
                pi.sendMessage({ customType: RECOVERY, content: text, display: false }, { triggerTurn: true });
            } catch (failed) {
                ctx.ui.notify("oillamp: could not recover: " + failure(failed), "error");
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
        run.isQuestion = run.count === 1 && event.message.role === "user";
        if (!run.isQuestion && event.message.role === "user") {
            const given = nextUserIds.shift();
            run.current = given ?? run.prefix + "-" + run.count;
        } else {
            run.current = run.isQuestion && run.questionId ? run.questionId : run.prefix + "-" + run.count;
        }
    });

    pi.on("message_end", async (event) => {
        const message = event.message;
        if (message?.role === "assistant" && message.stopReason === "error") {
            const limit = imageLimit(message.errorMessage);
            if (limit !== null && typeof message.provider === "string" && typeof message.model === "string")
                imageLimits.set(limitKey(message.provider, message.model), limit);
        }
        if (!run || !run.current || !ROLES.has(message?.role)) return;
        const sent = run.sends && message.role === "toolResult" && message.toolName === SEND_FILE && !message.isError
            ? message.details?.oillampFile : undefined;
        return { message: { ...message, oillampId: run.current, ...(run.isQuestion ? run.question : {}), ...(sent ? { oillampFiles: [sent] } : {}) } };
    });

    pi.on("context", async (event, ctx) => {
        const provider = ctx.model?.provider;
        const model = ctx.model?.id;
        if (typeof provider !== "string" || typeof model !== "string") return;
        const limit = imageLimits.get(limitKey(provider, model));
        if (limit === undefined) return;
        const messages = event.messages;
        const total = messages.reduce((count, message) => count
            + (Array.isArray(message.content) ? message.content.filter((block) => block.type === "image").length : 0), 0);
        if (total <= limit) return;
        let seen = 0;
        const oldest = total - limit;
        const pruned = messages.map((message) => {
            if (!Array.isArray(message.content) || !message.content.some((block) => block.type === "image")) return message;
            const content = message.content.map((block) => {
                if (block.type !== "image") return block;
                if (seen++ < oldest)
                    return { type: "text", text: "An earlier image was left out because this model accepts at most " + limit + " images per request." };
                return block;
            });
            return { ...message, content };
        });
        return { messages: pruned };
    });

    pi.on("agent_settled", async () => {
        settled = run ? { run, offered: [...offered] } : null;
        if (offered.length > 0) pi.setActiveTools(pi.getActiveTools().filter((name) => !offered.includes(name)));
        offered = [];
        run = null;
    });
}
