package dev.oillamp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

import dev.cli.LampEvent;
import dev.cli.LampProblem;

import sprouts.Association;
import sprouts.Tuple;

/// Pulls the skills of the lamp's `[[skills]]` repositories as a session starts.
///
/// git runs on the host, as the user, so it has the user's own access to a private repository: the
/// ssh key, the ssh agent and `~/.ssh/config`. None of that enters the sandbox, which gets only the
/// skills' files, in [LampLayout#pulledSkills()], attached read-only. The directory is filled anew
/// at each start, so a skill that is gone from its repository is gone from the lamp too.
///
/// An entry can name a folder on this machine instead, which the user keeps up to date. Its skills
/// are copied as they are on disk, committed or not.
///
/// Nothing here stops a session. Each repository is kept in [LampLayout#skillRepositories()], and
/// one that cannot be reached is a warning, with the skills taken from what was pulled last.
final class SkillPullUtil {

    private SkillPullUtil() {}

    /// Where the harnesses find the skills in the sandbox, below the read-only session directory.
    static final String IN_SANDBOX = "/oillamp/session/skills";

    /// How long one git command may take. A start must not wait for a network that is not there.
    private static final Duration FETCH_TIMEOUT = Duration.ofSeconds(30);

    /// The end of the name of a kept repository while a newer one takes its place.
    private static final String OLD = ".old";

    /// What was pulled, in a kept repository.
    private static final String PULLED = "refs/oillamp/pulled";

