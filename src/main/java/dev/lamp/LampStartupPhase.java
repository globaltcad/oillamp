package dev.lamp;

/// A stage of starting a lamp, as [LampEvent.PhaseStarted] and [LampEvent.PhaseFinished] report
/// it, once each, around all of the stage's work. `oillamp at` and [LampDirectory#start] go through
/// all four, in this order. `oillamp update` reports [#HOST] and [#IMAGE], and `oillamp doctor`
/// [#HOST]. Commands that start nothing, such as `oillamp remove`, report no phase.
public enum LampStartupPhase {
    /// Check and repair the host itself: packages, subuid ranges, a working rootless podman.
    HOST,
    /// Create or load the lamp: config, identity, lock, keys, per-session files.
    LAMP,
    /// Make sure a sandbox image matching the current configuration exists.
    IMAGE,
    /// Start the container, the relays and the windows, then supervise.
    SESSION
}
