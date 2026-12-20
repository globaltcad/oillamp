package dev.agui;

/// Why a run is refused with `409`, for programs. The text of the answer says the same to people,
/// and may be worded differently one day. AG-UI has no such reasons, so they are in a header of
/// oillamp's own, which other clients ignore.
enum Refusal {
    /// The agent works in the thread. The run can be sent again when it is done.
    BUSY,
    /// The run has `refuseOutdated`, and its history does not reach the thread's last message.
    OUTDATED,
    /// The agent waits for the result of a tool the client carries out, and the run has none.
    WAITING_FOR_TOOL,
    /// The run answers a tool call that has been answered already.
    ALREADY_ANSWERED,
    /// The history has a message of the agent's that the conversation does not have there.
    DIFFERENT_HISTORY,
    /// Another client watches the desktop. It can be watched once that client stops.
    DESKTOP_TAKEN;

    static final String HEADER = "Oillamp-Refusal";

    /// The header's value, such as `waiting-for-tool`.
    String code() { return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'); }
}
