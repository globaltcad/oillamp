package dev.oillamp;

import dev.cli.CliCommand;

/// How the terminal shows what a command does, as the command line asks for it. Nothing here
/// changes what the command does, so no [CliCommand] holds it: [CliCommandParserUtil#parse] hands it back
/// beside the command, in [Parsed].
enum Presentation {
    /// `--verbose`: also the details, such as each command oillamp runs.
    VERBOSE,
    /// `--debug`: comes with [#VERBOSE], and currently does nothing more.
    DEBUG,
    /// `--embedded`: an application started oillamp and reads what it says. No windows open,
    /// events go to standard output as JSON lines, and a session or a follower ends when
    /// standard input closes.
    EMBEDDED
}
