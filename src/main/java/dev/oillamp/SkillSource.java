package dev.oillamp;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import sprouts.Tuple;

/// One `[[skills]]` entry: a git repository, or a folder on this machine, whose skills the agent's harnesses get at every start.
///
/// A skill is a directory with a `SKILL.md`, which a harness such as pi or opencode offers to the
/// model. [SkillPullUtil] fetches the repository on the host, with the user's own access to it,
/// and hands the sandbox only the skills' files. A folder it copies from as it is, without git: the
/// user keeps it up to date.
///
/// What makes an entry wrong is said here once, for the loader and for the constructor alike.
///
/// @param pullFrom the repository's address, as `git fetch` takes it, or the folder's path, absolute
///                 or below `~/`
/// @param ref      the branch, tag or full commit id to pull; empty for the repository's default branch,
///                 and always for a folder
/// @param include  which skills to take, by name, with `*` for any characters and `?` for one
record SkillSource(String pullFrom, String ref, Tuple<String> include) {

    /// Every skill of the repository.
    static final Tuple<String> EVERYTHING = Tuple.of(String.class, "*");

    private static final Pattern SCP_LIKE = Pattern.compile("(?:[A-Za-z0-9._-]+@)?[A-Za-z0-9][A-Za-z0-9._-]*:[^:].*");
    private static final Pattern REF = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._/@+-]*");

    SkillSource {
        Optional<String> wrong = pullFromProblem(pullFrom).or(() -> refProblem(pullFrom, ref)).or(() -> includeProblem(include));
        if (wrong.isPresent()) throw new IllegalArgumentException("skills from " + pullFrom + ": " + wrong.get());
    }

    /// Whether the skills come from a folder on this machine rather than through git.
    boolean isFolder() { return isPath(pullFrom); }

    /// The folder, with `~` as `home`. Only for a source that [is one][#isFolder()].
    Path folder(Path home) {
        return pullFrom.startsWith("~/") ? home.resolve(pullFrom.substring(2)).normalize() : Path.of(pullFrom).normalize();
    }

    private static boolean isPath(String text) { return text.startsWith("/") || text.startsWith("~"); }

    /// What to call the source, and the skill in it when it is itself one: the folder's name, or
    /// the last part of the address without `.git`, such as `lampskills`. Never empty, `.` or `..`, since it can become
    /// a directory's name.
    String name(Path home) {
        if (!isFolder()) return lastPart(pullFrom);
        String path = folder(home).toString();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String lastPart(String address) {
        String path = address.replaceAll("/+$", "").replaceAll("/\\.git$", "").replaceAll("\\.git$", "").replaceAll("/+$", "");
        return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf(':')) + 1);
    }

    /// The directory the pulled repository is kept in. It depends on the address and on `ref`, so a
    /// copy of one branch is never taken for another when the repository cannot be reached.
    String directoryName() {
        return UUID.nameUUIDFromBytes((pullFrom + "\n" + ref).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /// Whether `pattern`, one of [#include], takes the skill called `skill`.
    static boolean matches(String pattern, String skill) {
        StringBuilder regex = new StringBuilder();
        for (char c : pattern.toCharArray())
            regex.append(c == '*' ? ".*" : c == '?' ? "." : Pattern.quote(String.valueOf(c)));
        return Pattern.matches(regex.toString(), skill);
    }

    /// Why `text` cannot be the address of a skills repository, or empty if it can. Only the
    /// transports below: git has others, such as `ext::`, which run a command.
    static Optional<String> pullFromProblem(String text) {
        if (isPath(text)) return pathProblem(text);
        Optional<String> expected = Optional.of("expected the address of a git repository, such as "
                + "\"git@gitlab.example.com:tools/lampskills.git\", or a folder on this machine, such as \"~/lampskills\"");
        if (text.isEmpty() || text.startsWith("-") || text.chars().anyMatch(c -> c <= 0x20 || c == 0x7F)) return expected;
        String name = lastPart(text);
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return expected;
        if (!text.contains("://")) return SCP_LIKE.matcher(text).matches() ? Optional.empty() : expected;
        URI address;
        try {
            address = new URI(text);
        } catch (URISyntaxException e) {
            return expected;
        }
        String scheme = Optional.ofNullable(address.getScheme()).orElse("").toLowerCase(Locale.ROOT);
        String path = Optional.ofNullable(address.getPath()).orElse("");
        // Not getHost(), which is empty for a host with an underscore, as an alias in ~/.ssh/config
        // may have.
        String authority = Optional.ofNullable(address.getRawAuthority()).orElse("");
        String user = authority.contains("@") ? authority.substring(0, authority.lastIndexOf('@')) : "";
        String host = authority.substring(authority.lastIndexOf('@') + 1);
        boolean usable = switch (scheme) {
            case "ssh", "https", "http" -> host.matches("[A-Za-z0-9\\[].*") && path.length() > 1;
            case "file" -> path.length() > 1;
            default -> false;
        };
        if (!usable) return expected;
        if (user.contains(":") || (!user.isEmpty() && scheme.startsWith("http"))
                || address.getRawQuery() != null || address.getRawFragment() != null)
            return Optional.of("a password or token in the address would be shown in messages and logs; "
                    + "use an ssh address, or git's credential helper");
        return Optional.empty();
    }

    /// Why `text` cannot be a folder of skills. Not `/` or the home directory itself, which would be
    /// searched for skills as a whole at every start.
    private static Optional<String> pathProblem(String text) {
        Optional<String> expected = Optional.of("expected the path of a folder of skills, such as \"~/lampskills\" "
                + "or \"/srv/lampskills\", and not the whole home directory or \"/\"");
        if (text.startsWith("~") && !text.startsWith("~/")) return expected;
        if (text.chars().anyMatch(c -> c < 0x20 || c == 0x7F)) return expected;
        Path path = Path.of(text.startsWith("~/") ? "/" + text.substring(1) : text).normalize();
        return path.getNameCount() == 0 || path.toString().equals("/") ? expected : Optional.empty();
    }

    /// Why `text` cannot name what to pull from `pullFrom`, or empty if it can. Empty means the
    /// default branch, or the folder as it is.
    static Optional<String> refProblem(String pullFrom, String text) {
        if (isPath(pullFrom) && !text.isEmpty())
            return Optional.of("a folder is used as it is; check out the branch you want there, "
                    + "or write its address as \"file://…\" to pull from it with git");
        return text.isEmpty() || (REF.matcher(text).matches() && !text.contains("..")) ? Optional.empty()
                : Optional.of("expected a branch, a tag or a full commit id, such as \"main\"");
    }

    /// Why `patterns` cannot choose skills, or empty if they can.
    static Optional<String> includeProblem(Tuple<String> patterns) {
        if (patterns.isEmpty())
            return Optional.of("expected at least one skill name, such as [\"java-*\"]; "
                    + "leave include out for every skill, or the entry out for none");
        return patterns.any(pattern -> pattern.isBlank() || pattern.contains("/"))
                ? Optional.of("expected names of skills, such as \"java-*\", not paths") : Optional.empty();
    }
}
