// oillamp's subagent tool for pi.
//
// oillamp writes this file into the agent's home, as ~/.pi/agent/extensions/oillamp-subagents.js,
// at the start of every session while `agent_tools.max_parallel_subagents` is above 0, and removes
// it when it is 0. pi loads every extension in that directory.
//
// The tool `spawn_agents` starts one `pi` process per task, in the same sandbox, each with a
// context of its own, runs at most MAX_PARALLEL of them at a time, waits for all of them and
// answers with what each said last. The children use the parent's model, through the same model
// relay, and keep no conversation: `--no-session`. A child gets OILLAMP_SUBAGENT=1 in its
// environment, and this extension registers nothing there, so a child cannot start children.

import { Type } from "@earendil-works/pi-ai";
import { spawn } from "node:child_process";
import { existsSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";

/** How many children run at once; oillamp fills it in from `agent_tools.max_parallel_subagents`. */
const MAX_PARALLEL = /* max parallel */4;
/** How many tasks one call may hand out; the rest of them wait for a free place. */
const MAX_TASKS = 32;
/** How much of one child's last answer goes back to the parent. */
const MAX_ANSWER_CHARS = 30000;
/** How much of a failed child's error output goes back to the parent. */
const MAX_STDERR_CHARS = 2000;

const CHILD_INSTRUCTIONS = (name, count) => `
## You are a subagent

You are \`${name}\`, one of ${count} subagents another agent started in this sandbox to work in
parallel. That agent waits for your last answer, and sees nothing else of what you do: end with
a short report of what you did, what you found, and which files you changed. Nobody can answer
a question you ask: decide for yourself, and say in your report what you assumed.

- Stay within your task. Other subagents work beside you on theirs.
- Change files only where your task says. In a git repository, work in the worktree your task
  names, never in a checkout another subagent may use.
- Leave the graphical desktop alone: other agents share it.
- Leave \`~/.genie\` alone: the handover notes, the knowledge base and the skills there are the
  other agent's to keep. What is worth keeping goes into your report.
- You have no tools to add jobs to the schedule or to reach the user's computer, and you cannot
  start subagents: do not try to by other means.
`;

/** The command that runs pi: this very pi, when it runs from a file, else `pi` on the PATH. */
function piCommand(args) {
    const script = process.argv[1];
    if (script && existsSync(script)) return { command: process.execPath, args: [script, ...args] };
    return { command: "pi", args };
}

/** The last thing the child said, from the messages its `--mode json` output reported. */
function lastAnswer(messages) {
    for (let i = messages.length - 1; i >= 0; i--) {
        const message = messages[i];
        if (message.role !== "assistant" || !Array.isArray(message.content)) continue;
        const text = message.content.filter((part) => part.type === "text").map((part) => part.text).join("");
        if (text.trim()) return text.trim();
    }
    return "";
}

function cut(text, most) {
    return text.length <= most ? text : text.slice(0, most) + `\n… (${text.length - most} more characters left out)`;
}

/** Runs one child to its end. Never throws: what went wrong is in the result. */
function runChild(agent, count, model, thinking, signal, changed) {
    return new Promise((resolve) => {
        const args = ["--mode", "json", "-p", "--no-session"];
        if (model) args.push("--model", model);
        if (thinking) args.push("--thinking", thinking);
        // --append-system-prompt takes the place of APPEND_SYSTEM.md, so the lamp's own
        // instructions are given again, before the child's.
        const lampInstructions = join(homedir(), ".pi", "agent", "APPEND_SYSTEM.md");
        if (existsSync(lampInstructions)) args.push("--append-system-prompt", lampInstructions);
        args.push("--append-system-prompt", CHILD_INSTRUCTIONS(agent.name, count));
        // A prompt that starts with `-` or `@` would be read as an option or a file argument.
        args.push(`Your task, as ${agent.name}:\n\n${agent.task}`);

        const pi = piCommand(args);
        let child;
        try {
            child = spawn(pi.command, pi.args, {
                cwd: agent.cwd,
                env: { ...process.env, OILLAMP_SUBAGENT: "1" },
                stdio: ["ignore", "pipe", "pipe"],
            });
        } catch (error) {
            agent.state = "failed";
            agent.error = error.message;
            changed();
            resolve();
            return;
        }
        agent.state = "running";
        changed();

        const messages = [];
        let lastStop = "";
        let pending = "";
        let stderr = "";
        const read = (line) => {
            if (!line.trim()) return;
            let event;
            try { event = JSON.parse(line); } catch { return; }
            if (event.type === "tool_execution_start") {
                agent.lastTool = event.toolName || "";
                changed();
            } else if (event.type === "message_end" && event.message) {
                messages.push(event.message);
                if (event.message.role === "assistant") {
                    agent.turns++;
                    agent.tokens += event.message.usage?.totalTokens || 0;
                    // Only the last answer counts: pi retries a failed request, and an answer
                    // after the retry means the error is over.
                    lastStop = event.message.stopReason || "";
                    agent.error = lastStop === "error" || lastStop === "aborted"
                        ? event.message.errorMessage || (lastStop === "aborted" ? "the answer was stopped" : "the model failed")
                        : "";
                    changed();
                }
            }
        };
        child.stdout.setEncoding("utf8");
        child.stdout.on("data", (chunk) => {
            const lines = (pending + chunk).split("\n");
            pending = lines.pop();
            for (const line of lines) read(line);
        });
        child.stderr.setEncoding("utf8");
        child.stderr.on("data", (chunk) => { stderr = (stderr + chunk).slice(-MAX_STDERR_CHARS); });

        let stopped = false;
        const stop = () => {
            stopped = true;
            child.kill("SIGTERM");
            setTimeout(() => { if (child.exitCode === null) child.kill("SIGKILL"); }, 5000).unref();
        };
        if (signal) {
            if (signal.aborted) stop();
            else signal.addEventListener("abort", stop, { once: true });
        }

        const finish = (code, error, killedBy) => {
            if (agent.state !== "running") return;
            if (signal) signal.removeEventListener("abort", stop);
            read(pending);
            agent.answer = lastAnswer(messages);
            if (stopped) {
                agent.state = "stopped";
            } else if (error || code !== 0 || agent.error || !lastStop) {
                agent.state = "failed";
                agent.error = error?.message || agent.error
                    || (killedBy ? `pi was ended by ${killedBy}`
                        : code !== 0 ? `pi ended with exit code ${code}` : "pi ended without an answer");
                if (stderr.trim()) agent.error += "\n" + stderr.trim();
            } else {
                agent.state = "done";
            }
            changed();
            resolve();
        };
        child.on("close", (code, killedBy) => finish(code, undefined, killedBy));
        child.on("error", (error) => finish(1, error));
    });
}

/**
 * The places for running children, shared by every call: pi runs the tool calls of one answer at
 * the same time, and MAX_PARALLEL holds for all of them together.
 */
let running = 0;
const queue = [];

function takePlace() {
    if (running < MAX_PARALLEL) { running++; return Promise.resolve(); }
    return new Promise((resolve) => queue.push(resolve));
}

function givePlaceBack() {
    const next = queue.shift();
    if (next) next(); else running--;
}

/** Runs one child once a place is free. */
async function inPlace(agent, run) {
    await takePlace();
    try { await run(agent); } finally { givePlaceBack(); }
}

/** Where a child starts: `cwd` with `~` for the home, relative to the parent's directory. */
function directory(cwd, base) {
    if (!cwd) return base;
    const home = cwd === "~" ? homedir() : cwd.startsWith("~/") ? join(homedir(), cwd.slice(2)) : cwd;
    return resolve(base, home);
}

function isDirectory(path) {
    try { return statSync(path).isDirectory(); } catch { return false; }
}

function summary(agents) {
    const done = agents.filter((agent) => agent.state === "done").length;
    const running = agents.filter((agent) => agent.state === "running");
    let text = `${done} of ${agents.length} subagents done`;
    if (running.length) text += "; running: " + running.map((agent) =>
        agent.lastTool ? `${agent.name} (${agent.lastTool})` : agent.name).join(", ");
    return text;
}

function details(agents) {
    return {
        oillampSubagents: agents.map(({ name, state, lastTool, turns, tokens, error }) =>
            ({ name, state, lastTool, turns, tokens, error: error || undefined })),
    };
}

function report(agents) {
    return agents.map((agent) => {
        let part = `### ${agent.name}: ${agent.state}`;
        if (agent.error && agent.state !== "done") part += `\n\n${agent.error}`;
        if (agent.answer) part += `\n\n${cut(agent.answer, MAX_ANSWER_CHARS)}`;
        else if (agent.state === "done") part += "\n\n(it said nothing at the end)";
        return part;
    }).join("\n\n");
}

export default function (pi) {
    if (process.env.OILLAMP_SUBAGENT) return;

    pi.registerTool({
        name: "spawn_agents",
        label: "Start subagents",
        description:
            "Start subagents that work on tasks in parallel, each a pi of its own in this sandbox with a fresh " +
            `context, on your model. At most ${MAX_PARALLEL} run at once; further tasks wait for a free place. ` +
            "The call returns when all of them have finished, with each one's final report. A subagent sees " +
            "only its task, not this conversation: say everything it needs, where to work and what to report. " +
            "Give tasks that do not change the same files, such as one git worktree each. Subagents cannot " +
            "start subagents of their own.",
        parameters: Type.Object({
            tasks: Type.Array(Type.Object({
                name: Type.String({
                    description: "A short name for the subagent, unique in this call, such as `tests` or `scout-api`.",
                }),
                task: Type.String({
                    description: "Everything the subagent needs to know: what to do, where, and what to report at the end.",
                }),
                cwd: Type.Optional(Type.String({
                    description: "The directory it starts in, such as a git worktree; by default yours.",
                })),
            }), { minItems: 1, maxItems: MAX_TASKS }),
        }),

        async execute(_toolCallId, params, signal, onUpdate, ctx) {
            const tasks = params.tasks || [];
            if (tasks.length === 0) throw new Error("Give at least one task.");
            if (tasks.length > MAX_TASKS) throw new Error(`At most ${MAX_TASKS} tasks in one call; you gave ${tasks.length}.`);
            const base = ctx?.cwd || process.cwd();
            const names = new Set();
            const dirs = [];
            for (const task of tasks) {
                const name = task.name?.trim();
                if (!name || !task.task?.trim()) throw new Error("Every task needs a name and a task.");
                if (names.has(name)) throw new Error(`The name ${name} is given twice; each subagent needs its own.`);
                names.add(name);
                const dir = directory(task.cwd, base);
                if (!isDirectory(dir)) throw new Error(`The directory ${task.cwd} for ${name} does not exist.`);
                dirs.push(dir);
            }

            const model = ctx?.model ? `${ctx.model.provider}/${ctx.model.id}` : undefined;
            const thinking = ctx?.thinkingLevel;
            const agents = tasks.map((task, i) => ({
                name: task.name.trim(), task: task.task, cwd: dirs[i],
                state: "waiting", lastTool: "", turns: 0, tokens: 0, error: "", answer: "",
            }));
            const changed = () => {
                if (onUpdate) onUpdate({ content: [{ type: "text", text: summary(agents) }], details: details(agents) });
            };
            changed();

            await Promise.all(agents.map((agent) => inPlace(agent, async () => {
                if (signal?.aborted) { agent.state = "stopped"; changed(); return; }
                await runChild(agent, agents.length, model, thinking, signal, changed);
            })));

            if (signal?.aborted) throw new Error("Stopped. " + summary(agents) + "\n\n" + report(agents));
            const failed = agents.filter((agent) => agent.state !== "done").length;
            const head = failed
                ? `${agents.length - failed} of ${agents.length} subagents finished; ${failed} did not.`
                : `All ${agents.length} subagents finished.`;
            return { content: [{ type: "text", text: head + "\n\n" + report(agents) }], details: details(agents) };
        },
    });
}
