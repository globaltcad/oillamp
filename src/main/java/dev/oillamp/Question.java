package dev.oillamp;

import java.time.Duration;

/// Something the session asks the person, who answers yes or no.
///
/// A question arrives on the session's event queue, and [SessionMachine] decides whether it can
/// be asked: one at a time, and only while the session runs. The supervisor gives it an id, shows
/// it to the person as a public event with that id, and the person answers by the id. Its
/// [#text()] is what the person is shown, and how the supervisor keeps the same question from
/// being asked twice at once.
sealed interface Question {

    /// How long the person has to answer. No answer is a no.
    Duration PATIENCE = Duration.ofSeconds(60);

    /// What the person is shown.
    String text();

    /// The question on one line, cut to a length, for a remark or a log line that only recalls it.
    /// [#text()] is the agent's words, as it wrote them: it can have many lines, and characters
    /// that steer a terminal.
    default String recalled() { return UntrustedTextUtil.oneLine(text(), 120); }

    /// Where the session's remark about the answer belongs, such as `host access`.
    default String area() {
        return switch (this) {
            case HostRequest ignored -> "host access";
            case PublishPort ignored -> "web";
        };
    }

    /// A host request the checker allowed that the person must allow too.
    ///
    /// @param run  the run the request came from, or empty when the agent asked outside one
    /// @param tool the tool, such as `host_bash`
    /// @param what what is about to happen, in words, and where
    record HostRequest(String run, String tool, String what) implements Question {
        @Override public String text() { return what; }
    }

    /// Whether a port the agent started listening on in the sandbox may be published to this
    /// machine's browser, with `web.publish = "ask"`.
    ///
    /// @param sandboxPort the port inside the sandbox
    /// @param program     the command line of the program that listens on it, fit to show on one
    ///                    line, or empty when it is not known
    record PublishPort(int sandboxPort, String program) implements Question {
        @Override public String text() {
            return "publish port " + sandboxPort + (program.isEmpty() ? "" : " (" + program + ")")
                 + " from the sandbox to this machine's browser";
        }
    }
}
