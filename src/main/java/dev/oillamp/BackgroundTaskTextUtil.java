package dev.oillamp;

import dev.cli.LampTask;
import sprouts.Tuple;

/// What the agent reads about its background tasks: the answers of its tools, and the notice that
/// tells it a task ended. Pure.
final class BackgroundTaskTextUtil {

    /// How much of the end of a task's log the notice of its end carries, in bytes.
    static final int TAIL_IN_NOTICE = 2000;

    private BackgroundTaskTextUtil() {}

    /// How a task is, in a few words, such as `running` or `ended with exit code 2`.
    static String state(LampTask.State state) {
        return switch (state) {
            case LampTask.State.Running _ -> "running";
            case LampTask.State.Exited exited when exited.exitCode() == 0 -> "finished successfully";
            case LampTask.State.Exited exited -> "ended with exit code " + exited.exitCode();
            case LampTask.State.Stopped _ -> "stopped";
            case LampTask.State.Lost lost -> "lost: " + lost.why();
        };
    }

    /// The notice that wakes the agent, or joins its run, when `task` ended by itself.
    ///
    /// @param tail the end of the task's log
    static String notice(LampTask task, String tail) {
        return "[oillamp] Background task " + named(task) + " " + state(task.state()) + ".\n"
             + "Command: " + task.command() + "\n"
             + (tail.isBlank() ? "" : "\nLast output:\n" + tail.strip() + "\n")
             + "\nUse background_output(\"" + task.id() + "\") to read more, or background_list to see all tasks.";
    }

    /// What `background_list` answers.
    static String listing(Tuple<LampTask> tasks) {
        if (tasks.isEmpty()) return "There are no background tasks in this session.";
        StringBuilder out = new StringBuilder();
        for (LampTask task : tasks)
            out.append("- ").append(named(task)).append(": ").append(state(task.state()))
               .append(" — ").append(task.command()).append('\n');
        return out.toString().strip();
    }

    /// What `background_output` answers: how the task is, and the last `lines` lines of `log`.
    static String output(LampTask task, String log, int lines) {
        java.util.List<String> all = log.lines().toList();
        java.util.List<String> shown = all.subList(Math.max(0, all.size() - lines), all.size());
        return "Task " + named(task) + ": " + state(task.state())
             + (shown.isEmpty() ? "\n(no output yet)" : "\n\n" + String.join("\n", shown))
             + (all.size() > lines ? "\n… (" + (all.size() - lines) + " earlier lines left out)" : "");
    }

    private static String named(LampTask task) {
        return task.id() + (task.label().isEmpty() ? "" : " (" + task.label() + ")");
    }
}
