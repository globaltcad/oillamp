package dev.oillamp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import dev.lamp.LampEvent;
import dev.lamp.LampProblem;

import sprouts.Association;
import sprouts.Pair;
import sprouts.Tuple;

/// Carries out a [Plan], step by step, and reports each step as an event.
///
/// In a dry run it only reports each step as planned and does nothing. Because it is the only
/// place steps are carried out, the dry run and the real run cannot drift apart.
///
/// The `switch` in [#perform] has no `default` branch, so a new kind of
/// [Step] does not compile until this class knows how to carry it out.
final class StepRunnerUtil {

    private static final Pattern BUILD_STEP_PATTERN = Pattern.compile("^STEP \\d+/\\d+: ");

    // TODO: remove when Podman 5 is no longer in general use. Podman 6 has no slirp4netns, so
    // this pattern, the retry in buildImage, BuildImage.supportsSlirp4netns,
    // PodmanFacts.supportsSlirp4netns and the "oillamp required download" curl markers in the
    // image's Containerfile and install-node.sh then all go together.
    // Required curl downloads label their failures. Codes 5 and 6 mean DNS failure;
    // 7 means curl could not connect (curl also uses it when there is no route).
    private static final Pattern BUILD_NETWORK_FAILURE_PATTERN = Pattern.compile(
            "^(?:[EW]: Failed to fetch .*?(?:Temporary failure resolving|Could not resolve|" +
            "Could not connect to|Unable to connect to|Cannot initiate the connection to|" +
            "Network is unreachable|No route to host)|oillamp required download: curl \\([567]\\))",
            Pattern.MULTILINE
    );

    private StepRunnerUtil() {}

    /// Runs every step, stopping at the first failure. Returns the problems it collected.
    public static Result<Plan> run(Machine machine, Context context, Plan plan) {
        context.sink().accept(new LampEvent.PhaseStarted(plan.phase()));
        Instant phaseStarted = machine.now();
        Tuple<LampProblem> warnings = Tuple.of(LampProblem.class);

        for (Step step : plan.steps()) {
            if (context.cliOptions().dryRun()) {
                context.sink().accept(new LampEvent.StepPlanned(step.info()));
                continue;
            }
            Optional<String> skip = reasonToSkip(step);
            if (skip.isPresent()) {
                context.sink().accept(new LampEvent.StepSkipped(step.info(), skip.get()));
                continue;
            }
            context.sink().accept(new LampEvent.StepStarted(step.info()));
            Instant started = machine.now();
            Result<Step> outcome = perform(context, machine, step);
            switch (outcome) {
                case Result.Ok<Step> ok -> {
                    warnings = warnings.addAll(ok.warnings());
                    context.sink().accept(new LampEvent.StepSucceeded(step.info(),
                            Duration.between(started, machine.now())));
                }
                case Result.Err<Step> err -> {
                    return Result.err(err.problems().addAll(warnings));
                }
            }
        }
        context.sink().accept(new LampEvent.PhaseFinished(plan.phase(),
                Duration.between(phaseStarted, machine.now())));
        return Result.ok(plan, warnings);
    }

    /// Whether this step is already done, and why. Skipped steps are reported, so it is clear why a
    /// run on an existing lamp changes almost nothing.
    private static Optional<String> reasonToSkip(Step step) {
        return switch (step) {
            case Step.WriteFile write when write.policy() == Step.WritePolicy.IF_ABSENT
                                            && FilesystemUtil.exists(write.path()) ->
                    Optional.of("already exists — leaving your version alone");
            case Step.GenerateSshKey key when FilesystemUtil.exists(key.privateKey()) ->
                    Optional.of("the key already exists");
            case Step.CreateDirectory directory when FilesystemUtil.exists(directory.path()) ->
                    Optional.of("already exists");
            case Step ignored -> Optional.empty();
        };
    }

    /// A change to a file in the agent's home.
    @FunctionalInterface
    private interface AgentHomeChange { void make() throws IOException; }

