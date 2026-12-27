package dev.oillamp;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import dev.cli.LampProblem;

import com.fasterxml.jackson.databind.JsonNode;
import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Finds out what this machine is, producing [HostFacts].
///
/// Every check may fail without throwing. A missing podman becomes an empty `Optional`, an
/// unreadable `/etc/subuid` becomes "no ranges", a failing `podman unshare` becomes a
/// `Fails` value with its evidence. So one failed check does not hide the others, and the
/// user learns everything that is wrong in one run.
///
/// Where possible it tries things rather than checking versions. It runs
/// `podman unshare true` because on Ubuntu 23.10 and newer AppArmor can block user namespaces
/// even for an up-to-date podman.
final class HostProbeUtil {

    private HostProbeUtil() {}

    private static final Duration QUICK = Duration.ofSeconds(5);
    /// How long podman gets to answer. It answers in well under a second on an idle machine, but
    /// can take many on one that is busy, or whose disk is slow; that is no reason to refuse it.
    private static final Duration PATIENT = Duration.ofSeconds(30);

    static HostFacts probe(Machine machine, Path lampPathHint) {
        OsRelease os = probeOsRelease(machine);
        UserInfo user = probeUser(machine);
        PodmanAnswer answer = probePodman(machine);
        Optional<PodmanFacts> podman = answer.facts();
        GraphicalSession session = probeSession(machine);
        ValueSet<String> installed = probeInstalledPackages(machine, os.family());

        return new HostFacts(
                os,
                user,
                runtimeDirectory(machine, user.uid()),
                session,
                installed,
                probeOfferedPackages(machine, os.family(), installed),
                probeSubIds(machine, user),
                podman,
                answer.silence(),
                probeUserNamespaces(machine, answer),
                machine.readSystemFile(Path.of("/sys/fs/selinux/enforce")).isPresent(),
                probeTerminals(machine),
                probeGpu(machine),
                probeProcessors(machine),
                probeRootAccess(machine, session),
                probeFilesystemType(machine, lampPathHint));
    }

    // ─── individual probes ─────────────────────────────────────────────────────────────────

    private static OsRelease probeOsRelease(Machine machine) {
        String text = machine.readSystemFile(Path.of("/etc/os-release")).orElse("");
        String id = releaseValue(text, "ID", "unknown");
        String idLike = releaseValue(text, "ID_LIKE", "");
        Tuple<String> like = Tuple.of(String.class);
        for (String entry : idLike.split(" ", -1))
            if (!entry.isBlank()) like = like.add(entry);
        return new OsRelease(machine.operatingSystemName(), id, like,
                releaseValue(text, "VERSION_ID", ""),
                releaseValue(text, "PRETTY_NAME", id));
    }

