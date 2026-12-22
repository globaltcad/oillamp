package oillamp

import dev.cli.LampExitStatus
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path

@Title('Adding tools to the sandbox')
@Narrative('''
Every lamp's sandbox starts with the same tools: Debian, a JDK, Node.js, Python, Firefox, the
agent harnesses and everyday shell tools. A developer who works in Go or Rust needs more, and
the sandbox's root filesystem is read-only, so the agent cannot install system tools itself.
oillamp builds and owns the sandbox image, and a lamp's `oillamp.toml` adds to it in three ways:

```toml
[image]
extra_apt_packages = ["clang"]
extra_setup_script = \'\'\'
curl -fsSL https://go.dev/dl/go1.25.5.linux-amd64.tar.gz | tar -C /usr/local -xz
\'\'\'

[environment]
prepend_to_path = ["/usr/local/go/bin"]
variables       = { GOTOOLCHAIN = "local" }
```

- **`image.extra_apt_packages`** lists Debian packages that `apt-get install` adds to the image.
- **`image.extra_setup_script`** is a bash script that runs as root while the image is built,
  for tools Debian does not package, or packages only in an older version. It is a script, not
  lines of a Containerfile: it cannot change the base image, the user the image's later steps
  run as, or the entrypoint. oillamp's own steps run after it, and remove every setuid bit it
  may have added.
- **`[environment]`** is what the agent's shells find set: `prepend_to_path` puts directories in
  front of `PATH`, and `variables` sets environment variables.

The `[image]` settings are build arguments, and every build argument is part of the image's
hash, so changing one builds a new image at the next `oillamp at`. `[environment]` is written into
the session's files at each start, so changing it needs no new image.

Podman is simulated here, so no image is really built. Scenarios about the agent's shell run
the real shell profile, `/etc/profile.d/oillamp.sh`, in bash, with the files the session wrote.
''')
@Subject(OilLamp)
class Adding_Tools_To_The_Sandbox_Spec extends Specification {

    static final Path IMAGE = Path.of('src/main/resources/image')
    static final Path PROFILE = IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh')

    @TempDir Path tmp
    ScenarioHost host

    /** Files and directories made outside `tmp`, which `cleanup` deletes. */
    private static final List<Path> OUTSIDE_TMP = []

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def cleanup() {
        OUTSIDE_TMP.each { it.toFile().deleteDir() || Files.deleteIfExists(it) }
        OUTSIDE_TMP.clear()
    }

    /** A new directory under `/tmp`, whose path `prepend_to_path` accepts, unlike Spock's `@TempDir` names. */
    private static Path directoryUnderTmp(String prefix) {
        var directory = Files.createTempDirectory(Path.of('/tmp'), prefix)
        OUTSIDE_TMP << directory
        directory
    }

    private static Path fileUnderTmp(String prefix) {
        var file = Files.createTempFile(prefix, '')
        OUTSIDE_TMP << file
        file
    }

