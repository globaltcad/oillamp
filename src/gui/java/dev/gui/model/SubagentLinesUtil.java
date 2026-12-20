package dev.gui.model;

import java.util.stream.Collectors;

import dev.gui.pi.PiEvent;

/// How the chat shows the subagents of a `spawn_agents` call while they work: as marks and
/// names, the same in every language, beside the call's "running…", which is in the user's.
public final class SubagentLinesUtil {

    private SubagentLinesUtil() {}

    /// The call's line: how many are done of how many, how many failed, and who runs, with the
    /// tool each used last, such as `✓ 2/5 · ✗ 1 · ◐ tests (bash), docs`.
    public static String line(PiEvent.Subagents subagents) {
        long done = count(subagents, PiEvent.Subagents.State.DONE);
        long failed = count(subagents, PiEvent.Subagents.State.FAILED);
        StringBuilder line = new StringBuilder(mark(PiEvent.Subagents.State.DONE)).append(' ')
                .append(done).append('/').append(subagents.subagents().size());
        if (failed > 0) line.append(" · ").append(mark(PiEvent.Subagents.State.FAILED)).append(' ').append(failed);
        String running = subagents.subagents().stream()
                .filter(subagent -> subagent.state() == PiEvent.Subagents.State.RUNNING)
                .map(subagent -> subagent.lastTool().isBlank() ? subagent.name() : subagent.name() + " (" + subagent.lastTool() + ")")
                .collect(Collectors.joining(", "));
        if (!running.isEmpty()) line.append(" · ").append(mark(PiEvent.Subagents.State.RUNNING)).append(' ').append(running);
        return line.toString();
    }

    /// What the call would print, so far: one line per subagent, with its mark and name, the tool
    /// one that runs used last, and why one failed.
    public static String list(PiEvent.Subagents subagents) {
        return subagents.subagents().stream().map(subagent -> {
            String line = mark(subagent.state()) + " " + subagent.name();
            if (subagent.state() == PiEvent.Subagents.State.RUNNING && !subagent.lastTool().isBlank())
                line += " · " + subagent.lastTool();
            if (!subagent.error().isBlank())
                line += " · " + subagent.error().strip().replaceAll("\\s*\\n\\s*", " ");
            return line;
        }).collect(Collectors.joining("\n"));
    }

    /// `○` waiting, `◐` running, `✓` done, `✗` failed, `■` stopped.
    public static String mark(PiEvent.Subagents.State state) {
        return switch (state) {
            case WAITING -> "○";
            case RUNNING -> "◐";
            case DONE -> "✓";
            case FAILED -> "✗";
            case STOPPED -> "■";
        };
    }

    private static long count(PiEvent.Subagents subagents, PiEvent.Subagents.State state) {
        return subagents.subagents().stream().filter(subagent -> subagent.state() == state).count();
    }
}