    private static String releaseValue(String osRelease, String key, String fallback) {
        for (String line : osRelease.split("\n", -1)) {
            String trimmed = line.trim();
            if (!trimmed.startsWith(key + "=")) continue;
            String value = trimmed.substring(key.length() + 1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\""))
                value = value.substring(1, value.length() - 1);
            return value;
        }
        return fallback;
    }

    /// Where the short socket paths of every lamp go: `$XDG_RUNTIME_DIR`, or `/run/user/<uid>`,
    /// its usual value, where it is not set, as under `sudo -i` or in a cron job.
    ///
    /// The login system (systemd-logind on most distributions) creates it for each user at login.
    /// It is in memory, private to the user, and emptied at reboot, which suits what oillamp keeps
    /// there: sockets that only mean anything while a session runs. Each lamp gets
    /// `oillamp/<agent id>/` inside it; see [LampLayout].
    static Path runtimeDirectory(Machine machine) {
        return runtimeDirectory(machine, firstInteger(machine, 1000, "id", "-u"));
    }

    private static Path runtimeDirectory(Machine machine, int uid) {
        return machine.environmentVariable("XDG_RUNTIME_DIR").map(Path::of)
                .orElse(Path.of("/run/user/" + uid));
    }

    /// Where oillamp keeps what it remembers between runs about all lamps together:
    /// `$XDG_STATE_HOME`, or `~/.local/state`, its usual value. Unlike the cache directory, it is
    /// not a place whose files may be deleted at any time.
    static Path stateDirectory(Machine machine) {
        return machine.environmentVariable("XDG_STATE_HOME").map(Path::of).filter(Path::isAbsolute)
                .orElseGet(() -> machine.environmentVariable("HOME").map(Path::of).orElse(Path.of("/nonexistent"))
                        .resolve(".local").resolve("state"));
    }

    private static UserInfo probeUser(Machine machine) {
        String name = machine.environmentVariable("USER").orElse("unknown");
        Path home = machine.environmentVariable("HOME").map(Path::of).orElse(Path.of("/home", name));
        int uid = firstInteger(machine, 1000, "id", "-u");
        int gid = firstInteger(machine, 1000, "id", "-g");
        ValueSet<String> groups = ValueSet.of(String.class);
        Machine.Outcome outcome = machine.run(Machine.Command.of("id", "-Gn").withTimeout(QUICK));
        for (String group : outcome.output().trim().split("\\s+", -1))
            if (!group.isBlank()) groups = groups.add(group);
        return new UserInfo(name, uid, gid, home, groups);
    }

    private static GraphicalSession probeSession(Machine machine) {
        String desktop = machine.environmentVariable("XDG_CURRENT_DESKTOP").orElse("");
        Optional<String> wayland = machine.environmentVariable("WAYLAND_DISPLAY");
        if (wayland.isPresent()) return new GraphicalSession.Wayland(wayland.get(), desktop);
        Optional<String> x11 = machine.environmentVariable("DISPLAY");
        if (x11.isPresent()) return new GraphicalSession.X11(x11.get(), desktop);
        return new GraphicalSession.None();
    }

    /// Asks the family's package manager about exactly the packages oillamp needs there. On a
    /// distribution whose package manager oillamp does not know, it cannot ask, and reports none.
    /// `catatonit` counts as installed as well where podman brings its own.
    private static ValueSet<String> probeInstalledPackages(Machine machine, DistroFamily family) {
        if (family.packageManager().isEmpty()) return ValueSet.of(String.class);
        PackageManager manager = family.packageManager().get();
        Tuple<String> argv = manager.query(HostRequirements.forFamily(family).packages());
        Machine.Outcome outcome = machine.run(new Machine.Command(argv,
                Association.between(String.class, String.class),
                Optional.empty(), QUICK, argv.first(), false));
        ValueSet<String> installed = manager.installedIn(outcome.output());
        return bringsCatatonit(machine, installed) ? installed.add("catatonit") : installed;
    }

    /// Whether podman is installed and `catatonit` is where podman looks for it, whichever package
    /// it came with: on Red Hat Enterprise Linux and those built like it, it is part of podman's own.
    private static boolean bringsCatatonit(Machine machine, ValueSet<String> installed) {
        return installed.contains("podman")
            && machine.listSystemDirectory(Path.of("/usr/libexec/podman")).stream().anyMatch(it -> it.endsWith("catatonit"));
    }

    /// Asks the package manager which of the missing packages the repositories offer. It asks only
    /// when something is missing, and reports nothing where the answer names none of them, so a
    /// failed or surprising answer changes no plan.
    private static Optional<Association<String, String>> probeOfferedPackages(
            Machine machine, DistroFamily family, ValueSet<String> installed) {
        if (family.packageManager().isEmpty()) return Optional.empty();
        PackageManager manager = family.packageManager().get();
        Tuple<String> missing = HostRequirements.forFamily(family).missingFrom(installed);
        if (missing.isEmpty()) return Optional.empty();
        Tuple<String> argv = manager.offered(missing);
        // apt-cache, zypper and pacman translate the labels this reads, such as `Candidate:`.
        Machine.Outcome outcome = machine.run(new Machine.Command(argv,
                Association.between(String.class, String.class).put("LC_ALL", "C"),
                Optional.empty(), QUICK, argv.first(), false));
        Association<String, String> offered = manager.offeredIn(outcome.output());
        return offered.isEmpty() ? Optional.empty() : Optional.of(offered);
    }

    private static SubIdFacts probeSubIds(Machine machine, UserInfo user) {
        Tuple<IdRange> uidRanges = parseSubIds(machine, "/etc/subuid");
        Tuple<IdRange> gidRanges = parseSubIds(machine, "/etc/subgid");
        Optional<IdRange> mineUid = firstRangeFor(machine, "/etc/subuid", user);
        Optional<IdRange> mineGid = firstRangeFor(machine, "/etc/subgid", user);
        if (mineUid.isPresent() && mineGid.isPresent()
                && mineUid.get().count() >= SubIdFacts.REQUIRED_SIZE
                && mineGid.get().count() >= SubIdFacts.REQUIRED_SIZE)
            return new SubIdFacts.Present(mineUid.get(), mineGid.get());
        return new SubIdFacts.Missing(uidRanges, gidRanges);
    }

    private static Tuple<IdRange> parseSubIds(Machine machine, String file) {
        Tuple<IdRange> ranges = Tuple.of(IdRange.class);
        for (String line : machine.readSystemFile(Path.of(file)).orElse("").split("\n", -1)) {
            String[] parts = line.trim().split(":", -1);
            if (parts.length != 3) continue;
            try {
                ranges = ranges.add(new IdRange(Integer.parseInt(parts[1]), Integer.parseInt(parts[2])));
            } catch (IllegalArgumentException ignored) {
                // A malformed line is not our business to fix; it just does not constrain us.
            }
        }
        return ranges;
    }

    private static Optional<IdRange> firstRangeFor(Machine machine, String file, UserInfo user) {
        for (String line : machine.readSystemFile(Path.of(file)).orElse("").split("\n", -1)) {
            String[] parts = line.trim().split(":", -1);
            if (parts.length != 3) continue;
            boolean mine = parts[0].equals(user.name()) || parts[0].equals(Integer.toString(user.uid()));
            if (!mine) continue;
            try {
                return Optional.of(new IdRange(Integer.parseInt(parts[1]), Integer.parseInt(parts[2])));
            } catch (IllegalArgumentException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /// What podman said about itself, or, where a command gave no usable answer, that command and
    /// what came of it. One of the two is always there.
    ///
    /// @param isAbsentOrTooSlow there is no podman, or it did not answer in time, so asking it
    ///                          more would tell nothing, or only take as long again
    private record PodmanAnswer(Optional<PodmanFacts> facts, Optional<LampProblem.Evidence.Command> silence,
                                boolean isAbsentOrTooSlow) {
        static PodmanAnswer none(Machine.Command command, Machine.Outcome outcome) {
            return new PodmanAnswer(Optional.empty(), Optional.of(evidence(command, outcome)),
                    !(outcome instanceof Machine.Outcome.Finished));
        }
    }

    /// Only an answer says anything about podman. Without one, nothing is assumed about it, such
    /// as that it runs as root, because the user would look for a fault that is not there.
    private static PodmanAnswer probePodman(Machine machine) {
        Machine.Command askVersion = Machine.Command.of("podman", "version", "--format", "json").withTimeout(PATIENT);
        Machine.Outcome version = machine.run(askVersion);
        if (!version.succeeded()) return PodmanAnswer.none(askVersion, version);
        Machine.Command askInfo = Machine.Command.of("podman", "info", "--format", "json").withTimeout(PATIENT);
        Machine.Outcome info = machine.run(askInfo);
        if (!info.succeeded()) return PodmanAnswer.none(askInfo, info);
        Machine.Command asked = askVersion;
        Machine.Outcome answered = version;
        try {
            JsonNode versionNode = JsonUtil.READER.readTree(version.output());
            String versionText = versionNode.path("Client").path("Version").asText("0");
            asked = askInfo;
            answered = info;
            JsonNode infoNode = JsonUtil.READER.readTree(info.output());
            JsonNode host = infoNode.path("host");
            return new PodmanAnswer(Optional.of(new PodmanFacts(
                    versionText,
                    host.path("security").path("rootless").asBoolean(false),
                    host.path("ociRuntime").path("name").asText("unknown"),
                    infoNode.path("store").path("graphDriverName").asText("unknown"),
                    host.path("cgroupVersion").asText("v2").equals("v2") ? 2 : 1)), Optional.empty(), false);
        } catch (com.fasterxml.jackson.core.JacksonException e) {
            return PodmanAnswer.none(asked, answered);
        }
    }

    /// What podman and the programs it calls say when they cannot make a user namespace.
    private static final Tuple<String> NAMESPACE_ERRORS = Tuple.of(String.class,
            "cannot clone", "user namespace", "cannot set up namespace", "newuidmap", "newgidmap");

    /// Tries a user namespace, also where podman answered its questions with an error: without
    /// user namespaces podman 5 fails at everything, `podman version` included. But so does a podman
    /// that cannot read its configuration, so there only an error about namespaces counts.
    private static UserNameSpaceFacts probeUserNamespaces(Machine machine, PodmanAnswer answer) {
        if (answer.isAbsentOrTooSlow()) return new UserNameSpaceFacts.Works();   // nothing to test; HostPhase probes again after installing
        Machine.Command command = Machine.Command.of("podman", "unshare", "true").withTimeout(PATIENT);
        Machine.Outcome outcome = machine.run(command);
        if (outcome.succeeded()) return new UserNameSpaceFacts.Works();
        if (outcome instanceof Machine.Outcome.TimedOut)
            return new UserNameSpaceFacts.Unanswered(evidence(command, outcome));
        if (answer.facts().isEmpty() && NAMESPACE_ERRORS.none(outcome.errorOutput()::contains))
            return new UserNameSpaceFacts.Works();   // the same trouble podman's other answers show
        boolean apparmor = machine
                .readSystemFile(Path.of("/proc/sys/kernel/apparmor_restrict_unprivileged_userns"))
                .map(String::trim).filter("1"::equals).isPresent();
        return new UserNameSpaceFacts.Fails(evidence(command, outcome), apparmor);
    }

    private static LampProblem.Evidence.Command evidence(Machine.Command command, Machine.Outcome outcome) {
        String said = outcome instanceof Machine.Outcome.TimedOut late
                ? "no answer within " + late.after().toSeconds() + " seconds"
                : tail(outcome.errorOutput(), 10);
        return new LampProblem.Evidence.Command(command.argv(), outcome.exitCode(), said, Duration.ZERO);
    }

    private static Tuple<TerminalCandidate> probeTerminals(Machine machine) {
        Tuple<TerminalCandidate> found = Tuple.of(TerminalCandidate.class);
        for (TerminalProfileId id : TerminalProfileId.values()) {
            Optional<Path> executable = machine.locateExecutable(id.executable());
            if (executable.isPresent()) found = found.add(new TerminalCandidate(id, executable.get()));
        }
        return found;
    }

    private static GpuFacts probeGpu(Machine machine) {
        Tuple<GpuFacts.RenderNode> nodes = Tuple.of(GpuFacts.RenderNode.class);
        for (Path entry : machine.listSystemDirectory(Path.of("/dev/dri"))) {
            Path fileName = entry.getFileName();
            if (fileName == null || !fileName.toString().startsWith("renderD")) continue;
            String driver = machine
                    .readSystemFile(Path.of("/sys/class/drm", fileName.toString(), "device", "uevent"))
                    .map(text -> releaseValue(text, "DRIVER", "unknown"))
                    .orElse("unknown");
            String group = machine.run(Machine.Command.of("stat", "-c", "%G", entry.toString())
                    .withTimeout(QUICK)).output().trim();
            nodes = nodes.add(new GpuFacts.RenderNode(entry, group, driver));
        }
        return new GpuFacts(nodes);
    }

    private static int probeProcessors(Machine machine) {
        return Math.max(1, firstInteger(machine, 1, "nproc"));
    }

    /// `sudo -n true` tells whether sudo works without a password. If it needs one, sudo asks
    /// for it at the terminal oillamp was started from. Only where there is no terminal, as when
    /// a desktop application started oillamp, does pkexec ask for it in a window instead, so a
    /// machine without a desktop session works as it always did.
    private static RootAccess probeRootAccess(Machine machine, GraphicalSession session) {
        if (machine.locateExecutable("sudo").isEmpty())
            return new RootAccess.Unavailable("sudo is not installed");
        Machine.Outcome outcome = machine.run(Machine.Command.of("sudo", "-n", "true").withTimeout(QUICK));
        if (outcome.succeeded()) return new RootAccess.Sudo(false);
        if (outcome instanceof Machine.Outcome.NotFound)
            return new RootAccess.Unavailable("sudo is not installed");
        if (machine.isInteractive()) return new RootAccess.Sudo(true);
        if (session instanceof GraphicalSession.None)
            return new RootAccess.Unavailable("sudo needs a password, but oillamp was started "
                    + "neither from an interactive terminal nor in a desktop session, where pkexec could ask for it");
        if (machine.locateExecutable("pkexec").isEmpty())
            return new RootAccess.Unavailable("sudo needs a password, but oillamp was not started "
                    + "from an interactive terminal, and pkexec, which would ask for it in a window, is not installed");
        return new RootAccess.Pkexec();
    }

    private static String probeFilesystemType(Machine machine, Path path) {
        Machine.Outcome outcome = machine.run(
                Machine.Command.of("stat", "-f", "-c", "%T", path.toString()).withTimeout(QUICK));
        String type = outcome.output().trim();
        return type.isEmpty() ? "unknown" : type;
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private static int firstInteger(Machine machine, int fallback, String... argv) {
        Machine.Outcome outcome = machine.run(Machine.Command.of(argv).withTimeout(QUICK));
        try {
            return Integer.parseInt(outcome.output().trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static String tail(String text, int lines) {
        String[] all = text.split("\n", -1);
        int from = Math.max(0, all.length - lines);
        StringBuilder out = new StringBuilder();
        for (int i = from; i < all.length; i++)
            out.append(out.isEmpty() ? "" : "\n").append(all[i]);
        return out.toString();
    }
}
