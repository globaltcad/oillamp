package dev.oillamp;

import java.util.Optional;

import dev.cli.LampEvent;

import sprouts.Tuple;

/// Says why oillamp is about to ask for a password, before sudo or pkexec asks for it.
///
/// A password prompt that appears without a reason is one nobody should answer, least of all for a
/// program whose point is that its sandbox needs no root rights. So the notice names what oillamp
/// changes on the machine, and gives the same commands for the user to run themselves.
final class PasswordNoticeUtil {

    private PasswordNoticeUtil() {}

    /// The notice to show before `plan` runs, or nothing where no step asks for a password.
    static Optional<LampEvent.Summary> noticeFor(Plan plan, RootAccess root) {
        if (!root.asksForPassword()) return Optional.empty();

        Tuple<String> changes = Tuple.of(String.class);
        Tuple<String> commands = Tuple.of(String.class);
        boolean needsRoot = false;
        for (Step step : plan.steps())
            switch (step) {
                case Step.InstallPackages install -> {
                    needsRoot = true;
                    changes = changes.add("  " + install.describe());
                    commands = commands.add("  " + typed(install.command()));
                }
                case Step.AddSubIds add -> {
                    needsRoot = true;
                    changes = changes.add("  " + add.describe() + ", which rootless podman needs");
                    commands = commands.add("  " + typed(add.command()));
                }
                // Needs no root rights, but whoever adds the ids by hand has to run it as well.
                case Step.PodmanMigrate _ -> commands = commands.add("  podman system migrate");
                default -> { }
            }
        if (!needsRoot) return Optional.empty();

        boolean inWindow = root instanceof RootAccess.Pkexec;
        String program = inWindow ? "pkexec" : "sudo";
        Tuple<String> lines = Tuple.of(String.class, "Before it can run a sandbox here, oillamp has to:")
                .addAll(changes)
                .addAll(Tuple.of(String.class,
                    "",
                    "Changing the system like this needs root rights, so " + program + " asks for your password"
                        + (inWindow ? " in a window." : "."),
                    "oillamp never sees the password, and the sandbox itself runs without root rights.",
                    "",
                    "If you would rather do it yourself, " + (inWindow ? "close that window" : "press Ctrl+C")
                        + ", run this in a terminal and start oillamp again:"))
                .addAll(commands);
        return Optional.of(new LampEvent.Summary("oillamp needs your password", lines));
    }

    /// `command`, which starts with sudo or pkexec, as a person types it at a terminal.
    private static String typed(Tuple<String> command) {
        return String.join(" ", RootAccess.typed(command.removeFirst()));
    }
}
