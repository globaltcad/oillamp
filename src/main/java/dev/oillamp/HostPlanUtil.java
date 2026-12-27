package dev.oillamp;

import java.util.Optional;

import dev.cli.LampProblem;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Decides what has to be fixed on the host before a sandbox can run: packages to install, a
/// subordinate id range to add, or problems to report.
///
/// It is a pure function, so situations such as "a stock Ubuntu with nothing installed",
/// "Fedora" or "podman blocked by AppArmor" are tested without a virtual machine.
///
/// - **Every problem is collected**, not just the first. A user missing three packages and a
///   subordinate id range learns all of it in one run.
/// - **Podman is not checked while it is still to be installed.** After the fixes,
///   [CommandExecutionUtil.HostPhase] probes again and plans with [Options#afterFixes()], which plans
///   nothing and reports anything still wrong.
final class HostPlanUtil {

    private HostPlanUtil() {}

    /// How much oillamp is allowed to do, and how strict this pass is.
    ///
    /// @param installing               may oillamp change this machine, and if not, why not
    /// @param requiresGraphicalSession true for commands that open windows; false for `doctor`
    /// @param requiresTerminal         whether oillamp needs a terminal emulator for the shell
    /// @param requiresViewerPackage    whether to check for the desktop viewer package
    /// @param afterFixes               the second pass after the fixes: plan nothing, report everything still wrong
    /// @param willExecute              false for a dry run, where steps are only described
    record Options(Installing installing, boolean requiresGraphicalSession, boolean requiresTerminal,
                   boolean requiresViewerPackage, boolean afterFixes, boolean willExecute) {
        Options verifying() {
            return new Options(installing, requiresGraphicalSession, requiresTerminal, requiresViewerPackage, true, willExecute);
        }

        /// True only when oillamp may actually fix what it finds on this run.
        boolean mayInstall() {
            return installing.allowed();
        }
    }

    static Result<Plan> plan(HostFacts facts, Options options) {
        if (!facts.isLinux())
            return Result.err(ProblemCatalogUtil.hostNotLinux(facts.os().osName()));

        Tuple<LampProblem> problems = Tuple.of(LampProblem.class);
        Tuple<Step> steps = Tuple.of(Step.class);

        HostRequirements requirements = HostRequirements.forFamily(facts.os().family(), options.requiresViewerPackage());
        Optional<PackageManager> manager = facts.os().family().packageManager();
        if (manager.isEmpty())
            problems = problems.add(ProblemCatalogUtil.hostUnknownDistribution(facts.os().id(), requirements.packages()));

        if (options.requiresGraphicalSession() && !facts.hasGraphicalSession())
            problems = problems.add(ProblemCatalogUtil.hostNoGraphics(options.requiresTerminal()));

        // ── packages ───────────────────────────────────────────────────────────────────────
        // Without a package manager, the problem above already lists every package.
        Tuple<String> missing = manager.isEmpty() ? Tuple.of(String.class)
                : withoutUnofferedAlternatives(requirements.missingFrom(facts.installedPackages()), facts);
        // If podman is not installed at all, "podman not found" tells the user nothing they were
        // not just told. Report the missing package and leave it at that.
        boolean podmanIsAbsent = missing.contains("podman");
        Optional<String> offeredPodman = facts.offeredPackages().flatMap(offered -> offered.get("podman"));
        boolean offeredPodmanTooOld = podmanIsAbsent && offeredPodman.isPresent()
                && PodmanFacts.compareVersions(upstreamVersion(offeredPodman.get()), PodmanFacts.MINIMUM_VERSION) < 0;
        if (offeredPodmanTooOld) {
            // Nothing is installed: the podman that would arrive is one oillamp refuses anyway.
            problems = problems.add(ProblemCatalogUtil.offeredPodmanTooOld(
                    facts.os().prettyName(), offeredPodman.get(), PodmanFacts.MINIMUM_VERSION));
        } else if (!missing.isEmpty()) {
            if (!options.mayInstall() || options.afterFixes()) {
                problems = problems.add(ProblemCatalogUtil.packagesMissing(
                        missing, typedInstallCommand(manager.get(), missing), options.installing()));
            } else if (options.willExecute() && facts.rootAccess() instanceof RootAccess.Unavailable none) {
                problems = problems.add(ProblemCatalogUtil.noSudo(none.reason()));
                problems = problems.add(ProblemCatalogUtil.packagesMissing(
                        missing, typedInstallCommand(manager.get(), missing), options.installing()));
            } else {
                steps = steps.add(installStep(requirements, manager.get(), missing, facts.rootAccess()));
            }
        }

        // ── subordinate id range ───────────────────────────────────────────────────────────
        if (facts.subIds() instanceof SubIdFacts.Missing gap) {
            if (!options.mayInstall() || options.afterFixes()) {
                problems = problems.add(ProblemCatalogUtil.hostNoSubIds(facts.user().name()));
            } else if (options.willExecute() && facts.rootAccess() instanceof RootAccess.Unavailable none) {
                if (problems.none(p -> p.code().equals(ProblemCatalogUtil.PKG_NO_SUDO)))
                    problems = problems.add(ProblemCatalogUtil.noSudo(none.reason()));
                problems = problems.add(ProblemCatalogUtil.hostNoSubIds(facts.user().name()));
            } else {
                IdRange block = SubIdRangeUtil.allocate(
                        gap.allocatedUidRanges().addAll(gap.allocatedGidRanges()), SubIdFacts.REQUIRED_SIZE);
                String range = block.asUsermodArgument();
                steps = steps.add(new Step.AddSubIds(facts.user().name(), block,
                        facts.rootAccess().asRoot(Tuple.of(String.class, "usermod",
                                "--add-subuids", range, "--add-subgids", range, facts.user().name()))));
                // podman caches the id map, so it has to be told the map changed.
                steps = steps.add(new Step.PodmanMigrate());
            }
        }

        // ── podman itself ──────────────────────────────────────────────────────────────────
        if (!podmanIsAbsent) {
            problems = problems.addAll(podmanProblems(facts));
        }

        // ── a terminal to put the shell in ─────────────────────────────────────────────────
        if (options.requiresTerminal() && facts.terminals().isEmpty())
            problems = problems.add(ProblemCatalogUtil.noTerminal(TerminalEmulatorUtil.supportedNames()));

        Tuple<LampProblem> errors = problems.retainIf(LampProblem::isError);
        if (!errors.isEmpty())
            return Result.err(problems);
        return Result.ok(Plan.of(steps), problems);
    }

