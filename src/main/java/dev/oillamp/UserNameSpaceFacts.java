package dev.oillamp;

import dev.cli.LampProblem;

/// Whether rootless podman can create user namespaces on this host, found by running
/// `podman unshare true`.
///
/// This is tested by running the command rather than by checking versions, because on Ubuntu
/// 23.10 and newer an AppArmor setting can block user namespaces even for an up-to-date podman.
/// That is the most likely reason oillamp fails to start on a current Ubuntu, so [Fails]
/// records whether AppArmor is the cause (`OIL-PODMAN-004`) or not (`OIL-PODMAN-003`). A podman that did not finish in time says nothing
/// about user namespaces, so [Unanswered] is reported as a podman that does not respond
/// (`OIL-PODMAN-005`).
sealed interface UserNameSpaceFacts {
    record Works() implements UserNameSpaceFacts {}
    record Fails(LampProblem.Evidence.Command evidence, boolean apparmorRestricted) implements UserNameSpaceFacts {}
    record Unanswered(LampProblem.Evidence.Command evidence) implements UserNameSpaceFacts {}
}
