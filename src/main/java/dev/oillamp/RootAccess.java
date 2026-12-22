package dev.oillamp;

import sprouts.Tuple;

/// How oillamp can run a command as root on this machine, if at all. Installing the host
/// packages and adding a subordinate id range both need it; without it they are reported
/// (`OIL-PKG-002`) instead of carried out. A dry run plans them either way, because it only
/// describes what would be done.
sealed interface RootAccess {

    /// `sudo` works: `sudo -n true` succeeded, or a person at the terminal can type the password.
    ///
    /// @param asksForPassword whether sudo needs that password, because `sudo -n true` failed
    record Sudo(boolean asksForPassword) implements RootAccess {}

    /// `pkexec` asks for the password in a window of the desktop session. Used only where sudo
    /// needs a password and there is no terminal to type it into, as when a desktop application
    /// such as Genies started oillamp. Exits with 126 when the person closes that window.
    record Pkexec() implements RootAccess {}

    /// oillamp has no way to become root here, for the given reason.
    record Unavailable(String reason) implements RootAccess {}

    /// Whether running a command as root makes sudo or pkexec ask the user for a password.
    default boolean asksForPassword() {
        return switch (this) {
            case Sudo sudo     -> sudo.asksForPassword();
            case Pkexec _      -> true;
            case Unavailable _ -> false;
        };
    }

    /// The command line with which a person at a terminal runs `command` as root.
    static Tuple<String> typed(Tuple<String> command) {
        return Tuple.of(String.class, "sudo").addAll(command);
    }

    /// The command line that runs `command` as root. Where there is no way to do so, it is the
    /// command a person would type at a terminal, which is what a dry run shows.
    default Tuple<String> asRoot(Tuple<String> command) {
        return switch (this) {
            case Sudo _, Unavailable _ -> typed(command);
            case Pkexec _              -> Tuple.of(String.class, "pkexec").addAll(command);
        };
    }
}
