package dev.oillamp;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// The package managers oillamp installs host packages with, as the command lines it runs.
///
/// Each has three commands: one that installs packages without asking, run as root, one that
/// asks which packages are installed, and one that asks which packages the repositories offer,
/// neither of which needs root rights. [#installedIn] and [#offeredIn] read their output.
enum PackageManager {
    APT, DNF, ZYPPER, PACMAN;

    /// The program that installs, which names the output it prints in the log.
    public String executable() {
        return switch (this) {
            case APT    -> "apt-get";
            case DNF    -> "dnf";
            case ZYPPER -> "zypper";
            case PACMAN -> "pacman";
        };
    }

    /// The command line that installs `packages` without asking any question.
    public Tuple<String> install(Tuple<String> packages) {
        Tuple<String> command = switch (this) {
            case APT    -> Tuple.of(String.class, "apt-get", "install", "-y", "--no-install-recommends");
            case DNF    -> Tuple.of(String.class, "dnf", "install", "-y");
            case ZYPPER -> Tuple.of(String.class, "zypper", "--non-interactive", "install", "--no-recommends");
            case PACMAN -> Tuple.of(String.class, "pacman", "-S", "--needed", "--noconfirm");
        };
        return command.addAll(packages);
    }

    /// The command a person runs to update the package lists, the usual remedy when an
    /// install fails because they are out of date.
    public String refreshCommand() {
        return switch (this) {
            case APT    -> "sudo apt-get update";
            case DNF    -> "sudo dnf makecache --refresh";
            case ZYPPER -> "sudo zypper refresh";
            case PACMAN -> "sudo pacman -Syu";
        };
    }

    /// The command line that asks which of `packages` are installed.
    public Tuple<String> query(Tuple<String> packages) {
        Tuple<String> command = switch (this) {
            case APT         -> Tuple.of(String.class, "dpkg-query", "-W", "-f=${Package} ${Status}\n");
            case DNF, ZYPPER -> Tuple.of(String.class, "rpm", "-q", "--queryformat", "%{NAME}\n");
            case PACMAN      -> Tuple.of(String.class, "pacman", "-Q");
        };
        return command.addAll(packages);
    }

    /// The installed packages named in the standard output of [#query]. A package that is not
    /// installed makes each of these commands exit non-zero while it still reports the others,
    /// so only the output counts.
    ///
    /// - dpkg-query prints `<name> install ok installed` for an installed package.
    /// - rpm prints the bare name, and `package <name> is not installed` for a missing one.
    /// - pacman prints `<name> <version>`, and reports a missing one on standard error.
    public ValueSet<String> installedIn(String output) {
        ValueSet<String> installed = ValueSet.of(String.class);
        for (String line : output.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            boolean isInstalled = switch (this) {
                case APT         -> trimmed.endsWith("install ok installed");
                case DNF, ZYPPER -> !trimmed.contains(" ");
                case PACMAN      -> true;
            };
            if (isInstalled) installed = installed.add(trimmed.split(" ", 2)[0]);
        }
        return installed;
    }

    /// The command line that asks which of `packages` the repositories offer, and at which
    /// version, from the package lists the machine already has.
    public Tuple<String> offered(Tuple<String> packages) {
        Tuple<String> command = switch (this) {
            case APT    -> Tuple.of(String.class, "apt-cache", "policy");
            case DNF    -> Tuple.of(String.class, "dnf", "-q", "repoquery", "--latest-limit", "1",
                                    "--qf", "%{name} %{version}\n");
            case ZYPPER -> Tuple.of(String.class, "zypper", "-q", "info");
            case PACMAN -> Tuple.of(String.class, "pacman", "-Si");
        };
        return command.addAll(packages);
    }

    /// The packages the repositories offer, with their versions, named in the standard output of
    /// [#offered]. A package that is not offered is left out, so the result is empty both when
    /// nothing is offered and when the output is not understood, and a caller treats both as
    /// "not known".
    ///
    /// - apt-cache prints a block `<name>:` with a line `  Candidate: <version>`, which says
    ///   `(none)` for a package that is known but cannot be installed.
    /// - dnf prints `<name> <version>` for each offered package.
    /// - zypper and pacman print blocks with lines `Name : <name>` and `Version : <version>`.
    public Association<String, String> offeredIn(String output) {
        Association<String, String> offered = Association.between(String.class, String.class);
        String block = "";
        String name = "";
        for (String line : output.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            switch (this) {
                case APT -> {
                    if (!line.startsWith(" ") && trimmed.endsWith(":")) block = trimmed.substring(0, trimmed.length() - 1);
                    else if (trimmed.startsWith("Candidate:") && !block.isEmpty()) {
                        String version = trimmed.substring("Candidate:".length()).trim();
                        if (!version.isEmpty() && !version.equals("(none)")) offered = offered.put(block, version);
                    }
                }
                case DNF -> {
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length == 2) offered = offered.put(parts[0], parts[1]);
                }
                case ZYPPER, PACMAN -> {
                    int colon = trimmed.indexOf(':');
                    if (colon < 0) continue;
                    String key = trimmed.substring(0, colon).trim();
                    String value = trimmed.substring(colon + 1).trim();
                    if (key.equals("Name")) name = value;
                    else if (key.equals("Version") && !name.isEmpty() && !value.isEmpty()) {
                        offered = offered.put(name, value);
                        name = "";
                    }
                }
            }
        }
        return offered;
    }
}