    def 'oillamp passes `image.extra_apt_packages` and `image.extra_setup_script` to `podman build`, and a changed script gives the lamp a new image'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` asks for the Debian packages `golang-go`
            and `rustc`, and for a setup script that downloads a newer Go. oillamp passes the
            packages to `podman build` as the build argument `EXTRA_APT_PACKAGES`, and the script
            as `EXTRA_SETUP_SCRIPT`. The image's tag is the first 16 hex digits of a hash over the
            image's files and every build argument, so a lamp whose script changed gets a tag of
            its own, and the next session builds that image instead of reusing the old one. An
            unchanged script gives the same tag, so nothing is built again.
            `oillamp at <dir> --dry-run --verbose` prints the planned `podman build` command,
            with its build arguments and its tag, and builds nothing.
        """
        given: 'a lamp that asks for `golang-go` and `rustc`, and for a script that downloads Go 1.25.5'
            var lamp = host.lampPath()
            host.givenConfig(lamp, imageSettings('curl -fsSL https://go.dev/dl/go1.25.5.linux-amd64.tar.gz | tar -C /usr/local -xz'))

        when: '`oillamp at <dir> --dry-run --verbose` plans the session'
            var first = host.oillamp.run('at', lamp.toString(), '--dry-run', '--verbose')

        then: 'the planned `podman build` receives the packages and the script as build arguments'
            first.status() == LampExitStatus.SUCCESS
            first.console().contains('--build-arg EXTRA_APT_PACKAGES=golang-go rustc')
            first.console().contains('--build-arg EXTRA_SETUP_SCRIPT=curl -fsSL https://go.dev/dl/go1.25.5.linux-amd64.tar.gz')

        when: 'the session is planned again with the same settings'
            var again = host.oillamp.run('at', lamp.toString(), '--dry-run', '--verbose')

        then: 'the image has the same tag'
            imageTag(again.console()) == imageTag(first.console())

        when: 'the script downloads Go 1.25.6 instead, and the session is planned again'
            host.givenConfig(lamp, imageSettings('curl -fsSL https://go.dev/dl/go1.25.6.linux-amd64.tar.gz | tar -C /usr/local -xz'))
            var changed = host.oillamp.run('at', lamp.toString(), '--dry-run', '--verbose')

        then: 'the image has another tag, so the next session builds a new image'
            imageTag(changed.console()) != imageTag(first.console())
    }

    def 'Changing `[environment]` leaves the image\'s tag as it was, so the next session builds no new image'() {
        reportInfo """
            `[environment]` sets what the agent's shells find: directories in front of `PATH`,
            and environment variables. oillamp writes both into the session's files at each
            `oillamp at`, not into the image. So a lamp can change them without waiting for an
            image build. This scenario plans a session twice, with different `[environment]`
            settings, and compares the tags of the image each plan would start from.
        """
        given: 'a lamp without `[environment]` settings'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            var before = host.oillamp.run('at', lamp.toString(), '--dry-run', '--verbose')

        when: 'the lamp adds `/usr/local/go/bin` to `prepend_to_path` and sets the variable `GOFLAGS`, and the session is planned again'
            host.givenConfig(lamp, '''\
                schema_version = 1
                [environment]
                prepend_to_path = ["/usr/local/go/bin"]
                variables = { GOFLAGS = "-mod=mod" }
                '''.stripIndent())
            var after = host.oillamp.run('at', lamp.toString(), '--dry-run', '--verbose')

        then: 'both plans start the sandbox from the image with the same tag'
            after.status() == LampExitStatus.SUCCESS
            imageTag(after.console()) == imageTag(before.console())
    }

    def 'The Containerfile runs `image.extra_setup_script` after the harnesses are installed, and before oillamp creates the users, copies its files and removes every setuid bit'() {
        reportInfo """
            Where the setup script runs in the Containerfile decides what it can break. It runs
            in a `RUN` step of its own, declared after the step that installs the harnesses: a
            changed build argument makes podman run its own step and every later one again, so
            changing the script does not install the harnesses again.

            The steps after it are oillamp's own. They create the user `agent`, which the agent
            runs as, and the user `lamp`, which runs the desktop and the recorder; they copy the
            sandbox's files, among them the entrypoint; and they remove the setuid bit from every
            file. A script that installed `sudo`, which is setuid, would otherwise let the agent
            become root, and from there the user `lamp`. This scenario reads the Containerfile and
            compares the positions of those steps.
        """
        when: 'the Containerfile is read'
            var containerfile = Files.readString(IMAGE.resolve('Containerfile'))
            int harnesses = containerfile.indexOf('install-agent-tools.sh ${AGENT_TOOLS}')
            int script = containerfile.indexOf('ARG EXTRA_SETUP_SCRIPT=""')
            int users = containerfile.indexOf('useradd -u 1000')
            int files = containerfile.indexOf('COPY rootfs/ /')
            int setuid = containerfile.indexOf('-perm /6000')

        then: 'each of those steps is in the Containerfile'
            [harnesses, script, users, files, setuid].every { it >= 0 }

        and: 'the script\'s step comes after the harnesses, and before the users, the copied files and the removal of setuid bits'
            harnesses < script
            script < users
            script < files
            script < setuid
    }

    def 'A failing command stops `image.extra_setup_script`, also inside a pipeline, and the build reports the script\'s exit code'() {
        reportInfo """
            A setup script that went on after a failed download would build an image without
            the tool, and the agent would find out only when the tool is missing. So the
            Containerfile runs the script with `bash -euxo pipefail`: `-e` stops at the first
            command that fails; `-o pipefail` counts a pipeline as failed when any command in it
            fails, not only the last, so `curl … | tar …` fails when `curl` does; `-u` stops at a
            variable that is not set; and `-x` prints each command before it runs, so that the
            build's output shows the one that failed. Then the step prints
            `oillamp: image.extra_setup_script failed with exit code <n>` and fails the build.

            This scenario takes the `RUN` step from the Containerfile and runs it with `sh`, as
            podman would, with a script whose second command is a pipeline that fails in its
            first part.
        """
        given: 'the Containerfile\'s step for the setup script'
            var step = setupScriptStep()

        and: 'a script that writes a file, runs `false | cat`, and would then write a second file'
            var out = Files.createDirectories(tmp.resolve('out'))
            var script = 'echo done > "$OUT/before"\nfalse | cat\necho done > "$OUT/after"\n'

        when: 'sh runs the step with that script as `EXTRA_SETUP_SCRIPT`'
            var run = shell(step, [EXTRA_SETUP_SCRIPT: script, OUT: out.toString()])

        then: 'the script stopped at the pipeline: the first file exists, the second does not'
            Files.exists(out.resolve('before'))
            !Files.exists(out.resolve('after'))

        and: 'the step failed, and said which setting failed and with which exit code'
            run.exitCode == 1
            run.output.contains('oillamp: image.extra_setup_script failed with exit code 1')

        when: 'sh runs the step with an empty `EXTRA_SETUP_SCRIPT`, which a lamp without a script passes'
            var empty = shell(step, [EXTRA_SETUP_SCRIPT: ''])

        then: 'the step succeeds and runs nothing'
            empty.exitCode == 0
            empty.output.isEmpty()
    }

    def 'When `image.extra_setup_script` fails, `oillamp at` names the setting, the exit code and what to check'() {
        reportInfo """
            Let's consider a lamp whose setup script fails while its image is built, for example
            because a download address is wrong. podman's own error names only the build step,
            and that step is the whole `RUN` command of the Containerfile. So oillamp looks in
            podman's output for the line `oillamp: image.extra_setup_script failed with exit code
            <n>`, which the step prints on a line of its own, and reports a problem of its own: it
            names `image.extra_setup_script` and the exit code, says that the output shows the
            failing command last, and reminds that `apt-get install` needs `apt-get update` first,
            because the image keeps no package lists.

            podman repeats the text of the `RUN` step twice in its output: in the line
            `STEP n/m: RUN …` when the step starts, and in its last line,
            `Error: building at STEP "RUN …": …`. Both lines mention the message, but neither is
            the message alone, so oillamp takes only a line that is exactly the message, with
            nothing before or after it. That matters for a lamp without a setup script, whose build fails
            in a later step: the `STEP` line of the script's step is in the output then too, and
            the problem must not blame a script the lamp does not have. The simulated
            `podman build` here prints podman's lines with the real text of the Containerfile's
            step.
        """
        given: 'a lamp with a setup script, and a `podman build` that fails in the script\'s step with exit code 22'
            var lamp = host.lampPath()
            host.givenConfig(lamp, imageSettings('curl -fsSL https://go.dev/dl/no-such-file.tar.gz | tar -C /usr/local -xz'))
            var step = 'RUN ' + setupScriptStep()
            host.machine { it.commandFailing('podman build', 1,
                    "STEP 12/16: ${step}\n"
                  + '+ curl -fsSL https://go.dev/dl/no-such-file.tar.gz\n'
                  + 'curl: (22) The requested URL returned error: 404\n'
                  + 'oillamp: image.extra_setup_script failed with exit code 22\n'
                  + "Error: building at STEP \"${step}\": while running runtime: exit status 22\n") }

        when: '`oillamp at <dir>` starts the session'
            var outcome = host.oillamp.run('at', lamp.toString())

        then: 'no session starts'
            outcome.status() == LampExitStatus.ERROR

        and: 'the problem names the setting and the exit code'
            outcome.console().contains("The lamp's setup script failed while the image was built")
            outcome.console().contains('`image.extra_setup_script` in the lamp\'s settings failed with exit code 22\n')

        and: 'it says where the failing command is shown, and that `apt-get update` comes before `apt-get install`'
            outcome.console().contains('the failing one last')
            outcome.console().contains('run `apt-get update` before `apt-get install`')

        when: 'a lamp without a setup script is started, and its build fails later, in the step that creates the users'
            var plain = host.lampPath('plain')
            host.givenConfig(plain, 'schema_version = 1\n')
            host.machine { it.commandFailing('podman build', 1,
                    "STEP 12/16: ${step}\n"
                  + 'STEP 13/16: RUN groupadd -g 1000 agent && useradd -u 1000 -g 1000 agent\n'
                  + 'groupadd: GID \'1000\' already exists\n'
                  + 'Error: building at STEP "RUN groupadd -g 1000 agent": exit status 4\n') }
            var other = host.oillamp.run('at', plain.toString())

        then: 'oillamp reports that the image could not be built, and does not blame a setup script'
            other.status() == LampExitStatus.ERROR
            other.console().contains('Could not build the sandbox image')
            !other.console().contains('setup script')
    }

    def '`environment.prepend_to_path` puts directories in front of `PATH`, so that the agent finds the tools the setup script installed there'() {
        reportInfo """
            A shell finds a command such as `go` by looking through the directories listed in
            the environment variable `PATH`, in order, and runs the first `go` it finds. A setup
            script that unpacks Go into `/usr/local/go` puts the program at
            `/usr/local/go/bin/go`, a directory that is not in `PATH`: typing `go` then answers
            "command not found", although Go is installed. `PATH` may not be set in
            `environment.variables`, because replacing it would drop the directories the sandbox
            puts there itself. `environment.prepend_to_path` adds directories to it instead.

            `oillamp at` writes the directories, joined with `:`, into the session's
            `runtime.env` as `OILLAMP_PREPEND_TO_PATH`. The shell profile
            `/etc/profile.d/oillamp.sh`, which every shell of the agent reads, puts them in
            front of `PATH`, the first listed first. So a `go` there is found before an older
            `go` that Debian's `golang-go` installs in `/usr/bin`. Only the agent's own
            `~/.local/bin` stays in front of them, so that what the agent installs for itself
            still wins. Shells read the profile more than once, for example `bash -l` inside an
            ssh session, and a second read adds nothing twice.

            Here the two `go` programs are stand-ins that print which one they are: a newer one
            in the first directory that `prepend_to_path` lists, and an older one in a directory
            that is on `PATH` already. `prepend_to_path` lists a second directory, for Rust's
            tools, to show the order.
        """
        given: 'a stand-in `go` in a directory of the setup script\'s, and an older one in a directory already on `PATH`'
            var newer = standInProgram(directoryUnderTmp('oillamp-go').resolve('bin'), 'go', 'go 1.25.5 from the setup script')
            var older = standInProgram(directoryUnderTmp('oillamp-debian').resolve('bin'), 'go', 'go 1.24 from Debian')

        and: 'a lamp whose `environment.prepend_to_path` lists the directory of the newer one, then one for Rust\'s tools'
            var cargo = directoryUnderTmp('oillamp-cargo').resolve('bin')
            var lamp = host.lampPath()
            host.givenConfig(lamp, """\
                schema_version = 1
                [environment]
                prepend_to_path = ["${newer.parent}", "${cargo}"]
                """.stripIndent())

        when: '`oillamp at <dir>` writes the session\'s files'
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS

        and: 'bash reads the profile with those files, and runs `go`'
            var home = Files.createDirectories(tmp.resolve('agent-home'))
            var run = agentShell(lamp, home, "${older.parent}:/usr/bin:/bin", 'go; echo "$PATH"')

        then: 'the shell ran the newer `go`'
            run.exitCode == 0
            run.lines[0] == 'go 1.25.5 from the setup script'

        and: '`PATH` starts with the agent\'s `~/.local/bin`, then the listed directories in their order, then the directories it had before'
            run.lines[1] == "${home}/.local/bin:${newer.parent}:${cargo}:${older.parent}:/usr/bin:/bin"

        when: 'bash reads the profile twice, as a login shell inside an ssh session does'
            var twice = agentShell(lamp, home, "${older.parent}:/usr/bin:/bin", '. "$PROFILE"; echo "$PATH"')

        then: '`PATH` is the same as after one read'
            twice.lines[0] == "${home}/.local/bin:${newer.parent}:${cargo}:${older.parent}:/usr/bin:/bin"
    }

    def '`environment.variables` are set in the agent\'s shells, and stay out of the file the sandbox\'s root process reads'() {
        reportInfo """
            `oillamp at` writes a lamp's `environment.variables` into the session's file
            `environment.env`, and the agent's shell profile reads it. The container's first
            process, which runs as root, reads the session's `runtime.env` instead, and never
            `environment.env`. That keeps a variable such as `LD_PRELOAD`, which changes what
            every program loads, away from the processes that run the desktop and the recorder.

            A shell reads `environment.env` with `source`, so a value that closed its quotes
            could run a command. oillamp puts every value in single quotes, inside which the
            shell expands nothing. Here one value holds shell code, which must come back as text.
            The same quoting means a value is never expanded: `\$HOME/go` stays that text, so
            a lamp writes `/home/agent/go`.
        """
        given: 'a lamp that sets `GOFLAGS` and `GREETING`, whose value holds shell code'
            var marker = tmp.resolve('ran')
            var hostile = "it's \$(touch ${marker})"
            var lamp = host.lampPath()
            host.givenConfig(lamp, """\
                schema_version = 1
                [environment]
                variables = { GOFLAGS = "-mod=mod", GREETING = "${hostile.replace('\\', '\\\\').replace('"', '\\"')}" }
                """.stripIndent())

        when: '`oillamp at <dir>` writes the session\'s files, and bash reads the profile and prints both variables'
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS
            var run = agentShell(lamp, Files.createDirectories(tmp.resolve('agent-home')), '/usr/bin:/bin',
                    'printf "%s\\n%s\\n" "$GOFLAGS" "$GREETING"')

        then: 'the shell has both values, exactly as the lamp wrote them'
            run.exitCode == 0
            run.lines == ['-mod=mod', hostile]

        and: 'the shell code in the value did not run'
            !Files.exists(marker)

        and: 'neither variable is in `runtime.env`'
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))
            !runtimeEnv.contains('GOFLAGS')
            !runtimeEnv.contains('GREETING')

        and: 'the container\'s first process, the entrypoint, never reads `environment.env`'
            !Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint')).contains('environment.env')
    }

    def '`oillamp config check` refuses #what in `[environment]` with `OIL-CONFIG-004`, and names `#key`'() {
        reportInfo """
            Some variables are the sandbox's own: `PATH`, the proxy settings every tool must find
            (`HTTP_PROXY`, and `http_proxy`, which some tools read instead), oillamp's settings
            (`OILLAMP_…`) and the model relay's (`EDENAI_…`). A lamp that changed the proxy port
            would make the network look broken to the agent. Others are bash's own: assigning the
            read-only `UID` fails, and so would reading the whole file, and `BASH_ENV` or `IFS`
            change how every shell starts or splits words. So `[environment]` may not set them,
            and oillamp refuses the file rather than quietly ignore the line; for `PATH` it points
            to `environment.prepend_to_path`. It also refuses a name the shell could not assign,
            a value over several lines, which would split the line the shell sources, and a
            directory in `prepend_to_path` that is not absolute, or holds a `:`, which separates
            `PATH`'s entries, a space or a `\$`, which the shell would split or expand.
        """
        given: 'a lamp whose `[environment]` holds #what'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[environment]\n' + toml + '\n')

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it exits with the usage status, with one error, `OIL-CONFIG-004`, that names `#key`'
            outcome.status() == LampExitStatus.USAGE
            outcome.errors().size() == 1
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains(key)
            outcome.console().contains(hint)

