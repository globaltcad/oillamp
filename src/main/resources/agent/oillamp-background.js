// oillamp's background task tools for pi.
//
// oillamp writes this file into the agent's home, as ~/.pi/agent/extensions/oillamp-background.js,
// at the start of every session. pi loads every extension in that directory.
//
// The tools keep no state and start nothing themselves. Each one sends one request to the session
// on the host, through the socket below, and shows the agent what the host answered. The session
// runs the tasks in this sandbox, keeps their output in ~/.genie/tasks/<id>.log, and tells the agent
// when one ends, in the conversation it was started in. The protocol is one JSON object per line,
// one request per connection.

import { Type } from "@earendil-works/pi-ai";
import net from "node:net";

const SOCKET = "/oillamp/sockets/host/background.sock";

function ask(request, signal) {
    return new Promise((resolve, reject) => {
        const socket = net.createConnection(SOCKET);
        let answer = "";
        socket.setEncoding("utf8");
        socket.setTimeout(20000, () => socket.destroy(new Error("the session did not answer in time")));
        socket.on("connect", () => socket.end(JSON.stringify(request) + "\n"));
        socket.on("data", (chunk) => { answer += chunk; });
        socket.on("end", () => {
            try {
                resolve(JSON.parse(answer.split("\n")[0]));
            } catch {
                reject(new Error("the session answered with something that is not JSON"));
            }
        });
        socket.on("error", (error) => reject(new Error(
            error.code === "ENOENT" || error.code === "ECONNREFUSED"
                ? "oillamp's background tasks cannot be reached: the session is ending"
                : error.message)));
        if (signal) signal.addEventListener("abort", () => socket.destroy(new Error("stopped")));
    });
}

async function call(request, signal) {
    const reply = await ask(request, signal);
    if (!reply.ok) throw new Error(reply.error || "the session said no, without saying why");
    return { content: [{ type: "text", text: reply.text || "Done." }], details: undefined };
}

export default function (pi) {
    // A subagent gets no background tasks.
    if (process.env.OILLAMP_SUBAGENT) return;

    pi.registerTool({
        name: "background_start",
        label: "Start a background task",
        description:
            "Start a command that runs in the background, detached from this turn, and return at once with its id. " +
            "Use this for long-running commands, servers, builds, tests and GUI applications: you can finish your turn " +
            "and chat with the user while it runs, and oillamp tells you in this conversation when it ends. " +
            "Tasks last until the session ends. Read the output with background_output, stop a task with background_stop, " +
            "list tasks with background_list.",
        parameters: Type.Object({
            command: Type.String({ description: "The shell command to run in the background, such as \"npm run dev\" or \"firefox ~/report.html\"." }),
            label: Type.Optional(Type.String({ description: "A short name for the task, shown in lists and notices." })),
        }),
        async execute(toolCallId, params, signal, _onUpdate, ctx) {
            return call({ op: "start", command: params.command ?? "", label: params.label ?? "",
                          cwd: ctx?.cwd || process.cwd(), toolCall: toolCallId }, signal);
        },
    });

    pi.registerTool({
        name: "background_output",
        label: "Read a background task's output",
        description: "Read the last lines of a background task's output, and whether it still runs or how it ended.",
        parameters: Type.Object({
            id: Type.String({ description: "The task's id, such as \"task-1\", as background_start returned it." }),
            tail: Type.Optional(Type.Integer({ description: "How many last lines to show, at most 2000. The default is 80." })),
        }),
        async execute(_toolCallId, params, signal) {
            return call({ op: "output", task: params.id ?? "", lines: String(params.tail ?? 80) }, signal);
        },
    });

    pi.registerTool({
        name: "background_stop",
        label: "Stop a background task",
        description: "Stop a background task, with every process it started. You are not told again when it has ended.",
        parameters: Type.Object({
            id: Type.String({ description: "The task's id, such as \"task-1\"." }),
        }),
        async execute(_toolCallId, params, signal) {
            return call({ op: "stop", task: params.id ?? "" }, signal);
        },
    });

    pi.registerTool({
        name: "background_list",
        label: "List background tasks",
        description: "List the background tasks of this session, with their id, label, state and command.",
        parameters: Type.Object({}),
        async execute(_toolCallId, _params, signal) {
            return call({ op: "list" }, signal);
        },
    });
}
