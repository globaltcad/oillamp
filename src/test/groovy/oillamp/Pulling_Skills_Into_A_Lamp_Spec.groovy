package oillamp

import dev.lamp.Lamp
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit

@Title('Pulling skills into a lamp')
@Narrative('''
A skill is a directory with a `SKILL.md`: instructions, and perhaps scripts, that an agent harness
such as pi or opencode offers to the model for one kind of work. A team can keep its skills in a git
repository. A lamp lists such repositories under `[[skills]]` in `oillamp.toml`, and
`~/.config/oillamp/config.toml` can list some for every lamp. Each time a lamp starts, oillamp pulls
them and gives the skills to both harnesses.

```
 oillamp.toml                      host: `oillamp at <dir>`                sandbox
 ────────────                      ────────────────────────                ───────
 [[skills]]                        git fetch, as the user
 pull_from = "git@…/skills.git"      │
 ref       = "main"                  ▼
 include   = ["java-*"]            .oillamp/skill-repositories/   (never attached)
                                     │ the included skills
                                     ▼
                                   .oillamp/session/skills/  ──read-only──▶ /oillamp/session/skills
                                                                            listed by pi and opencode
```

**git runs on the host.** It uses the user's own ssh key and ssh agent. The sandbox gets the skills'
files, and nothing that gives access to the repository.

**The agent cannot change the pulled skills.** They are in the session directory, which the sandbox
has read-only, apart from `~/.genie/skills`, where the agent keeps the skills it writes itself.

**A repository that cannot be pulled does not stop the session.** oillamp warns with
`OIL-SKILLS-001`, and uses what it pulled from that repository last. git may not ask for a password
or a passphrase, since a session can start with no one there to answer.

**`pull_from` can also be a folder on the host**, for a user who updates it themselves. oillamp copies
its skills as they are on disk, without git.

The container in these scenarios is simulated. git is real, and pulls from repositories in the
scenario's temporary directory.
''')
@Subject(OilLamp)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Pulling_Skills_Into_A_Lamp_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Path lamp

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen', 'git') }
        lamp = host.lampPath()
    }

    def 'As a lamp starts, oillamp pulls every skill of a repository listed under `[[skills]]` into the directory that the sandbox has read-only at `/oillamp/session/skills`'() {
        reportInfo """
            Let's consider a team whose repository `lampskills` has the skill `review` at its top
            level, and the skill `java-style` further down, in `languages/`. A lamp's `oillamp.toml`
            names the repository's address as `pull_from`, and nothing else.

            oillamp takes every directory with a `SKILL.md`, wherever it is in the repository, and puts
            it under its own name into `.oillamp/session/skills`, with the files beside its
            `SKILL.md`. The sandbox has `.oillamp/session` read-only at `/oillamp/session`. The agent's
            guide, `~/AGENTS.md`, says where the skills are.
        """
        given: 'the repository `lampskills` with `review/SKILL.md`, `languages/java-style/SKILL.md` and a script beside the latter'
            var repository = repository('lampskills', [
                    'README.md'                          : 'Our skills',
                    'review/SKILL.md'                    : 'How we review',
                    'languages/java-style/SKILL.md'      : 'How we write Java',
                    'languages/java-style/bin/format.sh' : 'echo formatted'])

        and: 'a lamp that lists the repository'
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the session\'s skills directory holds the two skills, with the script'
            started.succeeded()
            pulledSkills() == ['java-style', 'review']
            Files.readString(pulled('review/SKILL.md')) == 'How we review'
            Files.readString(pulled('java-style/bin/format.sh')) == 'echo formatted'

        and: 'oillamp reports the skills it pulled, with the commit they are from'
            started.console().contains("2 skills from lampskills at ${commit(repository)}: java-style, review")

        and: 'the agent\'s guide names the directory in the sandbox'
            Files.readString(Lamp.agentHome(lamp).orElseThrow().resolve('AGENTS.md')).contains('/oillamp/session/skills')

        when: '`oillamp at <dir> --dry-run` plans the `podman run` command of the next start'
            var planned = host.oillamp.run('at', lamp.toString(), '--dry-run')

        then: 'the session directory is attached read-only'
            planned.stepDetails().any { it.startsWith('podman run') && it.contains("${lamp}/.oillamp/session:/oillamp/session:ro".toString()) }
    }

    def '`ref` chooses the branch that oillamp pulls, and `include` the skills it takes from it'() {
        reportInfo """
            Let's consider a repository whose branch `next` has a newer version of the skill
            `java-style` than its default branch, and also the skills `java-tests` and `python-style`.
            A lamp for a Java project tries out the newer Java skills: its entry has `ref = "next"` and
            `include = ["java-*"]`, where `*` stands for any characters.
        """
        given: 'a repository with `java-style` on its default branch, and three skills on the branch `next`'
            var repository = repository('lampskills', ['java-style/SKILL.md': 'old'])
            git(repository, 'checkout', '--quiet', '-b', 'next')
            commitFiles(repository, ['java-style/SKILL.md': 'new', 'java-tests/SKILL.md': 'new', 'python-style/SKILL.md': 'new'])
            git(repository, 'checkout', '--quiet', 'main')

        and: 'a lamp that lists the repository with `ref = "next"` and `include = ["java-*"]`'
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'\nref = 'next'\ninclude = ['java-*']"))

        when: '`oillamp at <dir>` runs'
            host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the two Java skills, as the branch `next` has them'
            pulledSkills() == ['java-style', 'java-tests']
            Files.readString(pulled('java-style/SKILL.md')) == 'new'
    }

    def 'Each start pulls the repository again, so changed skills are updated and deleted skills disappear, while the agent\'s own skills in `~/.genie/skills` stay'() {
        reportInfo """
            Skills change, and a team deletes those that turned out to be bad advice. A lamp that kept
            a deleted skill would go on following it. So each start fills the directory of pulled
            skills anew from what the repository holds then. The skills the agent wrote for itself are
            in another directory, `~/.genie/skills`, which pulling does not touch.
        """
        given: 'a repository with the skills `review` and `deploy`, and a lamp that has started with them'
            var repository = repository('lampskills', ['review/SKILL.md': 'first', 'deploy/SKILL.md': 'first'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            assert pulledSkills() == ['deploy', 'review']

        and: 'a skill the agent wrote in `~/.genie/skills/mine`'
            var own = Lamp.agentHome(lamp).orElseThrow().resolve('.genie/skills/mine/SKILL.md')
            Files.createDirectories(own.parent)
            Files.writeString(own, 'my own')

        and: 'a new commit that changes `review` and deletes `deploy`'
            git(repository, 'rm', '--quiet', '-r', 'deploy')
            commitFiles(repository, ['review/SKILL.md': 'second'])

        when: 'the lamp starts again'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'it has the changed `review`, and `deploy` is gone'
            pulledSkills() == ['review']
            Files.readString(pulled('review/SKILL.md')) == 'second'

        and: 'the agent\'s own skill is as the agent left it'
            Files.readString(own) == 'my own'

        when: 'the person removes the entry from `oillamp.toml`, and the lamp starts once more'
            host.givenConfig(lamp, 'schema_version = 1\n')
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has no pulled skills'
            pulledSkills() == []
    }

    def 'When a repository cannot be reached, the lamp starts all the same, with a warning and the skills it pulled from that repository last'() {
        reportInfo """
            A company's git server may only be reachable over its VPN. A person who starts a lamp
            without the VPN still wants to work, and the skills of yesterday serve better than none.
            So oillamp keeps each repository as it last pulled it. When git cannot reach the
            repository, oillamp warns with `OIL-SKILLS-001` and takes the skills from there.

            In this scenario the repository's directory is moved away between two starts.
        """
        given: 'a lamp that has started with the skill `review` from the repository `lampskills`'
            var repository = repository('lampskills', ['review/SKILL.md': 'How we review'])
            var commit = commit(repository)
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        when: 'the repository is no longer at its address, and the lamp starts again'
            Files.move(repository, tmp.resolve('elsewhere'))
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the session starts, with the warning `OIL-SKILLS-001`'
            started.succeeded()
            started.reported('OIL-SKILLS-001')

        and: 'the lamp has the skill as it was pulled before, and oillamp says so'
            Files.readString(pulled('review/SKILL.md')) == 'How we review'
            started.console().contains("1 skill from lampskills at ${commit}, pulled earlier: review")
    }

    def 'A git that was stopped in the middle of an earlier pull does not keep the lamp from the repository\'s newer skills'() {
        reportInfo """
            oillamp stops a git command that takes longer than 30 seconds, as over a network that drops
            its packets. A git that is stopped while it fetches leaves the file `shallow.lock` in the
            repository it was writing, and every later `git fetch` into that repository refuses to run.
            So each start fetches into a new repository, and replaces the kept one only with a
            complete one.

            In this scenario `shallow.lock` is put into the kept repository by hand.
        """
        given: 'a lamp that has started with the skill `review`'
            var repository = repository('lampskills', ['review/SKILL.md': 'first'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        and: 'the lock of a stopped git in the kept repository, and a new commit at the address'
            var kept = Files.list(lamp.resolve('.oillamp/skill-repositories')).withCloseable { it.toList() }
            assert kept.size() == 1
            Files.createFile(kept.first().resolve('shallow.lock'))
            commitFiles(repository, ['review/SKILL.md': 'second'])

        when: 'the lamp starts again'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'it has the new skill, without a warning about skills'
            started.succeeded()
            !started.reported('OIL-SKILLS-001')
            Files.readString(pulled('review/SKILL.md')) == 'second'
    }

    def 'When oillamp was killed while it replaced a kept repository, the next start without the network still has its skills'() {
        reportInfo """
            To replace the kept repository, oillamp renames it to end in `.old`, renames the newly pulled
            one to its place, and deletes the old one. If oillamp is killed after the first of these
            steps, only the `.old` one has the skills. The next start puts it back, so that a
            repository that cannot be reached then still has a copy to fall back on.

            In this scenario the kept repository is renamed by hand.
        """
        given: 'a lamp that has started with the skill `review`'
            var repository = repository('lampskills', ['review/SKILL.md': 'How we review'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        and: 'the kept repository renamed to end in `.old`, and nothing at the repository\'s address'
            var kept = Files.list(lamp.resolve('.oillamp/skill-repositories')).withCloseable { it.toList() }
            assert kept.size() == 1
            Files.move(kept.first(), kept.first().resolveSibling(kept.first().fileName.toString() + '.old'))
            Files.move(repository, tmp.resolve('elsewhere'))

        when: 'the lamp starts again'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'it warns with `OIL-SKILLS-001`, and has the skill'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
            Files.readString(pulled('review/SKILL.md')) == 'How we review'
    }

    def 'With #kind as `ref`, the lamp stays on that commit when the branch moves on'() {
        reportInfo """
            Whoever can push to a skills repository can instruct the agents that use it. A careful team
            therefore pins the commit it has read, by its id or by a tag.
        """
        given: 'a repository whose first commit has the tag `v1`, and whose branch then moves on'
            var repository = repository('lampskills', ['review/SKILL.md': 'first'])
            git(repository, 'tag', '--annotate', '--message', 'Version 1', 'v1')
            var id = git(repository, 'rev-parse', 'HEAD')
            commitFiles(repository, ['review/SKILL.md': 'second'])

        and: 'a lamp whose `ref` is #kind'
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'\nref = '${kind == 'the tag' ? 'v1' : id}'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the skill of the first commit'
            Files.readString(pulled('review/SKILL.md')) == 'first'

        where:
            kind << ['the tag', 'the full commit id']
    }

    def 'When a repository has never been reached, the lamp starts with a warning, and with the skills of the other repositories'() {
        reportInfo """
            Let's consider a lamp that lists two repositories, of which the first has a mistyped
            address. There is no earlier copy to fall back on, so the session has no skills from it.
            The second repository's skills do not depend on the first, and are pulled as always.
        """
        given: 'a lamp that lists a repository that does not exist, and then one with the skill `review`'
            var repository = repository('lampskills', ['review/SKILL.md': 'How we review'])
            host.givenConfig(lamp, skills("pull_from = 'file://${tmp}/no-such-repository'", "pull_from = '${address(repository)}'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the session starts with the warning `OIL-SKILLS-001`, which names the address that failed'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
            started.console().contains('no-such-repository')

        and: 'the lamp has the skill of the second repository'
            pulledSkills() == ['review']
    }

    def 'oillamp tells ssh to fail rather than ask for a passphrase, and keeps the ssh command the user set in `GIT_SSH_COMMAND`'() {
        reportInfo """
            ssh asks for the passphrase of a key that the ssh agent does not hold, and for a yes to a
            server it does not know. An application can start a lamp with no terminal, where nobody
            would see the question and the start would hang. ssh's option `BatchMode=yes` makes it
            fail instead. A user who needs another ssh command, with a key of its own for instance,
            sets `GIT_SSH_COMMAND`, and oillamp adds its options to that command.

            In this scenario the user's `GIT_SSH_COMMAND` is a script that writes its arguments to a
            file and fails, as ssh does for a locked key.
        """
        given: 'a `GIT_SSH_COMMAND` that names a script, with the user\'s own option `-i work-key`'
            var arguments = tmp.resolve('ssh-arguments')
            var script = tmp.resolve('ssh-stand-in')
            Files.writeString(script, "#!/bin/sh\necho \"\$@\" >> '${arguments}'\nexit 255\n")
            script.toFile().setExecutable(true)
            host.machine { it.environmentVariable('GIT_SSH_COMMAND', "${script} -i work-key".toString()) }

        and: 'a lamp that lists a repository at an ssh address'
            host.givenConfig(lamp, skills("pull_from = 'git@gitlab.example.com:tools/lampskills.git'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the script was given the user\'s option and `BatchMode=yes`, for the repository\'s server'
            var given = Files.readString(arguments)
            given.contains('-i work-key')
            given.contains('-o BatchMode=yes')
            given.contains('git@gitlab.example.com')

        and: 'the session starts, with the warning `OIL-SKILLS-001`'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
    }

    def 'A lamp gets the skills of the user-wide file\'s repositories and of its own, and its own entry replaces the user-wide one with the same `pull_from`'() {
        reportInfo """
            Let's consider a person who lists the company's repository in
            `~/.config/oillamp/config.toml`, for all their lamps. One lamp lists a second repository,
            of its project. It also lists the company's repository again, with an `include` that takes
            only `review`. Entries merge by `pull_from`: the lamp's entry for the company's repository
            replaces the user-wide one as a whole, and the project's repository is added.

            Both repositories have a skill called `review`. The harnesses can have one skill of a
            name, and the later entry's is used, here the project's.
        """
        given: 'the company\'s repository in the user-wide file'
            var company = repository('company', ['review/SKILL.md': 'company', 'deploy/SKILL.md': 'company'])
            var project = repository('project', ['review/SKILL.md': 'project', 'release/SKILL.md': 'project'])
            host.givenGlobalConfig("[[skills]]\npull_from = '${address(company)}'\n")

        and: 'a lamp that lists the company\'s repository with `include = ["review"]`, and then the project\'s'
            host.givenConfig(lamp, skills("pull_from = '${address(company)}'\ninclude = ['review']", "pull_from = '${address(project)}'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the project\'s two skills, and not the company\'s `deploy`'
            pulledSkills() == ['release', 'review']
            Files.readString(pulled('review/SKILL.md')) == 'project'

        when: 'another lamp, whose file lists only the project\'s repository, starts'
            lamp = host.lampPath('other')
            host.givenConfig(lamp, skills("pull_from = '${address(project)}'"))
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'it has the skills of both repositories'
            pulledSkills() == ['deploy', 'release', 'review']
    }

    def 'oillamp warns about a name in `include` that no skill of the repository has, and lists the skills there are'() {
        reportInfo """
            A mistyped name in `include` would otherwise show only as an agent that does not know the
            skill. So oillamp warns with `OIL-SKILLS-002`, names what matched nothing, and lists the
            repository's skills. The other names in `include` are taken as usual.
        """
        given: 'a repository with `review` and `deploy`, and a lamp whose `include` has `review` and the mistyped `depoly`'
            var repository = repository('lampskills', ['review/SKILL.md': '-', 'deploy/SKILL.md': '-'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'\ninclude = ['review', 'depoly']"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'it warns with `OIL-SKILLS-002`, naming `depoly` and the repository\'s skills'
            started.succeeded()
            started.reported('OIL-SKILLS-002')
            started.console().replaceAll(/\s+/, ' ').contains('no skill that matches depoly; it has deploy, review')

        and: 'the lamp has `review`'
            pulledSkills() == ['review']
    }

    def 'A symbolic link in a skills repository does not become a link on the host'() {
        reportInfo """
            git can store symbolic links, and a link can name any path. oillamp handles the pulled files
            on the host, outside the sandbox, so a link in a repository could lead it to the user's
            own files. oillamp has git write each link as a plain file that holds the link's target as
            text.
        """
        given: 'a repository whose skill `review` has a link `notes` to a file outside the repository'
            var outside = Files.writeString(tmp.resolve('private.txt'), 'private')
            var repository = repository('lampskills', ['review/SKILL.md': '-'])
            Files.createSymbolicLink(repository.resolve('review/notes'), outside)
            commitFiles(repository, [:])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: '`notes` is a plain file with the path of the target in it'
            Files.isRegularFile(pulled('review/notes'), LinkOption.NOFOLLOW_LINKS)
            Files.readString(pulled('review/notes')) == outside.toString()
    }

    def 'When `pull_from` is a folder below `~/`, each start copies its skills as they are on disk, committed or not'() {
        reportInfo """
            Let's consider a user who keeps a clone of the team's skills in `~/lampskills`, and runs
            `git pull` there when it suits them. They also try out changes to a skill before they
            commit them. A lamp's entry names the folder as `pull_from`, with `~` for the user's home
            directory. oillamp copies the folder's skills without asking git, so the lamp gets the
            files as they are, and the changes the user makes reach the lamp at its next start.
        """
        given: 'a git repository in `~/lampskills` with `review`, committed, and `deploy`, which is not committed'
            var folder = Files.createDirectories(host.home.resolve('lampskills'))
            git(folder, 'init', '--quiet', '--initial-branch=main')
            commitFiles(folder, ['review/SKILL.md': 'committed'])
            write(folder, ['deploy/SKILL.md': 'not committed', 'deploy/run.sh': 'echo deployed'])
            folder.resolve('deploy/run.sh').toFile().setExecutable(true)

        and: 'a lamp whose `pull_from` is `~/lampskills`'
            host.givenConfig(lamp, skills("pull_from = '~/lampskills'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the lamp has both skills, and the script can still be executed'
            started.succeeded()
            started.console().contains('2 skills from lampskills: deploy, review')
            pulledSkills() == ['deploy', 'review']
            Files.isExecutable(pulled('deploy/run.sh'))

        when: 'the user edits `review` and deletes `deploy`, and the lamp starts again'
            write(folder, ['review/SKILL.md': 'edited'])
            folder.resolve('deploy').toFile().deleteDir()
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the edited `review` only'
            pulledSkills() == ['review']
            Files.readString(pulled('review/SKILL.md')) == 'edited'

        and: 'the user\'s folder still has its skill'
            Files.readString(folder.resolve('review/SKILL.md')) == 'edited'
    }

    def 'A symbolic link in a skills folder does not bring the file it names into the lamp'() {
        reportInfo """
            A skills folder is often a clone of a repository that others can push to, and git checks
            out links as links. If oillamp followed one that names the user's ssh key, the key would end up
            where the agent can read it. So oillamp copies a link as a plain file that holds the link's
            target as text.
        """
        given: 'a folder that is no git repository, whose skill `review` has a link `notes` to a file outside it'
            var outside = Files.writeString(tmp.resolve('private.txt'), 'private')
            var folder = tmp.resolve('plain-folder')
            write(folder, ['review/SKILL.md': '-'])
            Files.createSymbolicLink(folder.resolve('review/notes'), outside)
            host.givenConfig(lamp, skills("pull_from = '${folder}'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: '`notes` is a plain file with the path of the target in it'
            Files.isRegularFile(pulled('review/notes'), LinkOption.NOFOLLOW_LINKS)
            Files.readString(pulled('review/notes')) == outside.toString()
    }

    def 'When the folder in `pull_from` does not exist, the lamp starts with the warning `OIL-SKILLS-001`, which names the folder'() {
        reportInfo """
            A mistyped path, or a folder that was moved, should not keep the user from working. The
            session starts without those skills, and the warning names the path oillamp looked for.
        """
        given: 'a lamp whose `pull_from` is `~/lampskils`, which does not exist'
            host.givenConfig(lamp, skills("pull_from = '~/lampskils'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the session starts, and the warning names the folder with the home directory in place of `~`'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
            started.console().contains(host.home.resolve('lampskils').toString())
            started.console().contains('there is no such folder')
            pulledSkills() == []
    }

    def 'A folder that is itself one skill goes by the name of the folder that `pull_from` leads to, also when the path ends in `..`'() {
        reportInfo """
            A folder can have its `SKILL.md` at the top, and is then one skill, named after the folder.
            `pull_from = "<…>/team/drafts/.."` leads to `team`. Taken from the text, the name would be
            `..`, and a skill directory of that name is the session directory, with the session's
            keys.
        """
        given: 'the folder `team`, which holds a `SKILL.md` and an empty folder `drafts`'
            var team = tmp.resolve('team')
            write(team, ['SKILL.md': 'How the team works'])
            Files.createDirectories(team.resolve('drafts'))

        and: 'a lamp whose `pull_from` ends in `team/drafts/..`'
            host.givenConfig(lamp, skills("pull_from = '${team}/drafts/..'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the skill `team`, and the session\'s own files are there'
            pulledSkills() == ['team']
            ['runtime.env', 'authorized_keys', 'ssh_host_ed25519_key', 'agent-guide.md'].every {
                Files.exists(lamp.resolve('.oillamp/session').resolve(it)) }
    }

    def 'A folder called `#folderName` that is itself one skill leaves the session\'s own files in place'() {
        reportInfo """
            oillamp names a repository after its address without the ending `.git`. Without that
            ending, `...git` would be `..`, and in the directory of pulled skills that is the session
            directory, with the session's keys. A folder's skill has the folder's name unchanged.
        """
        given: 'a folder called `#folderName` with a `SKILL.md` at its top, and a lamp that names it'
            write(tmp.resolve('odd').resolve(folderName), ['SKILL.md': '-'])
            host.givenConfig(lamp, skills("pull_from = '${tmp}/odd/${folderName}'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has a skill with the folder\'s name, and the session\'s own files are there'
            pulledSkills() == [folderName]
            ['runtime.env', 'authorized_keys', 'ssh_host_ed25519_key', 'agent-guide.md'].every {
                Files.exists(lamp.resolve('.oillamp/session').resolve(it)) }

        where:
            folderName << ['...git', '..git', 'a:..']
    }

    def 'A `pull_from` that is a symbolic link to a folder gives the skills of that folder'() {
        reportInfo """
            A user may keep `~/lampskills` as a link to where the clone really is. oillamp follows no
            link inside a skills folder, but the folder itself is what the user named, link or not.
        """
        given: 'a folder with the skill `review`, and the link `~/lampskills` to it'
            write(tmp.resolve('clone'), ['review/SKILL.md': '-'])
            Files.createSymbolicLink(host.home.resolve('lampskills'), tmp.resolve('clone'))
            host.givenConfig(lamp, skills("pull_from = '~/lampskills'"))

        when: '`oillamp at <dir>` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'the lamp has the skill'
            pulledSkills() == ['review']
    }

    def 'A skill that cannot be read is left out with the warning `OIL-SKILLS-001`, and the folder\'s other skills are copied'() {
        reportInfo """
            Half a skill can be worse than none: its text may name a script that is missing. So when
            a file of a skill cannot be read, oillamp leaves the whole skill out, and goes on with the next.
            A folder without a `SKILL.md` that cannot be read, such as another program's data, is
            passed over.
        """
        given: 'a folder with `deploy`, which has an unreadable file, with `review`, and with an unreadable folder `data`'
            var folder = tmp.resolve('plain-folder')
            write(folder, ['deploy/SKILL.md': '-', 'deploy/secret': '-', 'review/SKILL.md': '-', 'data/file': '-'])
            var unreadable = [folder.resolve('deploy/secret'), folder.resolve('data')]
            unreadable.each { Files.setPosixFilePermissions(it, [] as Set) }
            host.givenConfig(lamp, skills("pull_from = '${folder}'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'it warns with `OIL-SKILLS-001`, naming `deploy`, and the lamp has `review` only'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
            started.console().contains(folder.resolve('deploy').toString())
            pulledSkills() == ['review']

        cleanup: 'let the temporary directory be deleted'
            unreadable.each { Files.setPosixFilePermissions(it, java.nio.file.attribute.PosixFilePermissions.fromString('rwx------')) }
    }

    def 'oillamp copies no skills from #what, and warns with `OIL-SKILLS-001`'() {
        reportInfo """
            A folder of skills is searched as a whole at every start, which would take long for a
            home directory. And a folder in the lamp is one the agent can change, so the agent would
            decide what oillamp copies on the host. The session starts without those skills.
        """
        given: 'a lamp that has started once, with a skill in the agent\'s workspace'
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            write(Lamp.agentHome(lamp).orElseThrow().resolve('workspace'), ['review/SKILL.md': '-'])

        and: 'a `pull_from` that names #what'
            var folder = [home: host.home, workspace: Lamp.agentHome(lamp).orElseThrow().resolve('workspace'), lamps: lamp.parent][which]
            host.givenConfig(lamp, skills("pull_from = '${folder}'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the session starts with the warning, which says "#says", and without pulled skills'
            started.succeeded()
            started.reported('OIL-SKILLS-001')
            started.console().replaceAll(/\s+/, ' ').contains(says)
            pulledSkills() == []

        where:
            what                                      | which       || says
            'the absolute path of the home directory' | 'home'      || 'it holds the whole home directory'
            'the agent\'s own workspace'              | 'workspace' || 'the lamp is in it, or it is in the lamp'
            'the folder that holds the lamp'          | 'lamps'     || 'the lamp is in it, or it is in the lamp'
    }

    def 'A skill whose name contains an escape sequence is passed over, so that it cannot change what the user\'s terminal shows'() {
        reportInfo """
            oillamp prints the names of the skills it pulls. git allows any character in a directory's
            name, and a terminal obeys an escape sequence such as `ESC [2J`, which clears the screen, with
            the warnings on it.
        """
        given: 'a repository with the skill `review`, and one whose name contains `ESC [2J`'
            var repository = repository('lampskills', ['review/SKILL.md': '-', 'bad\u001b[2J/SKILL.md': '-'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))

        when: '`oillamp at <dir>` runs'
            var started = host.oillamp.run('at', lamp.toString())

        then: 'the lamp has `review` only, and the console names the other skill with the escape character written as `\\x1b`'
            pulledSkills() == ['review']
            !started.console().contains('\u001b[2J')
            started.console().contains('left out the skill "bad\\x1b[2J" from lampskills')
    }

    def '`oillamp at --dry-run` names the repository it would pull from, and pulls nothing'() {
        reportInfo """
            `oillamp at <dir> --dry-run` shows what a start would do, without doing any of it.
        """
        given: 'a lamp that lists a repository with the skill `review`'
            var repository = repository('lampskills', ['review/SKILL.md': '-'])
            host.givenConfig(lamp, skills("pull_from = '${address(repository)}'"))

        when: '`oillamp at <dir> --dry-run` runs'
            var planned = host.oillamp.run('at', lamp.toString(), '--dry-run')

        then: 'it names the repository, and the lamp has no `.oillamp` directory'
            planned.console().contains("would pull skills from ${address(repository)}")
            !Files.exists(lamp.resolve('.oillamp'))
    }

    def '`oillamp config apply-toml` replaces the entry with the same `pull_from`, and keeps the user\'s comment above it'() {
        reportInfo """
            `oillamp config <dir> apply-toml` merges settings into the lamp's `oillamp.toml` and
            writes the file anew. `[[skills]]` entries have no name; their `pull_from` tells them
            apart. So an applied entry with the `pull_from` of a saved one replaces it, and the comment
            the user wrote above the saved entry stays above the new one.
        """
        given: 'a lamp that has started once, whose entry takes `review`, with a comment of the user\'s above it'
            var address = address(repository('lampskills', ['review/SKILL.md': '-', 'deploy/SKILL.md': '-']))
            host.givenConfig(lamp, "schema_version = 1\n\n# Ask Kim before adding more.\n[[skills]]\n"
                    + "pull_from = \"${address}\"\ninclude = [\"review\"]\n")
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        when: 'an entry with the same `pull_from`, which takes `deploy`, is applied'
            var applied = host.oillamp.run('config', lamp.toString(), 'apply-toml',
                    "[[skills]]\npull_from = \"${address}\"\ninclude = [\"deploy\"]\n".toString())

        then: 'the file has one entry, which takes `deploy`, below the user\'s comment'
            applied.succeeded()
            var text = Files.readString(lamp.resolve('oillamp.toml'))
            text.contains('# Ask Kim before adding more.\n[[skills]]\n')
            text.count('\n[[skills]]') == 1

        and: '`show-effective` says the same'
            host.oillamp.run('config', lamp.toString(), 'show-effective').console()
                    .contains("skills       deploy from ${address}\n")
    }

    def '`oillamp config check` refuses #what in a `[[skills]]` entry, and names the key'() {
        reportInfo """
            A `[[skills]]` entry is checked as the configuration loads, so that a mistake is reported
            with its key instead of as a failure of git. `pull_from` is an ssh, https, http or file
            address. git knows other kinds, such as `ext::`, which runs a command on the host. An
            address with a password is refused, because oillamp prints the address.
        """
        given: 'a lamp whose `[[skills]]` entry has #what'
            host.givenConfig(lamp, skills(*entries))

        when: '`oillamp config <dir> check` runs'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it fails with `OIL-CONFIG-004`, naming `#key` and saying "#says"'
            !checked.succeeded()
            checked.reported('OIL-CONFIG-004')
            checked.console().contains(key)
            checked.console().replaceAll(/\s+/, ' ').contains(says)

        where:
            what                          | entries                                                       || key                   | says
            'no `pull_from`'              | ['ref = "main"']                                              || 'skills[0].pull_from' | 'the address of a git repository'
            'an `ext::` address'          | ['pull_from = "ext::sh -c id"']                               || 'skills[0].pull_from' | 'the address of a git repository'
            'an option as the address'    | ['pull_from = "--upload-pack=id"']                            || 'skills[0].pull_from' | 'the address of a git repository'
            'a token in the address'      | ['pull_from = "https://me:secret@example.com/s.git"']         || 'skills[0].pull_from' | 'git\'s credential helper'
            'a `ref` with a colon'        | ['pull_from = "https://example.com/s.git"\nref = "a:b"']      || 'skills[0].ref'       | 'a branch, a tag or a full commit id'
            'an empty `include`'          | ['pull_from = "https://example.com/s.git"\ninclude = []']     || 'skills[0].include'   | 'at least one skill name'
            'an address without a scheme' | ['pull_from = "gitlab.example.com/https://x/y"']              || 'skills[0].pull_from' | 'the address of a git repository'
            'an address ending in `..`'   | ['pull_from = "https://example.com/team/.."']                 || 'skills[0].pull_from' | 'the address of a git repository'
            'a token in the query'        | ['pull_from = "https://example.com/s.git?token=secret"']      || 'skills[0].pull_from' | 'git\'s credential helper'
            'a `ref` beside a folder'     | ['pull_from = "~/lampskills"\nref = "main"']                  || 'skills[0].ref'       | 'a folder is used as it is'
            'the whole home directory'    | ['pull_from = "~/"']                                          || 'skills[0].pull_from' | 'the path of a folder of skills'
            'a relative path'             | ['pull_from = "../lampskills"']                               || 'skills[0].pull_from' | 'or a folder on this machine'
            'the same repository twice'   | ['pull_from = "https://example.com/s.git"'] * 2               || 'skills[1].pull_from' | 'listed once'
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** An `oillamp.toml` with one `[[skills]]` table for each of `entries`. */
    private static String skills(String... entries) {
        'schema_version = 1\n' + entries.collect { "\n[[skills]]\n${it}\n" }.join('')
    }

    /** A git repository with one commit of `files`, text by path, on the branch `main`. */
    private Path repository(String name, Map<String, String> files) {
        var directory = Files.createDirectories(tmp.resolve('repositories').resolve(name))
        git(directory, 'init', '--quiet', '--initial-branch=main')
        commitFiles(directory, files)
        directory
    }

    private static void commitFiles(Path repository, Map<String, String> files) {
        write(repository, files)
        git(repository, 'add', '--all')
        git(repository, 'commit', '--quiet', '--message', 'Skills')
    }

    private static void write(Path folder, Map<String, String> files) {
        files.each { path, text ->
            var file = folder.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
    }

    private static String address(Path repository) { "file://${repository}" }

    private static String commit(Path repository) { git(repository, 'rev-parse', '--short', 'HEAD') }

    private static String git(Path directory, String... arguments) {
        var command = ['git', '-c', 'user.name=Kim', '-c', 'user.email=kim@example.com', '-c', 'commit.gpgSign=false',
                       '-c', 'core.hooksPath=/dev/null', *arguments]
        var process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start()
        var output = process.inputStream.text
        assert process.waitFor() == 0 : output
        output.strip()
    }

    private Path pulled(String path) { lamp.resolve('.oillamp/session/skills').resolve(path) }

    /** The names of the skills the lamp's sandbox finds in `/oillamp/session/skills`. */
    private List<String> pulledSkills() {
        Files.list(pulled('')).withCloseable { it.map { it.fileName.toString() }.sorted().toList() }
    }
}