        where:
            what                                     | toml                                                    || key                                       | hint
            'the variable `PATH`'                    | 'variables = { PATH = "/opt/bin:/usr/bin" }'            || 'environment.variables.PATH'               | '`environment.prepend_to_path`'
            'the variable `HTTP_PROXY`'              | 'variables = { HTTP_PROXY = "http://proxy:8080" }'      || 'environment.variables.HTTP_PROXY'         | 'set by the sandbox or by bash itself'
            'the variable `http_proxy`'              | 'variables = { http_proxy = "http://proxy:8080" }'      || 'environment.variables.http_proxy'         | 'set by the sandbox or by bash itself'
            'the variable `OILLAMP_PROXY_PORT`'      | 'variables = { OILLAMP_PROXY_PORT = "9999" }'           || 'environment.variables.OILLAMP_PROXY_PORT' | 'set by the sandbox or by bash itself'
            'the variable `EDENAI_API_KEY`'          | 'variables = { EDENAI_API_KEY = "secret" }'             || 'environment.variables.EDENAI_API_KEY'     | 'set by the sandbox or by bash itself'
            'bash\'s read-only variable `UID`'        | 'variables = { UID = "0" }'                             || 'environment.variables.UID'                | 'set by the sandbox or by bash itself'
            'bash\'s variable `BASH_ENV`'             | 'variables = { BASH_ENV = "/tmp/x.sh" }'                || 'environment.variables.BASH_ENV'           | 'set by the sandbox or by bash itself'
            'bash\'s variable `IFS`'                  | 'variables = { IFS = ":" }'                             || 'environment.variables.IFS'                | 'set by the sandbox or by bash itself'
            'a variable named `1GO`'                 | 'variables = { 1GO = "x" }'                             || 'environment.variables.1GO'                | 'does not start with a digit'
            'a value over two lines'                 | 'variables = { GOFLAGS = "-mod=mod\\ntouch /tmp/x" }'   || 'environment.variables.GOFLAGS'            | 'a single line'
            'the relative directory `go/bin`'        | 'prepend_to_path = ["go/bin"]'                          || 'environment.prepend_to_path'              | 'an absolute directory'
            'the directories `/opt/a:/opt/b`'        | 'prepend_to_path = ["/opt/a:/opt/b"]'                   || 'environment.prepend_to_path'              | 'an absolute directory'
            'the directory `/opt/my tools`'          | 'prepend_to_path = ["/opt/my tools"]'                   || 'environment.prepend_to_path'              | 'an absolute directory'
            'the directory `/home/agent/$GOPATH/bin`'| 'prepend_to_path = ["/home/agent/$GOPATH/bin"]'         || 'environment.prepend_to_path'              | 'an absolute directory'
    }

    def '`oillamp config check` refuses every variable that the agent\'s shell profile sets itself'() {
        reportInfo """
            The shell profile `/etc/profile.d/oillamp.sh` sets the agent's environment: the
            proxy, the display, the model relay, the locale, the library path and more. It reads
            a lamp's `environment.variables` before it sets its own, so its own would win anyway,
            but a lamp that sets one of them should be told that its line does nothing, not find
            out later. oillamp keeps a list of the names it refuses, and the profile may gain a
            variable without anyone adding it to that list. So this scenario asks bash which
            variables the real profile exports, and has `oillamp config check` check a lamp that
            sets every one of them.
        """
        given: 'the names of the variables the profile exports, found by bash'
            var exported = profileExports()

        and: 'a lamp that sets each of them in `environment.variables`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[environment.variables]\n'
                    + exported.collect { "$it = \"x\"" }.join('\n') + '\n')

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it refuses the file, with one error for each variable, naming it'
            outcome.status() == LampExitStatus.USAGE
            outcome.errors().size() == exported.size()
            exported.every { outcome.console().contains("environment.variables.$it") }

        and: 'among them are the proxy and the display, so the profile was really read'
            exported.containsAll(['HTTP_PROXY', 'https_proxy', 'WAYLAND_DISPLAY', 'JAVA_TOOL_OPTIONS'])
    }

    def '`~/AGENTS.md` tells the agent what the human added to its sandbox, and `show-effective` lists the variables by name only'() {
        reportInfo """
            An agent that does not know Go was installed for it tries to install Go itself, and
            fails on the read-only filesystem. So the guide each session writes as `~/AGENTS.md`
            gets a section `## Added for this lamp` that names the Debian packages, says that a
            setup script ran, names the directories in front of `PATH` and the variables that
            are set. For a lamp that adds nothing, the section is left out.

            `oillamp config <dir> show-effective` prints a summary of the merged settings, for
            the human: it names the packages, says that there is a setup script, and lists the
            variables by name without their values, which may be longer than a summary line.
        """
        given: 'a lamp that adds packages, a setup script, a directory for `PATH` and two variables'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1
                [image]
                extra_apt_packages = ["golang-go", "rustc"]
                extra_setup_script = "curl -fsSL https://sh.rustup.rs | sh -s -- -y"
                [environment]
                prepend_to_path = ["/usr/local/go/bin"]
                variables = { GOFLAGS = "-mod=mod", RUSTUP_HOME = "/opt/rustup" }
                '''.stripIndent())

        when: '`oillamp at <dir>` starts a session, and the agent\'s `~/AGENTS.md` is read'
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS
            var guide = Files.readString(agentHome(lamp).resolve('AGENTS.md'))

        then: 'the guide has a section that names what the lamp added'
            guide.contains('## Added for this lamp')
            guide.contains('- Debian packages: `golang-go`, `rustc`.')
            guide.contains('- A setup script of theirs ran as root when the image was built')
            guide.contains('- On your `PATH`, in front of the system\'s directories: `/usr/local/go/bin`.')
            guide.contains('- Set in your shells: `GOFLAGS`, `RUSTUP_HOME`.')

        when: '`oillamp config <dir> show-effective` runs'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective').console()

        then: 'it names the packages and the setup script, and the variables without their values, oillamp\'s default one among them'
            shown.contains('packages golang-go rustc, with a setup script')
            shown.contains('environment  variables GOFLAGS OPENCODE_DISABLE_FREE_MODELS RUSTUP_HOME, in front of PATH /usr/local/go/bin')
            !shown.contains('/opt/rustup')

        when: 'the lamp drops all of it, and the next session starts'
            host.givenConfig(lamp, 'schema_version = 1\n')
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS
            guide = Files.readString(agentHome(lamp).resolve('AGENTS.md'))

        then: 'the guide has no such section'
            !guide.contains('## Added for this lamp')
    }

    def 'A lamp\'s `environment.variables` add to those in `~/.config/oillamp/config.toml`, and its `prepend_to_path` replaces theirs'() {
        reportInfo """
            A developer who works in Go in every lamp can put the Go settings into the user-wide
            `~/.config/oillamp/config.toml`, and a lamp's `oillamp.toml` adds its own. The two
            settings merge differently, as every table and every list in the two files does:
            `environment.variables` is a table, so the lamp's variables join the user-wide ones,
            and the lamp's value wins for a name both set; `prepend_to_path` is a list, so the
            lamp's list replaces the user-wide one as a whole, and the lamp decides the order.
            `oillamp config <dir> show-effective` prints the merged result.
        """
        given: 'a user-wide file that sets `GOFLAGS` and `GOTOOLCHAIN`, and puts `/usr/local/go/bin` in front of `PATH`'
            host.givenGlobalConfig('''\
                [environment]
                prepend_to_path = ["/usr/local/go/bin"]
                variables = { GOFLAGS = "-mod=mod", GOTOOLCHAIN = "local" }
                '''.stripIndent())

        and: 'a lamp that sets `GOTOOLCHAIN` and `CARGO_HOME`, and puts `/opt/cargo/bin` in front of `PATH`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1
                [environment]
                prepend_to_path = ["/opt/cargo/bin"]
                variables = { GOTOOLCHAIN = "go1.25.5", CARGO_HOME = "/opt/cargo" }
                '''.stripIndent())

        when: '`oillamp at <dir>` writes the session\'s files'
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS
            var environment = Files.readString(lamp.resolve('.oillamp/session/environment.env'))
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: 'the shells get all three variables, with the lamp\'s `GOTOOLCHAIN`'
            environment.contains("CARGO_HOME='/opt/cargo'")
            environment.contains("GOFLAGS='-mod=mod'")
            environment.contains("GOTOOLCHAIN='go1.25.5'")

        and: 'only the lamp\'s directory goes in front of `PATH`'
            runtimeEnv.contains("OILLAMP_PREPEND_TO_PATH='/opt/cargo/bin'")
    }

    def 'opencode\'s own free models are hidden by default, also in a lamp with variables of its own, until `OPENCODE_DISABLE_FREE_MODELS` is set to `"0"`'() {
        reportInfo """
            opencode comes with free models of its own. They need no key, and they send what the
            agent reads to `opencode.ai`, not to the model service the user configured. opencode
            even picks one of them when nobody chose a model. In a company, code could leave
            that way without anyone deciding it.

            opencode hides these models when the variable `OPENCODE_DISABLE_FREE_MODELS` is `1`.
            So oillamp sets it by default in `environment.variables`. A lamp's own variables add
            to the default, and a user who wants the free models sets the variable to `"0"`, in
            one lamp or, in `~/.config/oillamp/config.toml`, for all of them.
        """
        given: 'a lamp that sets nothing under `[environment]`'
            var lamp = host.lampPath()
            var environment = { Files.readString(lamp.resolve('.oillamp/session/environment.env')) }
            host.givenConfig(lamp, 'schema_version = 1\n')

        when: 'a session starts'
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS

        then: 'the agent\'s shells hide the free models'
            environment().contains("OPENCODE_DISABLE_FREE_MODELS='1'")

        when: 'the lamp sets a variable of its own, and the next session starts'
            host.givenConfig(lamp, 'schema_version = 1\n[environment]\nvariables = { GOFLAGS = "-mod=mod" }\n')
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS

        then: 'the shells get that variable, and still hide the free models'
            environment().contains("GOFLAGS='-mod=mod'")
            environment().contains("OPENCODE_DISABLE_FREE_MODELS='1'")

        when: 'the user-wide file sets the variable to `"0"`, and the next session starts'
            host.givenGlobalConfig('[environment]\nvariables = { OPENCODE_DISABLE_FREE_MODELS = "0" }\n')
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS

        then: 'opencode offers its free models again, and the lamp\'s own variable is still set'
            environment().contains("OPENCODE_DISABLE_FREE_MODELS='0'")
            environment().contains("GOFLAGS='-mod=mod'")
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** An `oillamp.toml` that asks for `golang-go` and `rustc`, and for the given setup script. */
    private static String imageSettings(String script) {
        "schema_version = 1\n[image]\nextra_apt_packages = [\"golang-go\", \"rustc\"]\nextra_setup_script = '''\n$script\n'''\n"
    }

    /** The tag of the sandbox image that a `--verbose` plan names. */
    private static String imageTag(String console) {
        (console =~ /localhost\/oillamp\/sandbox:[0-9a-f]{16}/)[0]
    }

    /** The Containerfile's `RUN` step for the setup script, its continuation lines joined. */
    private static String setupScriptStep() {
        var lines = Files.readAllLines(IMAGE.resolve('Containerfile'))
        int at = lines.indexOf('ARG EXTRA_SETUP_SCRIPT=""') + 1
        var step = new StringBuilder()
        while (true) {
            var line = lines[at++]
            step.append(line.endsWith('\\') ? line[0..-2] : line).append(' ')
            if (!line.endsWith('\\')) break
        }
        assert step.toString().startsWith('RUN ')
        step.toString().substring('RUN '.length())
    }

    /** Runs a command with `sh -c`, as podman runs a `RUN` step, and returns its exit code and output. */
    private static Map shell(String command, Map<String, String> environment) {
        var builder = new ProcessBuilder('sh', '-c', command).redirectErrorStream(true)
        builder.environment().putAll(environment)
        var process = builder.start()
        var output = process.inputStream.text
        [exitCode: process.waitFor(), output: output]
    }

    /** A program that prints `text`, at `directory/name`. */
    private static Path standInProgram(Path directory, String name, String text) {
        Files.createDirectories(directory)
        var program = directory.resolve(name)
        Files.writeString(program, "#!/bin/sh\necho '$text'\n")
        program.toFile().setExecutable(true)
        program
    }

    /**
     * Runs `command` in bash after the agent's shell profile, as the agent's shells do. The
     * profile reads the session's files from `/oillamp/session`, where the container mounts the
     * lamp's `.oillamp/session`; here the profile is given that directory of the lamp instead.
     */
    private static Map agentShell(Path lamp, Path home, String path, String command) {
        var session = lamp.resolve('.oillamp/session').toString()
        var profile = fileUnderTmp('oillamp-profile')
        Files.writeString(profile, Files.readString(PROFILE).replace('/oillamp/session', "'$session'"))
        var builder = new ProcessBuilder('env', '-i', "HOME=$home", "PATH=$path", "PROFILE=$profile",
                'bash', '-c', '. "$PROFILE"; ' + command)
        var process = builder.redirectErrorStream(true).start()
        var lines = process.inputStream.text.readLines()
        [exitCode: process.waitFor(), lines: lines]
    }

    /** The names of the variables the agent's shell profile exports, as bash reports them. */
    private static List<String> profileExports() {
        var before = fileUnderTmp('oillamp-env-before')
        var after = fileUnderTmp('oillamp-env-after')
        var run = new ProcessBuilder('env', '-i', 'HOME=/nonexistent', 'PATH=/usr/bin:/bin',
                "PROFILE=${PROFILE.toAbsolutePath()}",
                'bash', '-c', 'compgen -e > "$1"; . "$PROFILE"; compgen -e > "$2"',
                'bash', before.toString(), after.toString()).start()
        assert run.waitFor() == 0
        (Files.readAllLines(after) - Files.readAllLines(before)) as List<String>
    }

    private static Path agentHome(Path lamp) {
        Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }.findFirst().orElseThrow()
    }
}