    /// The upstream part of a distribution's package version: without an epoch such as `1:`, and
    /// without a suffix such as `+ds1-1ubuntu1`, `~rc1` or `-150500.1.1`, which
    /// [PodmanFacts#compareVersions] cannot read.
    static String upstreamVersion(String version) {
        String withoutEpoch = version.replaceFirst("^\\d+:", "");
        return withoutEpoch.split("[+~-]", 2)[0];
    }

    /// `slirp4netns` and `passt` are alternatives, each giving rootless podman a network while the
    /// image is built. A missing one that the repositories do not offer is left out as long as the
    /// other is installed or offered, so that the install does not fail on a package that does not
    /// exist there. So is `catatonit`: Red Hat Enterprise Linux and those built like it have no
    /// package of that name, and bring the program in podman's own. Where the offer is not known,
    /// nothing is left out.
    private static Tuple<String> withoutUnofferedAlternatives(Tuple<String> missing, HostFacts facts) {
        if (facts.offeredPackages().isEmpty()) return missing;
        Association<String, String> offered = facts.offeredPackages().get();
        Tuple<String> kept = Tuple.of(String.class);
        for (String pkg : missing) {
            String other = pkg.equals("passt") ? "slirp4netns" : pkg.equals("slirp4netns") ? "passt" : "";
            boolean otherWorks = facts.installedPackages().contains(other) || offered.get(other).isPresent();
            boolean broughtByPodman = pkg.equals("catatonit");
            boolean leftOut = offered.get(pkg).isEmpty() && (broughtByPodman || !other.isEmpty() && otherWorks);
            if (!leftOut) kept = kept.add(pkg);
        }
        return kept;
    }

    private static Tuple<LampProblem> podmanProblems(HostFacts facts) {
        Tuple<LampProblem> problems = Tuple.of(LampProblem.class);
        if (facts.userns() instanceof UserNameSpaceFacts.Fails failure) {
            problems = problems.add(failure.apparmorRestricted()
                    ? ProblemCatalogUtil.apparmorBlocked(failure.evidence())
                    : ProblemCatalogUtil.usernsBroken(failure.evidence()));
        }
        // Without user namespaces podman answers nothing, and that is then all there is to say.
        if (facts.podman().isEmpty())
            return problems.isEmpty() ? problems.add(ProblemCatalogUtil.podmanUnusable(facts.podmanSilence())) : problems;

        PodmanFacts podman = facts.podman().get();
        if (!podman.isAtLeastMinimum())
            problems = problems.add(ProblemCatalogUtil.podmanTooOld(podman.version(), PodmanFacts.MINIMUM_VERSION));
        if (!podman.rootless())
            problems = problems.add(ProblemCatalogUtil.podmanNotRootless(
                    "podman info reports host.security.rootless = false"));
        if (podman.copiesEveryLayer())
            problems = problems.add(ProblemCatalogUtil.podmanStorageSlow());

        if (facts.userns() instanceof UserNameSpaceFacts.Unanswered(var evidence))
            problems = problems.add(ProblemCatalogUtil.podmanUnusable(Optional.of(evidence)));
        return problems;
    }

    /// The install command for a person to type at a terminal.
    private static String typedInstallCommand(PackageManager manager, Tuple<String> missing) {
        return String.join(" ", RootAccess.typed(manager.install(missing)));
    }

    private static Step.InstallPackages installStep(HostRequirements requirements, PackageManager manager,
                                                    Tuple<String> missing, RootAccess root) {
        ValueSet<String> packages = ValueSet.of(String.class, missing);
        Association<String, String> reasons = Association.betweenSorted(String.class, String.class);
        for (String pkg : missing)
            reasons = reasons.put(pkg, requirements.reasons().get(pkg).orElse("required by oillamp"));
        return new Step.InstallPackages(manager, root.asRoot(manager.install(missing)), packages, reasons);
    }
}
