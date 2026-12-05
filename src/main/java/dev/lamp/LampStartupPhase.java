package dev.lamp;

/// A stage of starting a lamp, as [LampEvent.PhaseStarted] and [LampEvent.PhaseFinished] report
/// it, once each, around all of the stage's work. `oillamp at` and [LampDirectory#start] go through
/// all four, in this order. `oillamp update` reports [#HOST_CHECKUP] and [#IMAGE_PREPARATION], and
/// `oillamp doctor` [#HOST_CHECKUP]. Commands that start nothing, such as `oillamp remove`, report
/// no phase.
public enum LampStartupPhase {
    /// Check and repair the host itself: packages, subuid ranges, a working rootless podman.
    HOST_CHECKUP,
    /// Create or load the lamp: config, identity, lock, keys, per-session files.
    LAMP_DIR_PREPARATION,
    /// Make sure a sandbox image matching the current configuration exists.
    IMAGE_PREPARATION,
    /// Start the container, the relays and the windows, then supervise.
    SANDBOX_LAUNCH
}
