package dev.lamp;

import java.util.Optional;

/// The process exit codes. Scripts depend on them, so a code's meaning never changes: `4`
/// always means "that lamp is busy": a session runs on it, or one is starting or ending there,
/// or another oillamp command is changing it.
///
/// [LampFailedException#status()] and [Lamp#exitStatus()] report one, so that an application acts on how
/// an engine process ended by name rather than by number. A script reads the same codes from
/// `oillamp`.
public enum LampExitStatus {
    /// Success, or a session that ended cleanly.
    SUCCESS(0),
    /// Any `ERROR` problem not covered by a more specific code below.
    ERROR(1),
    /// The command line or the configuration was wrong.
    USAGE(2),
    /// Host prerequisites are missing and oillamp was not allowed to install them.
    PREREQUISITES_MISSING(3),
    /// Another session or oillamp command holds this lamp — `OIL-LOCK-001`.
    LAMP_BUSY(4),
    /// The container or the session itself failed.
    SESSION_FAILED(5),
    /// The session never ran: the user interrupted it, or the application that started it went
    /// away, while it was starting.
    INTERRUPTED(130);

    private final int code;

    LampExitStatus(int code) { this.code = code; }

    public int code() { return code; }

    /// The status an oillamp process meant by exiting with `code`, or empty for a code oillamp
    /// never uses, such as a Java runtime that could not start.
    public static Optional<LampExitStatus> ofCode(int code) {
        for (LampExitStatus status : values())
            if (status.code == code) return Optional.of(status);
        return Optional.empty();
    }

    public boolean isSuccess() { return this == SUCCESS; }
}
