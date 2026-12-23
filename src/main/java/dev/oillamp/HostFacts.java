package dev.oillamp;

import java.nio.file.Path;
import java.util.Optional;

import dev.cli.LampProblem;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Everything oillamp learned about the host, gathered by [HostProbeUtil].
///
/// This is the only input to [HostPlanUtil]. A check that fails is recorded as a fact (an
/// empty `Optional`, a `Fails` case) rather than thrown, so one broken check does not
/// hide the others.
record HostFacts(
    OsRelease os,
    UserInfo user,
    // $XDG_RUNTIME_DIR, or where it would be; see HostProbeUtil.runtimeDirectory.
    Path runtimeDirectory,
    GraphicalSession session,
    // Only the packages oillamp requires, not everything on the system.
    ValueSet<String> installedPackages,
    // The missing ones among them that the repositories offer, with their versions. Empty where
    // oillamp could not tell, which it treats as "all of them are offered".
    Optional<Association<String, String>> offeredPackages,
    SubIdFacts subIds,
    Optional<PodmanFacts> podman,
    // The command podman gave no usable answer to; there whenever `podman` is empty.
    Optional<LampProblem.Evidence.Command> podmanSilence,
    UserNameSpaceFacts userns,
    boolean selinuxEnabled,
    Tuple<TerminalCandidate> terminals,
    GpuFacts gpu,
    int cpuCount,
    RootAccess rootAccess,
    String fileSystemTypeOfLamp
) {
    HostFacts {
        if (cpuCount < 1)
            throw new IllegalArgumentException("A host has at least one CPU, got: " + cpuCount);
    }

    boolean isLinux()  { return os.isLinux(); }
    boolean hasGraphicalSession() { return !(session instanceof GraphicalSession.None); }
}