    /// Fills the lamp's skills directory from `sources`. When two have a skill of the same name,
    /// the later one's is used: the lamp's own entries come after those of the user-wide file.
    ///
    /// @param home the user's home directory, which `~` stands for
    static void pull(Machine machine, Context context, LampLayout layout, Path home, Tuple<SkillSource> sources) {
        if (context.dryRun()) {
            for (SkillSource source : sources)
                context.sink().accept(new LampEvent.Info("skills", (source.isFolder() ? "would copy skills from " : "would pull skills from ") + source.pullFrom()));
            return;
        }
        try {
            empty(layout.pulledSkills());
            forgetUnlisted(layout.skillRepositories(), sources);
        } catch (IOException e) {
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.skillsNotWritten(
                    layout.pulledSkills(), ProblemCatalogUtil.reason(e))));
            return;
        }
        Association<String, String> environment = sources.any(source -> !source.isFolder())
                ? environment(machine) : Association.between(String.class, String.class);
        for (SkillSource source : sources) {
            if (source.isFolder()) {
                copy(context, layout, source, home);
                continue;
            }
            try {
                pull(machine, context, layout, source, source.name(home), environment);
            } catch (IOException e) {
                context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.skillsNotWritten(
                        layout.pulledSkills(), ProblemCatalogUtil.reason(e))));
            }
        }
    }

    /// Takes the skills of a folder. Nothing is kept of an earlier start: a folder that is gone was
    /// moved or mistyped, and is not out of reach for a while as a server is.
    private static void copy(Context context, LampLayout layout, SkillSource source, Path home) {
        Path named = source.folder(home);
        try {
            // The folder itself may be a link the user made, and is followed. Links in it are not.
            Path folder = FilesystemUtil.realDirectory(named);
            if (FilesystemUtil.realDirectory(home).startsWith(folder))
                throw new IOException("it holds the whole home directory, which would be searched at every start");
            // The agent must not choose, through its own home, what is copied on the host.
            Path lamp = FilesystemUtil.realDirectory(layout.root());
            if (folder.startsWith(lamp) || lamp.startsWith(folder))
                throw new IOException("the lamp is in it, or it is in the lamp, where the agent could change it");
            take(context, layout.pulledSkills(), source, source.name(home), "", folder);
        } catch (IOException e) {
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.skillsFolderNotRead(
                    named, ProblemCatalogUtil.reason(e))));
        }
    }

    private static void pull(Machine machine, Context context, LampLayout layout, SkillSource source,
                             String name, Association<String, String> environment) throws IOException {
        Path repository = layout.skillRepositories().resolve(source.directoryName());
        Path files = layout.skillRepositories().resolve(source.directoryName() + ".files");
        Git git = new Git(machine, repository, environment);

        Optional<LampProblem.Evidence> failure = fetch(git, source);
        String commit = git.run("rev-parse", "--short", "--verify", "--quiet", PULLED + "^{commit}").output().strip();
        if (failure.isPresent())
            context.sink().accept(new LampEvent.Warning(
                    ProblemCatalogUtil.skillsNotPulled(source, commit, failure.get())));
        if (commit.isEmpty()) return;

        empty(files);
        try {
            Optional<LampProblem.Evidence> unreadable = git.failureOf("read-tree", PULLED + "^{commit}")
                    .or(() -> git.failureOf("--work-tree=" + files, "checkout-index", "--all", "--force"));
            if (unreadable.isPresent()) {
                context.sink().accept(new LampEvent.Warning(
                        ProblemCatalogUtil.skillsNotPulled(source, "", unreadable.get())));
                return;
            }
            take(context, layout.pulledSkills(), source, name,
                    " at " + commit + (failure.isPresent() ? ", pulled earlier" : ""), files);
        } finally {
            FilesystemUtil.deleteTree(files);
        }
    }

    /// Pulls into a new repository, which replaces the kept one once it is complete, or says why it
    /// could not. A git that is stopped while it works leaves lock files behind, and later ones
    /// refuse to go on; so nothing is ever fetched into a repository from an earlier start. With
    /// one commit in each, that costs little.
    private static Optional<LampProblem.Evidence> fetch(Git kept, SkillSource source) throws IOException {
        Path fresh = kept.repository().resolveSibling(source.directoryName() + ".new");
        empty(fresh);
        try {
            Git git = new Git(kept.machine(), fresh, kept.environment());
            Optional<LampProblem.Evidence> failure = git.failureOf("init", "--quiet", "--bare", "--template=")
                    .or(() -> git.failureOf("fetch", "--quiet", "--depth=1", "--no-tags", "--no-recurse-submodules", "--",
                            source.pullFrom(), "+" + (source.ref().isEmpty() ? "HEAD" : source.ref()) + ":" + PULLED));
            if (failure.isPresent()) return failure;
            // Moved aside first: an oillamp that is killed here still has one of the two.
            Path old = kept.repository().resolveSibling(source.directoryName() + OLD);
            delete(old);
            if (FilesystemUtil.exists(kept.repository())) FilesystemUtil.move(kept.repository(), old);
            FilesystemUtil.move(fresh, kept.repository());
            delete(old);
            return Optional.empty();
        } finally {
            FilesystemUtil.deleteTree(fresh);
        }
    }

    /// Copies the skills that `source` includes from `files` into `skills`, and says which.
    ///
    /// A skill that cannot be read is left out whole, with a warning, and the others are still taken.
    ///
    /// @param name    what to call the source
    /// @param version which state of the source these are, for the message; may be empty
    private static void take(Context context, Path skills, SkillSource source, String name, String version,
                             Path files)
            throws IOException {
        SortedMap<String, Path> found = skillsIn(context, files, name);
        Tuple<String> unmatched = source.include()
                .removeIf(pattern -> found.keySet().stream().anyMatch(skill -> SkillSource.matches(pattern, skill)));
        if (!unmatched.isEmpty())
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.skillsNotFound(source, unmatched,
                    Tuple.of(String.class, found.keySet()))));

        Tuple<String> taken = Tuple.of(String.class);
        for (Map.Entry<String, Path> skill : found.entrySet()) {
            if (!source.include().any(pattern -> SkillSource.matches(pattern, skill.getKey()))) continue;
            Path target = skills.resolve(skill.getKey()).normalize();
            // What is at the target is deleted, so it must be a directory of its own in `skills`,
            // whatever the name is.
            if (!skills.normalize().equals(target.getParent()))
                throw new IOException("\"" + skill.getKey() + "\" cannot name a skill");
            if (FilesystemUtil.exists(target)) {
                context.sink().accept(new LampEvent.Info("skills", "more than one entry has the skill "
                        + skill.getKey() + "; using the one from " + name));
                delete(target);
            }
            try {
                FilesystemUtil.copyTree(skill.getValue(), target);
            } catch (IOException e) {
                delete(target);
                context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.skillsFolderNotRead(
                        skill.getValue(), ProblemCatalogUtil.reason(e))));
                continue;
            }
            taken = taken.add(skill.getKey());
        }
        if (taken.isEmpty()) return;
        context.sink().accept(new LampEvent.Ok("skills", taken.size() + (taken.size() == 1 ? " skill" : " skills")
                + " from " + name + version + ": " + String.join(", ", taken)));
    }

    /// Every directory below `files` with a `SKILL.md`, by its name, wherever the repository keeps
    /// its skills. What is below a skill belongs to it. A repository that is itself one skill goes
    /// by the repository's name. Of two with the same name, the one first in the alphabet by its
    /// path counts. A name with a character that could change what a terminal shows is passed over,
    /// and said.
    private static SortedMap<String, Path> skillsIn(Context context, Path files, String sourceName) throws IOException {
        SortedMap<String, Path> found = new TreeMap<>();
        for (Path directory : FilesystemUtil.directoriesHolding(files, "SKILL.md")) {
            String name = directory.equals(files) ? sourceName : directory.getFileName().toString();
            if (UntrustedTextUtil.printable(name).equals(name)) found.putIfAbsent(name, directory);
            else context.sink().accept(new LampEvent.Info("skills", "left out the skill \"" + UntrustedTextUtil.withCodes(name)
                    + "\" from " + sourceName + ": its name has characters that do not show"));
        }
        return found;
    }

    /// Deletes the kept repositories that no entry lists any more, and puts back one that an oillamp
    /// killed while it replaced it had moved aside.
    private static void forgetUnlisted(Path repositories, Tuple<SkillSource> sources) throws IOException {
        if (!FilesystemUtil.exists(repositories)) return;
        for (SkillSource source : sources) {
            Path kept = repositories.resolve(source.directoryName());
            Path old = repositories.resolve(source.directoryName() + OLD);
            if (!FilesystemUtil.exists(kept) && FilesystemUtil.exists(old)) FilesystemUtil.move(old, kept);
        }
        for (String name : FilesystemUtil.list(repositories).entries())
            if (!sources.any(source -> source.directoryName().equals(name)))
                FilesystemUtil.deleteTree(repositories.resolve(name));
    }

    /// Makes `directory` an empty directory, whatever was there.
    private static void empty(Path directory) throws IOException {
        delete(directory);
        FilesystemUtil.createDirectories(directory, PosixMode.PUBLIC_DIR);
    }

    /// Deletes a directory whole, or fails: what stayed would be taken for what was pulled now.
    private static void delete(Path directory) throws IOException {
        Tuple<Path> survivors = FilesystemUtil.deleteTree(directory);
        if (!survivors.isEmpty()) throw new IOException("could not delete " + survivors.first());
    }

    /// The environment that keeps git from ever asking anything: a start may have no one in front
    /// of it. An ssh key whose passphrase the ssh agent does not hold then fails at once.
    private static Association<String, String> environment(Machine machine) {
        // The user's own ssh command, if they set one, with the options added that ask nothing.
        String ssh = machine.environmentVariable("GIT_SSH_COMMAND").filter(command -> !command.isBlank())
                .or(() -> Optional.of(machine.run(Machine.Command.of(
                        "git", "config", "--global", "--includes", "--get", "core.sshCommand")))
                        .filter(Machine.Outcome::succeeded).map(outcome -> outcome.output().strip())
                        .filter(command -> !command.isEmpty()))
                // git's older setting: a program's path, not a command line.
                .or(() -> machine.environmentVariable("GIT_SSH").filter(program -> !program.isBlank())
                        .map(program -> "'" + program.replace("'", "'\\''") + "'"))
                .orElse("ssh");
        return Association.between(String.class, String.class)
                .put("GIT_SSH_COMMAND", ssh + " -o BatchMode=yes -o ConnectTimeout=10")
                .put("GIT_TERMINAL_PROMPT", "0")
                .put("GIT_ASKPASS", "")
                .put("SSH_ASKPASS_REQUIRE", "never")
                .put("GCM_INTERACTIVE", "never")
                .put("GIT_ALLOW_PROTOCOL", "ssh:https:http:file")
                .put("GIT_LFS_SKIP_SMUDGE", "1");
    }

    /// git, on one kept repository.
    private record Git(Machine machine, Path repository, Association<String, String> environment) {

        Machine.Outcome run(String... arguments) {
            return machine.run(Machine.Command.of(argv(arguments))
                    .withEnvironment(environment.put("GIT_INDEX_FILE", repository.resolve("index").toString()))
                    .withTimeout(FETCH_TIMEOUT));
        }

        /// Without hooks, and with a symbolic link in the repository written as a small text file: a
        /// link could otherwise point anywhere on the host.
        private Tuple<String> argv(String... arguments) {
            return Tuple.of(String.class, "git", "--git-dir=" + repository,
                    "-c", "core.hooksPath=/dev/null", "-c", "core.symlinks=false", "-c", "gc.auto=0")
                    .addAll(Tuple.of(String.class, arguments));
        }

        /// Runs git, and says how it failed; empty when it did not.
        Optional<LampProblem.Evidence> failureOf(String... arguments) {
            Machine.Outcome outcome = run(arguments);
            if (outcome.succeeded()) return Optional.empty();
            Duration took = outcome instanceof Machine.Outcome.Finished finished ? finished.took() : Duration.ZERO;
            return Optional.of(new LampProblem.Evidence.Command(argv(arguments), outcome.exitCode(),
                    // It repeats what the server says, such as its greeting.
                    String.join("\n", outcome.errorOutput().lines().map(UntrustedTextUtil::printable).toList()), took));
        }
    }
}