    /// Makes `change` to `file` in the agent's home. A link on the way is the agent's doing, and
    /// no reason to refuse the user their session: it becomes a warning, and the file stays as it
    /// was.
    ///
    /// @param withoutIt what the session lacks without the change, for the warning
    private static Result<Step> intoAgentHome(Step step, Path file, String withoutIt, AgentHomeChange change)
            throws IOException {
        try {
            change.make();
            return Result.ok(step);
        } catch (FilesystemUtil.LinkInAgentHome link) {
            return Result.ok(step, Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.agentFileBehindALink(file, link.link(), withoutIt)));
        }
    }

    private static Result<Step> perform(Context context, Machine machine, Step step) {
        try {
            return switch (step) {
                case Step.CreateDirectory s -> {
                    FilesystemUtil.createDirectory(s.path(), s.mode());
                    yield Result.ok(step);
                }
                case Step.WriteFile s -> {
                    FilesystemUtil.writeFile(s.path(), s.content(), s.mode());
                    yield Result.ok(step);
                }
                case Step.WriteIntoAgentHome s -> intoAgentHome(step, s.file(), s.withoutIt(),
                        () -> FilesystemUtil.writeInAgentHome(s.home(), s.home().relativize(s.file()), s.content(),
                                                              PosixMode.PUBLIC_FILE));
                case Step.CreateDirectoryInAgentHome s -> {
                    // A file the agent left where the directory goes is no reason to refuse the
                    // user their session either.
                    try {
                        yield intoAgentHome(step, s.directory(), s.withoutIt(),
                                () -> FilesystemUtil.createDirectoryInAgentHome(s.home(), s.home().relativize(s.directory())));
                    } catch (IOException failed) {
                        yield Result.ok(step, Tuple.of(LampProblem.class, ProblemCatalogUtil.agentFileNotWritten(
                                s.directory(), ProblemCatalogUtil.reason(failed), s.withoutIt())));
                    }
                }
                case Step.RemoveFromAgentHome s -> intoAgentHome(step, s.file(), "it stays where it is",
                        () -> FilesystemUtil.deleteInAgentHome(s.home(), s.home().relativize(s.file())));
                case Step.CopyFile s -> {
                    FilesystemUtil.copyFile(s.from(), s.to(), s.mode());
                    yield Result.ok(step);
                }
                case Step.CreateSymlink s -> {
                    FilesystemUtil.createSymlink(s.link(), s.target());
                    yield Result.ok(step);
                }
                case Step.WriteLampMeta s -> {
                    FilesystemUtil.writeFile(s.path(), LampDirectoryUtil.render(s.meta()),
                            PosixMode.PUBLIC_FILE);
                    yield Result.ok(step);
                }
                case Step.RemovePath s -> {
                    FilesystemUtil.deleteIfPresent(s.path());
                    yield Result.ok(step);
                }
                case Step.RemoveTree s -> removeTree(context, machine, s);
                case Step.GenerateSshKey s -> generateKey(context, machine, s);
                case Step.InstallPackages s -> installPackages(context, machine, s);
                case Step.AddSubIds s -> addSubIds(context, machine, s);
                case Step.PodmanMigrate ignored -> podman(context, machine, step, "system", "migrate");
                case Step.ChownForContainer s -> chownForContainer(context, machine, s);
                case Step.RemoveContainer s -> removeContainer(context, machine, s);
                case Step.DeleteContainerOwnedFiles s -> deleteContainerOwnedFiles(context, machine, s);
                case Step.ExtractImageContext s -> extractImageContext(s);
                case Step.BuildImage s -> buildImage(context, machine, s);
                case Step.RunContainer s -> runContainer(context, machine, s);
                case Step.AwaitReady s -> awaitReady(context, machine, s);
                case Step.CheckEndpoints s -> checkEndpoints(context, machine, s);
            };
        } catch (IOException e) {
            return Result.err(ProblemCatalogUtil.internal("StepRunner." + step.kind(),
                    step.describe() + " failed: " + ProblemCatalogUtil.reason(e)));
        }
    }

    // ─── the image and the container ───────────────────────────────────────────────────────

    /// Copies the image's files out of the jar onto disk, where `podman build` can read them,
    /// with the modes from the manifest. Without its executable bit the entrypoint could not start.
    private static Result<Step> extractImageContext(Step.ExtractImageContext step) throws IOException {
        FilesystemUtil.createDirectories(step.targetDir(), PosixMode.PUBLIC_DIR);
        for (SandboxImageFilesUtil.Entry entry : SandboxImageFilesUtil.entries()) {
            Path target = step.targetDir().resolve(entry.path());
            Path parent = target.getParent();
            if (parent != null) FilesystemUtil.createDirectories(parent, PosixMode.PUBLIC_DIR);
            FilesystemUtil.writeBytes(target, SandboxImageFilesUtil.read(entry.path()), entry.mode());
        }
        return Result.ok(step);
    }

    private static Result<Step> buildImage(Context context, Machine machine, Step.BuildImage step) {
        List<String> argv = new ArrayList<>(
                List.of("podman", "build", "--tag", step.tag().value()));
        if (step.fromScratch()) {
            argv.add("--pull=always");
            argv.add("--no-cache");
        }
        for (var argument : step.buildArgs()) {
            argv.add("--build-arg");
            argv.add(argument.first() + "=" + argument.second());
        }
        argv.add(step.context().toString());
        // Generous, because a first build downloads a desktop and a JDK. The build's output is
        // passed on line by line as it arrives, so the console can show what the build is doing
        // during the minutes it takes.
        List<String> lines = new ArrayList<>();
        Machine.Outcome outcome = runStreaming(context, machine, "podman build", Duration.ofMinutes(45),
                Tuple.of(String.class, argv.toArray(String[]::new)), lines::add);
        Result<Step> first = outcomeToResult(step, outcome, "podman build");
        // Podman 5's pasta can fail on some hosts' networks where slirp4netns still works.
        // TODO: remove when Podman 5 is no longer in general use (see BUILD_NETWORK_FAILURE_PATTERN).
        if (
            step.supportsSlirp4netns() &&
            outcome instanceof Machine.Outcome.Finished finished && !finished.succeeded() &&
            BUILD_NETWORK_FAILURE_PATTERN.matcher(failedStepOutput(lines)).find()
        ) {
            context.sink().accept(
                new LampEvent.Info(
                    "image",
                    "could not resolve or connect to a package source — " +
                    "retrying the build once with slirp4netns"
                )
            );
            argv.add(2, "--network=slirp4netns");
            Machine.Outcome retry = runStreaming(context, machine,
                                            "podman build", Duration.ofMinutes(45),
                                            Tuple.of(String.class, argv.toArray(String[]::new))
                                    );
            if (retry.succeeded())
                return Result.ok(step);
            
            String retryOutput = tail((retry.output() + "\n" + retry.errorOutput()).strip(), 40);
            return Result.err(
                first.problems().first().withEvidence(
                    new LampProblem.Evidence.Excerpt(
                        "build retry with slirp4netns (exit code " + retry.exitCode() + ")",
                            retryOutput
                    )
                )
            );
        }
        return first;
    }

    /// The build's output, in the order it was printed, from the last `STEP n/m:` line on: the
    /// step the build stopped at. A step that succeeded may still have printed an APT warning
    /// about a source it could do without.
    private static String failedStepOutput(List<String> lines) {
        int from = 0;
        for (int i = 0; i < lines.size(); i++)
            if (BUILD_STEP_PATTERN.matcher(lines.get(i)).find())
                from = i;

        return String.join("\n", lines.subList(from, lines.size()));
    }

    private static Result<Step> runContainer(Context context, Machine machine, Step.RunContainer step) {
        List<String> argv = new ArrayList<>(List.of("podman", "run"));
        for (String argument : step.argv()) argv.add(argument);
        Machine.Outcome outcome = run(context, machine, "podman run", Duration.ofMinutes(2),
                                      argv.toArray(String[]::new));
        return outcomeToResult(step, outcome, "podman run");
    }

    /// Waits for `ready.json`, checking every 250 ms, and explains a failure with the
    /// container's log.
    ///
    /// A file in the shared socket directory is a simple signal that needs no extra channel from
    /// the container to the host. Each pass also checks that the container is still running, so a
    /// container that dies while starting is reported at once, with its log, instead of after the
    /// full timeout.
    private static Result<Step> awaitReady(Context context, Machine machine, Step.AwaitReady step) {
        Instant deadline = machine.now().plus(step.timeout());
        while (machine.now().isBefore(deadline)) {
            if (readyForThisSession(step)) return Result.ok(step);
            if (!containerIsRunning(context, machine, step.name())) {
                return Result.err(ProblemCatalogUtil.sandboxDied(step.name().value(),
                        lastLinesOfContainerLog(context, machine, step.name())));
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Result.err(ProblemCatalogUtil.internal("AwaitReady", "interrupted while waiting"));
            }
        }
        return Result.err(ProblemCatalogUtil.sandboxNotReady(step.name().value(), step.timeout(),
                lastLinesOfContainerLog(context, machine, step.name())));
    }

    /// True once `ready.json` exists and carries this session's id.
    ///
    /// The socket directory outlives the container, so the previous session's file may still be
    /// there. Checking only that the file exists would report a new session ready before its
    /// container had started.
    private static boolean readyForThisSession(Step.AwaitReady step) {
        return FilesystemUtil.readString(step.readyFile())
                .flatMap(json -> ReadyInfo.parse(json).session())
                .filter(step.session()::equals)
                .isPresent();
    }

    /// Connects to every socket the session depends on.
    ///
    /// Connecting is the only test that tells a listening server apart from a leftover file with
    /// the right name. A refusal becomes a problem with the container's log attached.
    private static Result<Step> checkEndpoints(Context context, Machine machine, Step.CheckEndpoints step) {
        for (Step.Endpoint endpoint : step.endpoints()) {
            // Uses socat through Machine rather than a Java socket, so the simulated machine can
            // model a socket that refuses connections.
            Machine.Outcome outcome = run(context, machine, "socat", Duration.ofSeconds(10),
                    Tuple.of(String.class, "socat", "-u", "/dev/null",
                             "UNIX-CONNECT:" + endpoint.socket()));
            if (!outcome.succeeded())
                return Result.err(ProblemCatalogUtil.sandboxEndpointDead(endpoint.what(), endpoint.socket(),
                        step.name().value(), lastLinesOfContainerLog(context, machine, step.name())));
        }
        return Result.ok(step);
    }

    private static boolean containerIsRunning(Context context, Machine machine, ContainerName name) {
        Machine.Outcome outcome = run(context, machine, "podman inspect", Duration.ofSeconds(15),
                "podman", "container", "inspect", "--format", "{{.State.Running}}", name.value());
        return outcome instanceof Machine.Outcome.Finished finished
                && finished.exitCode() == 0
                && finished.standardOutput().strip().equals("true");
    }

    private static String lastLinesOfContainerLog(Context context, Machine machine, ContainerName name) {
        Machine.Outcome outcome = run(context, machine, "podman logs", Duration.ofSeconds(20),
                "podman", "logs", "--tail", "20", name.value());
        if (!(outcome instanceof Machine.Outcome.Finished finished)) return "(no log available)";
        String text = (finished.standardOutput() + finished.standardError()).strip();
        return text.isEmpty() ? "(the container logged nothing)" : text;
    }

    private static Result<Step> outcomeToResult(Step step, Machine.Outcome outcome, String what) {
        return switch (outcome) {
            case Machine.Outcome.Finished finished when finished.exitCode() == 0 -> Result.ok(step);
            case Machine.Outcome.Finished finished -> Result.err(ProblemCatalogUtil.podmanFailed(
                    what, finished.exitCode(),
                    // Only the end, with the error output last: podman prints the reason for a
                    // failure there, and a whole image build's output is hundreds of kilobytes.
                    tail((finished.standardOutput() + "\n" + finished.standardError()).strip(), 40)));
            case Machine.Outcome.NotFound notFound ->
                    Result.err(ProblemCatalogUtil.commandNotFound(notFound.executable()));
            case Machine.Outcome.TimedOut timedOut ->
                    Result.err(ProblemCatalogUtil.podmanFailed(what, -1,
                            "timed out after " + timedOut.after()));
        };
    }

    // ─── the steps that shell out ──────────────────────────────────────────────────────────

    private static Result<Step> generateKey(Context context, Machine machine, Step.GenerateSshKey step) {
        Machine.Outcome outcome = run(context, machine, "ssh-keygen", Duration.ofSeconds(30),
                "ssh-keygen", "-t", "ed25519", "-N", "", "-C", step.comment(),
                "-f", step.privateKey().toString());
        if (outcome.succeeded()) return Result.ok(step);
        return Result.err(ProblemCatalogUtil.sshKeygenFailed(evidenceOf(outcome,
                "ssh-keygen", "-t", "ed25519", "-N", "", "-C", step.comment(),
                "-f", step.privateKey().toString())));
    }

    private static Result<Step> installPackages(Context context, Machine machine, Step.InstallPackages step) {
        Machine.Outcome outcome = run(context, machine, step.manager().executable(), Duration.ofMinutes(10), step.command());
        if (outcome.succeeded()) return Result.ok(step);
        if (pkexecRefused(step.command(), outcome))
            return Result.err(ProblemCatalogUtil.pkexecRefused(evidenceOf(outcome, step.command())));
        return Result.err(ProblemCatalogUtil.installFailed(step.manager(), evidenceOf(outcome, step.command())));
    }

    private static Result<Step> addSubIds(Context context, Machine machine, Step.AddSubIds step) {
        Machine.Outcome outcome = run(context, machine, "usermod", Duration.ofSeconds(60), step.command());
        if (outcome.succeeded()) return Result.ok(step);
        if (pkexecRefused(step.command(), outcome))
            return Result.err(ProblemCatalogUtil.pkexecRefused(evidenceOf(outcome, step.command())));
        return Result.err(ProblemCatalogUtil.hostNoSubIds(step.user())
                .withEvidence(evidenceOf(outcome, step.command())));
    }

    /// pkexec's own exit codes: 126 when the password window was closed, 127 when it got no
    /// permission. The command it was to run never started, so its own error does not apply.
    private static boolean pkexecRefused(Tuple<String> command, Machine.Outcome outcome) {
        return command.first().equals("pkexec")
            && (outcome.exitCode() == 126 || outcome.exitCode() == 127);
    }

    /// Gives a directory to a container user. `podman unshare` runs the command inside
    /// podman's user namespace, where uid 1001 means the container's infra user, and podman
    /// translates it to the right subordinate id on the host.
    private static Result<Step> chownForContainer(Context context, Machine machine, Step.ChownForContainer step) {
        // -h: if the path is a link, change the link, never what it points to.
        Tuple<String> argv = Tuple.of(String.class, "podman", "unshare", "chown", "-h",
                step.containerUid() + ":" + step.containerGid(), step.path().toString());
        Machine.Outcome outcome = run(context, machine, "podman", Duration.ofSeconds(30), argv);
        if (!outcome.succeeded())
            return Result.err(ProblemCatalogUtil.lampNotWritable(step.path(),
                    "could not hand " + step.path() + " to the sandbox's infra user")
                    .withEvidence(evidenceOf(outcome, argv)));
        return Result.ok(step);
    }

    private static Result<Step> deleteContainerOwnedFiles(Context context, Machine machine, Step.DeleteContainerOwnedFiles step) {
        Tuple<String> argv = Tuple.of(String.class, "podman", "unshare", "rm", "-f");
        for (Path file : step.files()) argv = argv.add(file.toString());
        Machine.Outcome outcome = run(context, machine, "podman", Duration.ofSeconds(60), argv);
        if (outcome.succeeded()) return Result.ok(step);
        // Not fatal: the entrypoint deletes these files too, and checking that the sandbox's
        // sockets answer catches the case where neither worked.
        return Result.ok(step, Tuple.of(LampProblem.class,
                ProblemCatalogUtil.internal("cleanup", "could not delete files " + step.reason() + ": "
                        + outcome.errorOutput().trim())));
    }

    /// Deletes a directory tree that this user only partly owns.
    ///
    /// First with `podman unshare rm -rf`, which can delete the infra user's files (the
    /// infra sockets and the recordings). A plain `rm -rf` fails on those with "Permission
    /// denied".
    ///
    /// Then with a plain delete for whatever is left. That covers a machine without podman, where
    /// a lamp that never ran contains only this user's files.
    private static Result<Step> removeTree(Context context, Machine machine, Step.RemoveTree step) {
        if (!FilesystemUtil.exists(step.path())) return Result.ok(step);
        Machine.Outcome outcome = run(context, machine, "podman", Duration.ofMinutes(2), Tuple.of(String.class,
                "podman", "unshare", "rm", "-rf", step.path().toString()));
        if (outcome.succeeded() && !FilesystemUtil.exists(step.path())) return Result.ok(step);

        Tuple<Path> survivors = FilesystemUtil.deleteTree(step.path());
        if (survivors.isEmpty()) return Result.ok(step);
        return Result.err(ProblemCatalogUtil.lampNotRemoved(survivors.first(), outcome instanceof Machine.Outcome.NotFound
                ? "podman is not installed, so the files owned by the sandbox's own users are out of reach"
                : outcome.errorOutput().strip().isBlank()
                    ? "it is owned by another user"
                    : outcome.errorOutput().strip()));
    }

    /// Shielded from Ctrl-C, because it is the cleanup a Ctrl-C asks for: a second press must
    /// not be what leaves the container behind.
    private static Result<Step> removeContainer(Context context, Machine machine, Step.RemoveContainer step) {
        Tuple<String> argv = Tuple.of(String.class, "podman", "rm", "-f", step.name().value());
        context.sink().accept(new LampEvent.Output("podman", "$ " + String.join(" ", argv)));
        Machine.Outcome outcome = machine.run(Machine.Command.of(argv).withTimeout(Duration.ofMinutes(2))
                .labelled("podman").shieldedFromSignals());
        if (outcome.succeeded()) return Result.ok(step);
        return Result.err(ProblemCatalogUtil.internal("podman rm -f " + step.name().value(),
                outcome.errorOutput().trim()).withEvidence(evidenceOf(outcome, argv)));
    }

    private static Result<Step> podman(Context context, Machine machine, Step step, String... arguments) {
        Tuple<String> argv = Tuple.of(String.class, "podman").addAll(arguments);
        Machine.Outcome outcome = run(context, machine, "podman", Duration.ofMinutes(2), argv);
        if (outcome.succeeded()) return Result.ok(step);
        return Result.err(ProblemCatalogUtil.internal("podman " + String.join(" ", arguments),
                outcome.errorOutput().trim()).withEvidence(evidenceOf(outcome, argv)));
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private static Machine.Outcome run(Context context, Machine machine, String tag, Duration timeout, String... argv) {
        return run(context, machine, tag, timeout, Tuple.of(String.class, argv));
    }

    /// Like [#run(Context,Machine,String,Duration,Tuple)], but reports each output line as it is printed.
    private static Machine.Outcome runStreaming(Context context, Machine machine, String tag, Duration timeout, Tuple<String> argv) {
        return runStreaming(context, machine, tag, timeout, argv, line -> {});
    }

    /// Like [#runStreaming(Context,Machine,String,Duration,Tuple)], and also passes each line to `alsoEachLine`.
    private static Machine.Outcome runStreaming(Context context, Machine machine, String tag, Duration timeout, Tuple<String> argv,
                                         Consumer<String> alsoEachLine) {
        Machine.Command command = new Machine.Command(argv,
                Association.between(String.class, String.class),
                Optional.empty(), timeout, tag, false);
        context.sink().accept(new LampEvent.Output(tag, "$ " + redacted(command)));
        // Standard output and standard error arrive on two threads; report one line at a time.
        Object oneAtATime = new Object();
        return machine.run(command, line -> {
            synchronized (oneAtATime) {
                context.sink().accept(new LampEvent.Output(tag, line));
                alsoEachLine.accept(line);
            }
        });
    }

    private static Machine.Outcome run(Context context, Machine machine, String tag, Duration timeout, Tuple<String> argv) {
        Machine.Command command = new Machine.Command(argv,
                Association.between(String.class, String.class),
                Optional.empty(), timeout, tag, false);
        context.sink().accept(new LampEvent.Output(tag, "$ " + redacted(command)));
        Machine.Outcome outcome = machine.run(command);
        for (String line : outcome.errorOutput().split("\n", -1))
            if (!line.isBlank()) context.sink().accept(new LampEvent.Output(tag, line));
        return outcome;
    }

    /// Masks anything that looks like a credential before a command line is reported.
    private static String redacted(Machine.Command command) {
        StringBuilder out = new StringBuilder();
        for (String token : command.argv())
            out.append(out.isEmpty() ? "" : " ").append(looksSecret(token) ? "***" : token);
        for (Pair<String, String> variable : command.environment())
            if (looksSecret(variable.first()))
                out.append(' ').append(variable.first()).append("=***");
        return out.toString();
    }

    private static boolean looksSecret(String text) {
        String upper = text.toUpperCase(Locale.ROOT);
        return upper.contains("KEY=") || upper.contains("TOKEN") || upper.contains("PASSWORD")
            || upper.endsWith("_KEY");
    }

    private static LampProblem.Evidence.Command evidenceOf(Machine.Outcome outcome, String... argv) {
        return evidenceOf(outcome, Tuple.of(String.class, argv));
    }

    private static LampProblem.Evidence.Command evidenceOf(Machine.Outcome outcome, Tuple<String> argv) {
        return new LampProblem.Evidence.Command(argv, outcome.exitCode(),
                tail(outcome.errorOutput(), 10), Duration.ZERO);
    }

    private static String tail(String text, int lines) {
        String[] all = text.split("\n", -1);
        int from = Math.max(0, all.length - lines);
        StringBuilder out = new StringBuilder();
        for (int i = from; i < all.length; i++)
            out.append(out.isEmpty() ? "" : "\n").append(all[i]);
        return out.toString();
    }
}
