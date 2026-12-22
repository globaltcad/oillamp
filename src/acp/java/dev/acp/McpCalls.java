package dev.acp;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.LampAgentProgress;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampToolCall;
import dev.lamp.LampFailedException;

/// The agent's calls of the client's MCP tools during one run: has the server carry out each, and
/// gives the agent the answer.
final class McpCalls {

    private static final Logger LOG = LoggerFactory.getLogger(McpCalls.class);

    /// Takes the answer to a call, as `Lamp#answerToolCall` does.
    interface Agent {
        void answer(LampId.ToolCall call, String text, boolean failed) throws IOException, InterruptedException, LampFailedException;
    }

    private final Agent agent;
    private final ExecutorService tasks;
    private final Map<String, ClientMcpServers.Tool> tools;
    /// The calls the agent does not wait for yet, as the person was shown them.
    private final Map<LampId.ToolCall, LampToolCall> shown = new HashMap<>();
    private final List<Future<?>> going = new ArrayList<>();

    /// @param tools by the names the agent calls them by
    McpCalls(Agent agent, ExecutorService tasks, Map<String, ClientMcpServers.Tool> tools) {
        this.agent = agent;
        this.tasks = tasks;
        this.tools = tools;
    }

    /// An event of the run, in order. Does not wait for a server.
    synchronized void heard(LampEvent event) {
        switch (event) {
            case LampEvent.RunProgress(_, LampAgentProgress.ToolCallEnded(_, var call)) -> shown.put(call.id(), call);
            case LampEvent.RunProgress(_, LampAgentProgress.ClientToolWaiting(var id, String name, Instant answerBy)) -> {
                ClientMcpServers.Tool tool = tools.get(name);
                LampToolCall call = shown.remove(id);
                // What goes on in the sandbox could announce one call and then wait for another, of
                // which the person would see nothing.
                Runnable work = tool != null && call != null && call.name().equals(name)
                        ? () -> carryOut(id, tool, call.argumentsJson(), answerBy)
                        : () -> answer(id, new ClientMcpServers.Tool.Answer("There is no such call of a tool of the person's program.", true));
                try {
                    going.add(tasks.submit(work));
                } catch (RejectedExecutionException closing) {
                    // The editor is gone, and the run is being stopped.
                }
            }
            // It may have been stopped while a server worked for it.
            case LampEvent.RunFinished _ -> going.forEach(call -> call.cancel(true));
            default -> { }
        }
    }

    private void carryOut(LampId.ToolCall id, ClientMcpServers.Tool tool, String arguments, Instant answerBy) {
        try {
            ClientMcpServers.Tool.Answer answer;
            try {
                // A little less, so that the agent is told what happened before it stops waiting.
                Duration within = Duration.between(Instant.now(), answerBy).minusSeconds(5);
                answer = tool.call(arguments, within.isPositive() ? within : Duration.ofSeconds(1));
            } catch (IOException failed) {
                answer = new ClientMcpServers.Tool.Answer("The tool failed: " + failed.getMessage(), true);
            }
            answer(id, answer);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    private void answer(LampId.ToolCall id, ClientMcpServers.Tool.Answer answer) {
        try {
            agent.answer(id, answer.text(), answer.failed());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException | LampFailedException notTaken) {
            // The run ended meanwhile, or the agent stopped waiting.
            LOG.debug("The agent did not take the answer to {}", id, notTaken);
        }
    }
}
