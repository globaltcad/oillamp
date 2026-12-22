package oillamp

import dev.lamp.LampClient
import dev.cli.LampConfig;
import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.cli.LampExitStatus
import dev.cli.LampEvent
import dev.lamp.LampFailedException
import dev.cli.LampWallpaper
import dev.cli.LampWebPublishing
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title
import sprouts.Tuple

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration

@Title('Configuring a lamp')
@Narrative('''
Each lamp has a settings file, `oillamp.toml`, in its directory. It says, for example, how big the
sandbox's desktop is, whether the screen is recorded, which wallpaper the desktop shows and, most
importantly, where the agent may connect to: the lamp's network policy. Settings for every lamp of
a user can also go into `~/.config/oillamp/config.toml`.

Because the file is the sandbox's policy, oillamp does not quietly ignore a mistake in it. It
refuses the file, with a problem code for the kind of mistake:

- `OIL-CONFIG-001`: the file is not valid TOML;
- `OIL-CONFIG-002`: a key that oillamp does not know;
- `OIL-CONFIG-003`: a value of the wrong type, such as a text where a number belongs;
- `OIL-CONFIG-004`: a value that is not allowed for its key.

`oillamp config <dir> check` checks the settings without starting anything, and
`oillamp config <dir> show-effective` prints what the merged settings mean.
''')
@Subject(OilLamp)
class Configuring_A_Lamp_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def '`oillamp config check` reports every mistake in `oillamp.toml` at once, and names the key of each'() {
        reportInfo """
            Let's consider a settings file with three mistakes in it. If oillamp stopped at the
            first, the user would fix it, run oillamp again, meet the second, and so on. So
            oillamp checks the whole file and reports every mistake together, each with the path
            of the key, the value written there and what was expected, so that the user can fix
            the file in one go.

            The file here has a misspelt key, `display.heigth`; a network range that is not a
            valid one, `10.0.0/8`; and two forwards on the same port, 8000. A forward is a fixed
            tunnel from a port inside the sandbox to one address on the network.
        """
        given: 'an `oillamp.toml` with a misspelt key, a malformed network range, and two forwards on the same port'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                width   = 1920
                heigth  = 1080          # typo

                [[network.rules]]
                label  = "block the intranet"
                action = "deny"
                cidrs  = ["10.0.0/8"]   # not a valid network

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"

                [[network.forwards]]
                name   = "metrics"
                port   = 8000           # already taken by "llm"
                target = "metrics.corp.example.com:9090"
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it exits with the usage status, because the mistake is in the configuration, not on the machine'
            outcome.status() == LampExitStatus.USAGE

        and: 'it reports three errors: an unknown key, `OIL-CONFIG-002`, and bad values, `OIL-CONFIG-004`'
            outcome.errors().size() == 3
            outcome.reported('OIL-CONFIG-002')      // unknown key
            outcome.reported('OIL-CONFIG-004')      // bad value

        and: 'it names the misspelt key `display.heigth`, and suggests `height`'
            outcome.console().contains('display.heigth')
            outcome.console().contains("did you mean 'height'?")

        and: 'it locates the malformed range down to the array element, `network.rules[0].cidrs`'
            outcome.console().contains('network.rules[0].cidrs')
            outcome.console().contains('10.0.0/8')

        and: 'it says that the port of the second forward, `network.forwards[1]`, is already used by "llm"'
            outcome.console().contains('network.forwards[1]')
            outcome.console().contains('already used by "llm"')
    }

    def '`oillamp config check` refuses an unknown key in `oillamp.toml` rather than ignoring it, and suggests the nearest known one'() {
        reportInfo """
            Refusing every unknown key looks strict, and it is on purpose. Let's consider a user
            who wants the network to refuse every connection that no rule allows, and writes
            `default = "deny"` into a table `[netwrok]` instead of `[network]`. If oillamp ignored
            the unknown table, the lamp would go on allowing those connections, and nothing would
            point out the mistake.

            oillamp cannot tell a harmless typo from a dangerous one, so it refuses every unknown
            key with `OIL-CONFIG-002`. An unknown key is almost always a typo, so the message
            suggests the known key closest to it.
        """
        given: 'an `oillamp.toml` that sets `default = "deny"` in a misspelt table `[netwrok]`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [netwrok]
                default = "deny"
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it refuses the key with `OIL-CONFIG-002`, and asks whether `network` was meant'
            outcome.reported('OIL-CONFIG-002')
            outcome.console().contains("did you mean 'network'?")
    }

    def '`oillamp config check` refuses an `oillamp.toml` that does not say which schema version it was written for'() {
        reportInfo """
            Every `oillamp.toml` begins with `schema_version = 1`. With that number, a future
            oillamp can recognise a file written for an older format and convert it, instead of
            guessing what it means. It costs the user one line, and it lets the format change
            later without breaking anyone's lamp. So oillamp refuses a file without it, with
            `OIL-CONFIG-004`, naming `schema_version`.
        """
        given: 'an `oillamp.toml` without `schema_version`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                [display]
                width = 1920
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004`, naming `schema_version`'
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('schema_version')
    }

    def '`oillamp config check` reports an empty `oillamp.toml` as missing its `schema_version`, not as an internal error'() {
        reportInfo """
            An empty file is what someone gets who creates `oillamp.toml` with `touch`. It lacks
            `schema_version`, like any other file without that line, so oillamp reports
            `OIL-CONFIG-004` for it, and not `OIL-INTERNAL-001`, the code with which oillamp
            reports a bug in itself.
        """
        given: 'an empty `oillamp.toml`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '')

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004`, and not `OIL-INTERNAL-001`'
            outcome.reported('OIL-CONFIG-004')
            !outcome.reported('OIL-INTERNAL-001')
    }

    def '`oillamp config check` refuses #mistake with `#code`, and names `#key`'() {
        reportInfo '''
            Each setting allows only some values: a desktop scale from 0.5 to 4.0, a forward on a
            port from 1024 up, a network rule with a label that the log can quote. oillamp refuses
            any other value rather than run the sandbox differently from what the file says. It
            names the key, down to the element of an array of tables such as `network.forwards[0]`,
            so that the user knows which line to fix: `OIL-CONFIG-003` for a value of the wrong
            type, such as a text where a number belongs, and `OIL-CONFIG-004` for any other value
            the key does not allow.
        '''
        given: 'an `oillamp.toml` with #mistake'
            var lamp = host.lampPath()
            host.givenConfig(lamp, toml)

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it exits with the usage status, with one error, `#code`, that names `#key`'
            outcome.status() == LampExitStatus.USAGE
            outcome.errors().size() == 1
            outcome.reported(code)
            outcome.console().contains(key)

        where:
            mistake                                                   | toml                                                                                                   || code             | key
            'a `schema_version` that is a text'                       | 'schema_version = "1"\n'                                                                               || 'OIL-CONFIG-003' | 'schema_version'
            'a `schema_version` newer than this oillamp understands'  | 'schema_version = 2\n'                                                                                 || 'OIL-CONFIG-004' | 'schema_version'
            'a desktop scale of 5'                                    | 'schema_version = 1\n[display]\nscale = 5.0\n'                                                         || 'OIL-CONFIG-004' | 'display.scale'
            'a terminal profile oillamp does not know'                | 'schema_version = 1\n[terminal]\nprofile = "teletype"\n'                                               || 'OIL-CONFIG-004' | 'terminal.profile'
            'a terminal command without `{cmd}`'                      | 'schema_version = 1\n[terminal]\ncommand = ["xterm"]\n'                                                || 'OIL-CONFIG-004' | 'terminal.command'
            'a memory limit that is no size'                          | 'schema_version = 1\n[limits]\nmemory = "lots"\n'                                                      || 'OIL-CONFIG-004' | 'limits.memory'
            'a network rule without a label'                          | 'schema_version = 1\n[[network.rules]]\naction = "deny"\nhosts = ["example.com"]\n'                    || 'OIL-CONFIG-004' | 'network.rules[0].label'
            'a network rule for the hosts `*.*.example.com`'          | 'schema_version = 1\n[[network.rules]]\nlabel = "x"\naction = "deny"\nhosts = ["*.*.example.com"]\n'   || 'OIL-CONFIG-004' | 'network.rules[0].hosts'
            'a network rule for the port `http`'                      | 'schema_version = 1\n[[network.rules]]\nlabel = "x"\naction = "deny"\nports = ["http"]\n'              || 'OIL-CONFIG-004' | 'network.rules[0].ports'
            'a forward named in capitals'                             | 'schema_version = 1\n[[network.forwards]]\nname = "LLM"\nport = 8000\ntarget = "llm.example.com:8000"\n' || 'OIL-CONFIG-004' | 'network.forwards[0].name'
            'a forward on port 80'                                    | 'schema_version = 1\n[[network.forwards]]\nname = "llm"\nport = 80\ntarget = "llm.example.com:8000"\n'   || 'OIL-CONFIG-004' | 'network.forwards[0].port'
            'a forward whose target has no port'                      | 'schema_version = 1\n[[network.forwards]]\nname = "llm"\nport = 8000\ntarget = "llm.example.com"\n'      || 'OIL-CONFIG-004' | 'network.forwards[0].target'
            'an MCP server without a name'                            | 'schema_version = 1\n[[network.mcp]]\nurl = "https://mcp.example.com/mcp"\n'                           || 'OIL-CONFIG-004' | 'network.mcp[0].name'
            'a history budget below 0 GB'                             | 'schema_version = 1\n[history]\nmax_growth_gb = -1\n'                                                  || 'OIL-CONFIG-004' | 'history.max_growth_gb'
    }

    def '`oillamp config check` refuses a forward on port #port, which the sandbox already uses'() {
        reportInfo """
            A forward is a fixed tunnel from a port on 127.0.0.1 inside the sandbox to one address
            on the network. Three of those ports are taken by oillamp itself: 3128 is the egress
            proxy, through which all other outbound traffic goes and which checks it against the
            lamp's network rules; 3129 is where the agent's tools reach the model service
            through oillamp; and 3130 is oillamp's MCP relay, where the harnesses reach the lamp's
            `[[network.mcp]]` servers. A forward on one of these ports would fail to start or,
            worse, receive that port's connections in its place. Traffic the user believes is
            checked against their rules would then not be, or model requests would go somewhere
            else.

            Port 3130 is refused also in a lamp that lists no MCP server. A server can come from
            `~/.config/oillamp/config.toml`, for every lamp, so a lamp's forward on 3130 would
            otherwise stop being valid when the user adds a server there.

            So oillamp refuses such a forward with `OIL-CONFIG-004`, and says what the port is
            used for, so that the user knows which forward to move.
        """
        given: 'an `oillamp.toml` with a forward on the port'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = ${port}
                target = "llm.corp.example.com:8000"
            '''.stripIndent().replace('${port}', port.toString()))

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004`, and says what the sandbox uses the port for'
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains(explanation)

        where:
            port | explanation
            3128 | 'egress proxy'
            3129 | 'model service through oillamp'
            3130 | 'the lamp\'s MCP servers through oillamp'
    }

    def '`oillamp config check` refuses an `llm.forward` that names a forward that does not exist'() {
        reportInfo """
            The table `[llm]` describes the team's own language model, and `llm.forward` names
            the entry of `[[network.forwards]]` that leads to it. (A forward is a fixed tunnel from
            a port inside the sandbox to one address on the network.) A typo in that name would
            otherwise show up much later: the agent's tools could not reach any model, and the
            user would have no idea why. So oillamp refuses it with `OIL-CONFIG-004`, and the
            message lists the forwards that do exist.
        """
        given: 'an `oillamp.toml` with one forward, "llm", and an `llm.forward` that names "language-model"'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"

                [llm]
                forward = "language-model"
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `llm.forward`, and lists the forward "llm"'
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('llm.forward')
            outcome.console().contains('"llm"')
    }

    def 'The commented `oillamp.toml` of a new lamp means oillamp\'s built-in defaults'() {
        reportInfo """
            A new lamp gets an `oillamp.toml` in which the settings are written out with their
            default values and with comments. Most users read this file as the documentation of
            the settings. If it described other values than those oillamp uses when a setting is
            missing, it would be worse than no documentation: confidently wrong.

            The scenario creates a lamp, leaves its file untouched, and checks with
            `oillamp config <dir> show-effective` that the file means the built-in defaults: a
            1920x1080 desktop, GPU `auto`, a clipboard that goes from the user to the agent only,
            16g of memory, and the shipped network policy. That policy allows every connection
            except those its two rules refuse: Eden AI outside its EU endpoint, and the private
            and internal network ranges. It then compares everything `show-effective` prints with
            what it prints for a lamp whose `oillamp.toml` sets nothing, so that every other value
            it prints is checked too. Settings it does not print, such as the timeouts, the
            schedule and the saves, are not checked here.
        """
        given: 'a new lamp, whose `oillamp.toml` is untouched'
            var lamp = host.lampPath()
            host.oillamp.run('at', lamp.toString())

        when: '`oillamp config <dir> show-effective` prints the effective settings'
            var outcome = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'they are the built-in defaults: a 1920x1080 desktop, GPU `auto`, the clipboard going to the agent, 16g of memory'
            outcome.status() == LampExitStatus.SUCCESS
            outcome.console().contains('1920x1080')
            outcome.console().contains('gpu auto')
            outcome.console().contains('clipboard to-agent')
            outcome.console().contains('memory 16g')

        and: 'with the shipped network policy: every connection is allowed, except those its 2 rules refuse'
            outcome.console().contains('default allow')
            outcome.console().contains('2 rule')

        and: 'every setting `show-effective` prints is the same as for a lamp whose `oillamp.toml` sets nothing at all'
            var bare = host.lampPath('bare')
            host.givenConfig(bare, 'schema_version = 1\n')
            host.oillamp.run('at', bare.toString())
            var effective = { Path dir ->
                host.oillamp.run('config', dir.toString(), 'show-effective')
                        .events().find { it instanceof LampEvent.Answer }.text()
            }
            effective(lamp) == effective(bare)

        and: 'only the user may read and write `oillamp.toml` (mode `rw-------`), because it can hold what other users of the machine have no business reading, such as a git name and email under `[git]`, or the requirements for reaching the host'
            java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(lamp.resolve('oillamp.toml'))) == 'rw-------'
    }

    def 'Settings in `~/.config/oillamp/config.toml` apply to every lamp, and a lamp\'s `oillamp.toml` overrides them'() {
        reportInfo """
            Settings in the optional file `~/.config/oillamp/config.toml` apply to every lamp of
            this user. The file exists so that, for example, a company can give its developers the
            address of its language-model service once, instead of writing it into every lamp.

            oillamp merges three sources of settings, and a later one wins over an earlier one:
            its built-in defaults, then `~/.config/oillamp/config.toml`, then the lamp's own
            `oillamp.toml`.

            Tables are merged key by key, but an array replaces the earlier one as a whole. If a
            lamp's `network.rules` were added to those of the user-wide file, the lamp's policy
            would be a combination that nobody wrote down in one place. A lamp that lists rules
            gets exactly those rules.
        """
        given: 'a user-wide file that sets the desktop to 2560x1440, and has a rule allowing a company mirror'
            host.givenGlobalConfig('''
                [display]
                width  = 2560
                height = 1440

                [[network.rules]]
                label  = "company mirror"
                action = "allow"
                hosts  = ["nexus.corp.example.com"]
            '''.stripIndent())

        and: 'a lamp that sets only the width, to 3840, and lists one rule of its own'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                width = 3840

                [[network.rules]]
                label  = "no intranet"
                action = "deny"
                cidrs  = ["10.0.0.0/8"]
            '''.stripIndent())

        when: '`oillamp at <dir> --dry-run` prints the settings the session would use'
            var outcome = host.oillamp.run('at', lamp.toString(), '--dry-run')

        then: 'the lamp\'s width wins, and the height still comes from the user-wide file'
            outcome.console().contains('3840x1440')

        and: 'the lamp has 1 rule: its own rule replaced the user-wide one, rather than being added to it'
            outcome.console().contains('1 rule')
    }

    def '`oillamp config check` reports an `oillamp.toml` that is not valid TOML with a problem code of its own'() {
        reportInfo """
            Before oillamp can check any setting, the file has to be valid TOML. oillamp reports a
            syntax error, such as a table header without its closing bracket, with a code of its
            own, `OIL-CONFIG-001`. The user can then tell at once that a bracket or a quote is
            wrong, and not the name of a key.
        """
        given: 'an `oillamp.toml` whose `[display` header lacks its closing bracket'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [display
                width = 1920
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-001`, and exits with the usage status'
            outcome.reported('OIL-CONFIG-001')
            outcome.status() == LampExitStatus.USAGE
    }

    def '`timeouts.container_ready_seconds` sets how long `oillamp at` waits for the sandbox, and it waits twice as long after building the image'() {
        reportInfo """
            `timeouts.container_ready_seconds` is how long oillamp waits for the sandbox's desktop
            and shell to come up before it gives up. A slow machine needs more time. The first
            start straight after the sandbox image was built is slower still, because nothing is
            cached yet, so oillamp waits twice as long then.

            The scenario sets 90 seconds, and reads the wait from the plan that
            `oillamp at --dry-run` prints: once while the image still has to be built, and once
            when it exists.
        """
        given: 'an `oillamp.toml` with `container_ready_seconds = 90`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [timeouts]
                container_ready_seconds = 90
            '''.stripIndent())

        when: '`oillamp at <dir> --dry-run` runs while the image still has to be built'
            var afterABuild = host.oillamp.run('at', lamp.toString(), '--dry-run')

        then: 'the plan waits up to 180 seconds for the sandbox'
            afterABuild.steps().any { it.contains('ready (up to 180s)') }

        when: 'the image exists, and `oillamp at <dir> --dry-run` runs again'
            host.machine { it.commandSucceeding('podman image exists', '') }
            var withTheImage = host.oillamp.run('at', lamp.toString(), '--dry-run')

        then: 'the plan waits up to 90 seconds'
            withTheImage.steps().any { it.contains('ready (up to 90s)') }
    }

    def 'Windows on the sandbox\'s desktop float, unless `display.windows` asks for tiling'() {
        reportInfo """
            `display.windows` decides how the sandbox's desktop arranges its windows.
            `"floating"`, the default, works as on most desktops: a window opens at its own size,
            moves by its title bar and resizes by its edges. `"tiling"` divides the screen among
            the windows, so that none covers another.

            oillamp passes the setting to the sandbox in `.oillamp/session/runtime.env`, the file
            of environment variables that a session starts with. The sandbox turns the word into
            configuration of its compositor, the program that draws the windows, so oillamp
            accepts only these two words, and refuses any other with `OIL-CONFIG-004`.
        """
        given: 'an `oillamp.toml` with `windows = "tiling"`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                windows = "tiling"
            '''.stripIndent())

        when: '`oillamp at <dir>` starts a session'
            host.oillamp.run('at', lamp.toString())
            var runtimeEnv = java.nio.file.Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: '`runtime.env` tells the sandbox to tile'
            runtimeEnv.contains("OILLAMP_WINDOWS='tiling'")

        when: '`oillamp.toml` says nothing about windows'
            host.givenConfig(lamp, 'schema_version = 1\n')
            var effective = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: '`oillamp config <dir> show-effective` says that the windows float'
            effective.console().contains('floating windows')

        when: '`oillamp.toml` sets `windows = "stacking"`, and `oillamp config <dir> check` runs'
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                windows = "stacking"
            '''.stripIndent())
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it refuses the value with `OIL-CONFIG-004`, and names the two values that work'
            checked.status() == LampExitStatus.USAGE
            checked.reported('OIL-CONFIG-004')
            checked.console().contains('"floating" or "tiling"')
    }

    def '`oillamp at` saves settings from a TOML file on first start and merges later inline updates'() {
        reportInfo """
            A setup script passes a TOML file to `--apply-config` to start a new lamp with a
            package mirror allow rule and an MCP server for company documentation. oillamp
            saves the settings in the lamp's `oillamp.toml` and configures the MCP relay for
            the first session.

            The script uses `--apply-config-toml` to replace the `company-docs` entry by name
            and set the proxy fallback to `allow`. With `--dry-run`, oillamp reports the
            proposed fallback and rule count without changing `oillamp.toml`. After the script
            applies the same update twice, the next plain `oillamp at` still reports the new
            fallback. The file holds one MCP server entry at the new URL and the original
            package mirror rule.
        """
        given: 'a new lamp path and a setup file with a deny fallback, a package mirror allow rule, and the `company-docs` MCP server'
            var lamp = host.lampPath()
            var file = lamp.resolve('oillamp.toml')
            var setup = Files.writeString(tmp.resolve('lamp-setup.toml'), '''
                [network]
                default = "deny"

                [[network.rules]]
                label = "package mirror"
                action = "allow"
                hosts = ["packages.example.com"]

                [[network.mcp]]
                name = "company-docs"
                url = "https://mcp.example.com/v1"
                '''.stripIndent())
            var update = '''
                network.default = "allow"

                [[network.mcp]]
                name = "company-docs"
                url = "https://mcp.example.com/v2"
                '''.stripIndent()
            var toml = new com.fasterxml.jackson.dataformat.toml.TomlMapper()

        when: 'the script starts the new lamp with `--apply-config <file>`'
            var started = host.oillamp.run('at', lamp.toString(), '--apply-config', setup.toString())
            var first = Files.readString(file)

        then: 'oillamp reports a deny fallback and one rule, saves the fallback and MCP server URL, and sets `OILLAMP_MCP_PORT` to `3130` in the session environment file'
            started.status() == LampExitStatus.SUCCESS
            started.console().contains('network: default deny, 1 rule')
            toml.readTree(first).at('/network/default').asText() == 'deny'
            toml.readTree(first).at('/network/mcp/0/url').asText() == 'https://mcp.example.com/v1'
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_MCP_PORT='3130'")

        when: 'the script previews the new proxy fallback and MCP server URL with `--apply-config-toml` and `--dry-run`'
            var preview = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', update, '--dry-run')

        then: 'the preview reports an allow fallback and one rule, and `oillamp.toml` is unchanged'
            preview.status() == LampExitStatus.SUCCESS
            preview.console().contains('network: default allow, 1 rule')
            Files.readString(file) == first

        when: 'the script applies the same inline TOML twice and then starts the lamp without either apply option'
            var changed = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', update)
            var saved = Files.readString(file)
            var reapplied = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', update)
            var restarted = host.oillamp.run('at', lamp.toString())

        then: 'the final start reports an allow fallback and one rule; `oillamp.toml` still has the first update, with one MCP server at the new URL and the original mirror rule'
            changed.status() == LampExitStatus.SUCCESS
            reapplied.status() == LampExitStatus.SUCCESS
            restarted.status() == LampExitStatus.SUCCESS
            restarted.console().contains('network: default allow, 1 rule')
            toml.readTree(saved).at('/network/default').asText() == 'allow'
            toml.readTree(saved).at('/network/mcp').size() == 1
            toml.readTree(saved).at('/network/mcp/0/url').asText() == 'https://mcp.example.com/v2'
            toml.readTree(saved).at('/network/rules') == toml.readTree(first).at('/network/rules')
            Files.readString(file) == saved
    }

    def '`oillamp at --apply-config-toml` saves a lamp override without copying inherited settings'() {
        reportInfo """
            A user sets a desktop size and a package mirror allow rule in
            `~/.config/oillamp/config.toml` for all their lamps. To make a new lamp deny
            proxy connections that match no rule, the user passes `network.default = "deny"`
            to `--apply-config-toml`. oillamp saves the override in the lamp's `oillamp.toml`
            and continues to read the desktop size and mirror rule from the user-wide file.

            On a later start, the user replaces the mirror rule with an empty rule list and
            configures a documentation MCP server. The regenerated `~/AGENTS.md` says outbound
            web access is blocked and points the agent to the MCP server.
        """
        given: 'a new lamp path and a user-wide TOML file with a 2560×1440 desktop and one allow rule'
            var lamp = host.lampPath()
            host.givenGlobalConfig('''
                [display]
                width = 2560
                height = 1440

                [network]
                default = "allow"

                [[network.rules]]
                label = "company package mirror"
                action = "allow"
                hosts = ["packages.example.com"]
                ports = [443]
            '''.stripIndent())

        when: 'the user starts the new lamp with `network.default = "deny"` passed to `--apply-config-toml`'
            var created = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'network.default = "deny"')

        then: 'the first start reports a 2560×1440 desktop, a deny fallback, and one network rule'
            created.status() == LampExitStatus.SUCCESS
            created.console().contains('2560x1440')
            created.console().contains('network: default deny, 1 rule')

        and: '`oillamp.toml` contains the deny fallback but no desktop settings or network rules, and the agent guide names the inherited mirror rule'
            var saved = new com.fasterxml.jackson.dataformat.toml.TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/network/default').asText() == 'deny'
            saved.at('/display/width').isMissingNode()
            saved.at('/display/height').isMissingNode()
            saved.at('/network/rules').isMissingNode()
            var guide = Files.list(lamp).withCloseable { entries ->
                entries.filter { it.fileName.toString().startsWith('agent-lamp-') }
                       .findFirst().orElseThrow().resolve('AGENTS.md')
            }
            Files.readString(guide).contains('company package mirror')

        when: 'the user starts the same lamp without `--apply-config-toml`'
            var restarted = host.oillamp.run('at', lamp.toString())

        then: 'startup reports the same configuration, and the guide describes the mirror exception without assuming search is available'
            restarted.status() == LampExitStatus.SUCCESS
            restarted.console().contains('2560x1440')
            restarted.console().contains('network: default deny, 1 rule')
            var restrictedGuide = Files.readString(guide)
            restrictedGuide.contains('Allow: company package mirror; hosts: packages.example.com; ports: 443')
            restrictedGuide.contains('Outbound web access is denied by default.')
            restrictedGuide.contains('Assume `lamp search` is unavailable unless\nthe policy explicitly permits the search engines it uses.')
            restrictedGuide.contains('Use `lamp fetch` and\ndownload packages only from permitted destinations.')
            restrictedGuide.contains('web tools in your agent harness and by any other installed search or fetch tools.')

        when: 'the user starts again with an empty rule list and a company documentation MCP server'
            var blocked = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', '''
                [network]
                rules = []

                [[network.mcp]]
                name = "company-docs"
                url = "https://mcp.example.com/mcp"
                '''.stripIndent())

        then: 'the regenerated guide describes blocked web access and points the agent to the configured MCP server'
            blocked.succeeded()
            var blockedGuide = Files.readString(guide)
            blockedGuide.contains('Outbound web access is blocked for this session.')
            blockedGuide.contains('`lamp search`, `lamp fetch`,\nand any other search or fetch tool that needs outbound web access from this\nsandbox will not work.')
            blockedGuide.contains('Use the configured MCP servers listed below')
            blockedGuide.contains('`company-docs`')
            !blockedGuide.contains('company package mirror')
            !blockedGuide.contains('### Searching and reading the web')
    }

    def '`oillamp at --apply-config-toml` cannot recreate `oillamp.toml` while the lamp is locked'() {
        reportInfo """
            The lamp lock protects configuration writes even when `oillamp.toml` is missing.
            If another process holds `.oillamp/lock`, oillamp refuses the start with
            `LAMP_BUSY` before it can recreate the file from supplied TOML.
        """
        given: 'an initialized lamp whose `oillamp.toml` has been removed'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).status() == LampExitStatus.SUCCESS
            var config = lamp.resolve('oillamp.toml')
            Files.delete(config)

        and: 'an exclusive lock on `.oillamp/lock` simulates another process holding the lamp'
            var channel = FileChannel.open(lamp.resolve('.oillamp/lock'), StandardOpenOption.WRITE)
            var held = channel.lock()

        when: 'the user tries to start the locked lamp with `network.default = "deny"` passed to `--apply-config-toml`'
            var refused = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'network.default = "deny"')

        then: 'oillamp returns `LAMP_BUSY` and leaves `oillamp.toml` absent'
            refused.status() == LampExitStatus.LAMP_BUSY
            Files.notExists(config)

        cleanup:
            held?.release()
            channel?.close()
    }

    def '`oillamp at --apply-config-toml` rejects an invalid network fallback without saving it'() {
        reportInfo """
            Both a dry run and a real start validate the configuration after merging the
            supplied TOML. The proxy fallback `network.default` accepts `allow` or `deny`.
            If a setup script supplies `off`, oillamp rejects the update. An existing
            `oillamp.toml` keeps its original contents, and a first start does not create
            the lamp directory.
        """
        given: 'an `oillamp.toml` with `network.default = "allow"`'
            var lamp = host.lampPath()
            var original = 'schema_version = 1\nnetwork.default = "allow"\n'
            host.givenConfig(lamp, original)

        when: 'the script tries `network.default = "off"` first with `--dry-run` and then without it'
            var preview = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'network.default = "off"', '--dry-run')
            var afterPreview = Files.readString(lamp.resolve('oillamp.toml'))
            var start = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'network.default = "off"')

        then: 'both commands return `USAGE` and report `OIL-CONFIG-004`, and the file still matches its original contents after each attempt'
            preview.status() == LampExitStatus.USAGE
            preview.reported('OIL-CONFIG-004')
            start.status() == LampExitStatus.USAGE
            start.reported('OIL-CONFIG-004')
            afterPreview == original
            Files.readString(lamp.resolve('oillamp.toml')) == original

        when: 'the script supplies the same invalid setting for a lamp that does not exist'
            var missing = host.lampPath('missing')
            var refused = host.oillamp.run('at', missing.toString(), '--apply-config-toml', 'network.default = "off"')

        then: 'oillamp returns `USAGE` without creating the lamp directory'
            refused.status() == LampExitStatus.USAGE
            Files.notExists(missing)
    }

    def '`oillamp at --apply-config-toml` reports a busy lamp even before the first start writes its identity'() {
        reportInfo """
            A first start can hold `.oillamp/lock` while still writing the lamp identity.
            The held lock is enough for oillamp to reject a second start with `LAMP_BUSY`.
            Even if the second start requests automatic installation and Podman is missing,
            oillamp neither writes `oillamp.toml` nor runs a package installation step.
        """
        given: 'a host without Podman and a lamp with a held lock and only a temporary identity file, simulating an unfinished first start'
            var lamp = host.lampPath()
            var state = Files.createDirectories(lamp.resolve('.oillamp'))
            Files.writeString(state.resolve('.oillamp-identity.tmp'), '{}')
            var channel = FileChannel.open(state.resolve('lock'), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            var held = channel.lock()
            host.machine { it.withoutPodman() }

        when: 'a second start passes `host.auto_install = true` to `--apply-config-toml`'
            var refused = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'host.auto_install = true')

        then: 'the second start returns `LAMP_BUSY`, leaves `oillamp.toml` absent, and records no `InstallPackages` step'
            refused.status() == LampExitStatus.LAMP_BUSY
            Files.notExists(lamp.resolve('oillamp.toml'))
            !refused.stepKinds().contains('InstallPackages')

        cleanup:
            held?.release()
            channel?.close()
    }

    def '`oillamp config <dir> apply-toml` can edit a lamp file rewritten by `--apply-config-toml`'() {
        reportInfo """
            When `--apply-config-toml` rewrites the `oillamp.toml` generated on first start,
            oillamp preserves the existing decimal `display.scale` and `web.ports` table.
            The user can still save a named web port with `oillamp config <dir> apply-toml`.
        """
        given: 'a lamp with the `oillamp.toml` generated by a plain `oillamp at`'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var config = lamp.resolve('oillamp.toml')
            var toml = new com.fasterxml.jackson.dataformat.toml.TomlMapper()
            var original = toml.readTree(Files.readString(config))
            var patch = '''
                network.default = "deny"
                [host_access]
                checker_instructions = "Text containing \'\'\' inside a string."
                [[network.mcp]]
                name = "company-docs"
                url = "https://mcp.example.com/mcp"
                '''.stripIndent()

        when: 'the user applies a deny fallback, a `host_access.checker_instructions` string containing three single quotes in a row, and the `company-docs` MCP server'
            var applied = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', patch)
            var updated = toml.readTree(Files.readString(config))

        then: 'startup succeeds, and the file contains the deny fallback and the original `display.scale` and `web.ports` values'
            applied.succeeded()
            updated.at('/network/default').asText() == 'deny'
            updated.at('/display/scale') == original.at('/display/scale')
            updated.at('/web/ports') == original.at('/web/ports')

        when: 'the user runs `oillamp config <dir> apply-toml \'web.ports = { site = 8080 }\'`'
            var web = host.oillamp.run('config', lamp.toString(), 'apply-toml', 'web.ports = { site = 8080 }')
            var edited = toml.readTree(Files.readString(config))

        then: 'the command succeeds, and `oillamp.toml` contains `web.ports.site = 8080` and still the `company-docs` MCP server'
            web.succeeded()
            edited.at('/web/ports/site').asInt() == 8080
            edited.at('/network/mcp/0/name').asText() == 'company-docs'
    }

    def '`oillamp at --apply-config-toml` sets owner-only permissions on an existing `.oillamp` directory'() {
        given: 'a lamp path with an empty `.oillamp` directory and permissions `rwxr-xr-x`'
            var lamp = host.lampPath()
            var state = Files.createDirectories(lamp.resolve('.oillamp'))
            Files.setPosixFilePermissions(state, PosixFilePermissions.fromString('rwxr-xr-x'))

        when: 'the user starts the lamp with `network.default = "deny"` passed to `--apply-config-toml`'
            var started = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'network.default = "deny"')

        then: 'startup succeeds and `.oillamp` has permissions `rwx------`'
            started.succeeded()
            PosixFilePermissions.toString(Files.getPosixFilePermissions(state)) == 'rwx------'
    }

    def '`oillamp at --apply-config-toml` saves and updates the lamp\'s wallpaper'() {
        reportInfo """
            A user can set `display.wallpaper` with `--apply-config-toml` on the first start or a
            later start. oillamp saves the choice in `oillamp.toml` and passes it to the sandbox in
            `runtime.env`, so a restart can use the saved wallpaper without another overlay.
            Both the startup overlay and `oillamp config check` accept only `lamp`, `waves`,
            `waves-light` and `waves-dark`.
        """
        given: 'a lamp path where no lamp exists yet'
            var lamp = host.lampPath()

        when: 'the user starts the new lamp with the old `lamp` wallpaper in the overlay'
            var made = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.wallpaper = "lamp"')

        then: 'oillamp saves `lamp` in `oillamp.toml` and passes it to the sandbox in `runtime.env`'
            made.status() == LampExitStatus.SUCCESS
            Files.readString(lamp.resolve('oillamp.toml')).contains('wallpaper = "lamp"')
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_WALLPAPER='lamp'")

        when: 'the user restarts the lamp without an overlay'
            var restarted = host.oillamp.run('at', lamp.toString())

        then: 'the restarted session still receives the explicitly chosen `lamp` wallpaper'
            restarted.succeeded()
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_WALLPAPER='lamp'")

        when: 'the user starts the existing lamp with `display.wallpaper = "waves-light"` in a new overlay'
            var updated = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.wallpaper = "waves-light"')
            var updatedSettings = Files.readString(lamp.resolve('oillamp.toml'))

        then: '`oillamp.toml` and `runtime.env` both contain the new wallpaper, `waves-light`'
            updated.succeeded()
            updatedSettings.contains('wallpaper = "waves-light"')
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_WALLPAPER='waves-light'")

        when: 'the user creates a second lamp without an overlay'
            var plain = host.lampPath('plain')
            var started = host.oillamp.run('at', plain.toString())

        then: 'the generated configuration shows the dark waves as a default, not an explicit setting'
            started.succeeded()
            var defaults = Files.readString(plain.resolve('oillamp.toml'))
            defaults.contains('# wallpaper = "waves-dark"')
            defaults.contains('"lamp": the lamp on a panel')
            defaults.contains('"waves-light", "waves-dark"')

        and: 'the sandbox receives the waves and their dark background colour'
            var runtime = Files.readString(plain.resolve('.oillamp/session/runtime.env'))
            runtime.contains("OILLAMP_WALLPAPER='waves-dark'")
            runtime.contains("OILLAMP_BACKGROUND='#15121c'")

        when: 'the user tries to update the existing lamp with `display.wallpaper = "beach"`'
            var wrong = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.wallpaper = "beach"')

        then: 'oillamp names the four accepted wallpapers and leaves `oillamp.toml` unchanged'
            wrong.status() == LampExitStatus.USAGE
            wrong.reported('OIL-CONFIG-004')
            wrong.console().contains('"lamp", "waves", "waves-light" or "waves-dark"')
            Files.readString(lamp.resolve('oillamp.toml')) == updatedSettings

        when: 'the user instead writes `display.wallpaper = "beach"` in `oillamp.toml` and runs `oillamp config <dir> check`'
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                wallpaper = "beach"
            '''.stripIndent())
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: '`oillamp config check` also reports `OIL-CONFIG-004` and names the four accepted wallpapers'
            checked.status() == LampExitStatus.USAGE
            checked.reported('OIL-CONFIG-004')
            checked.console().contains('"lamp", "waves", "waves-light" or "waves-dark"')
    }

    def '`oillamp at --apply-config-toml` saves and updates the wallpaper\'s background colour'() {
        reportInfo """
            The `waves` wallpaper has no colour of its own. A user can set `display.background`
            with `--apply-config-toml` and change it later without changing `display.wallpaper`.
            With no background setting, oillamp passes the selected wallpaper's default colour to
            the sandbox. A custom colour must start with `#` and contain exactly six hexadecimal digits.
        """
        given: 'a lamp path where no lamp exists yet'
            var lamp = host.lampPath()

        when: 'the user starts the new lamp with `waves` and `#1b2a44` in the overlay'
            var made = host.oillamp.run('at', lamp.toString(), '--apply-config-toml',
                    'display = { wallpaper = "waves", background = "#1b2a44" }')

        then: 'oillamp saves `#1b2a44` in `oillamp.toml` and passes it to the sandbox in `runtime.env`'
            made.status() == LampExitStatus.SUCCESS
            Files.readString(lamp.resolve('oillamp.toml')).contains('background = "#1b2a44"')
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_BACKGROUND='#1b2a44'")

        when: 'the user starts the existing lamp with only `display.background = "#ffffff"` in a new overlay'
            var updated = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.background = "#ffffff"')
            var updatedSettings = Files.readString(lamp.resolve('oillamp.toml'))

        then: 'oillamp saves the new colour and passes `waves` and `#ffffff` to the sandbox'
            updated.succeeded()
            updatedSettings.contains('background = "#ffffff"')
            var updatedEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))
            updatedEnv.contains("OILLAMP_WALLPAPER='waves'")
            updatedEnv.contains("OILLAMP_BACKGROUND='#ffffff'")

        when: 'the user creates another lamp with `display.wallpaper = "waves-dark"` and no background setting'
            var dark = host.lampPath('dark')
            host.oillamp.run('at', dark.toString(), '--apply-config-toml', 'display.wallpaper = "waves-dark"')

        then: 'the overlay saves no background setting and the sandbox receives `#15121c`, the colour of `waves-dark`'
            new com.fasterxml.jackson.dataformat.toml.TomlMapper().readTree(Files.readString(dark.resolve('oillamp.toml')))
                    .at('/display/background').isMissingNode()
            Files.readString(dark.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_BACKGROUND='#15121c'")

        when: 'the user tries to start the existing lamp with `display.background = "navy"`'
            var wrong = host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.background = "navy"')

        then: 'oillamp gives `#15121c` as an example and leaves `oillamp.toml` unchanged'
            wrong.status() == LampExitStatus.USAGE
            wrong.reported('OIL-CONFIG-004')
            wrong.console().contains('a colour such as "#15121c"')
            Files.readString(lamp.resolve('oillamp.toml')) == updatedSettings

        when: 'the user runs `oillamp config <dir> check` on a file with `display.background = "#123; exec foot"`'
            host.givenConfig(lamp, '''
                schema_version = 1

                [display]
                background = "#123; exec foot"
            '''.stripIndent())
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: '`oillamp config check` rejects the value and gives the same example colour'
            checked.status() == LampExitStatus.USAGE
            checked.console().contains('a colour such as "#15121c"')
    }

    def 'The Java API sets wallpaper and background on the first start without replacing saved preferences'() {
        reportInfo """
            An application chooses the appearance of a new lamp with `ConfigInput.FirstStart.display`,
            given a wallpaper and a background colour, and sends it in `CliCommand.At` to
            `LampClient.at`. The client passes the choices to the engine as `--apply-config-toml`,
            with a private launch setting, in the engine's environment, that tells the engine to
            apply them only if `oillamp.toml` is absent. A later start keeps the saved preferences.

            `FirstStart.display` rejects an invalid colour before the application starts the engine.
        """
        given: 'a lamp path where no lamp exists yet'
            var lamp = host.lampPath()

        when: 'the application starts a new lamp configured with `LampWallpaper.WAVES_LIGHT`'
            var running = host.client.at(CliCommand.At.of(lamp).withConfig(CliCommand.ConfigInput.FirstStart.display(Optional.of(LampWallpaper.WAVES_LIGHT), Optional.empty())))
            var up = running.awaitRunning(Duration.ofSeconds(30))
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))
            running.close()

        then: 'the application passes a TOML overlay containing only `display.wallpaper`'
            up
            host.engines.first().arguments == ['at', lamp.toString(), '--embedded', '--apply-config-toml',
                                               '[display]\nwallpaper = "waves-light"\n']

        and: 'the engine saves `waves-light` and passes it to the first session in `runtime.env`'
            runtimeEnv.contains("OILLAMP_WALLPAPER='waves-light'")
            Files.readString(lamp.resolve('oillamp.toml')).contains('wallpaper = "waves-light"')

        when: 'the application starts another new lamp with `LampWallpaper.WAVES` and a `#202833` background'
            var other = host.lampPath('other')
            var second = host.client.at(CliCommand.At.of(other).withConfig(CliCommand.ConfigInput.FirstStart.display(Optional.of(LampWallpaper.WAVES), Optional.of('#202833'))))
            var secondUp = second.awaitRunning(Duration.ofSeconds(30))
            second.close()
            var originalSettings = Files.readString(other.resolve('oillamp.toml'))

        then: 'the application passes both choices in one TOML overlay and the engine saves the background colour'
            secondUp
            host.engines.last().arguments == ['at', other.toString(), '--embedded', '--apply-config-toml',
                                              '[display]\nwallpaper = "waves"\nbackground = "#202833"\n']
            originalSettings.contains('background = "#202833"')

        when: 'the application restarts the second lamp with `LampWallpaper.WAVES_DARK` and a `#ffffff` background'
            var events = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var restarted = host.client.onEvent { events.add(it) }.at(CliCommand.At.of(other).withConfig(CliCommand.ConfigInput.FirstStart.display(Optional.of(LampWallpaper.WAVES_DARK), Optional.of('#ffffff'))))
            var restartedUp = restarted.awaitRunning(Duration.ofSeconds(30))
            var restartedEnv = Files.readString(other.resolve('.oillamp/session/runtime.env'))
            restarted.close()

        then: 'the application still passes its choices to the engine as an overlay'
            restartedUp
            host.engines.last().arguments == ['at', other.toString(), '--embedded', '--apply-config-toml',
                                              '[display]\nwallpaper = "waves-dark"\nbackground = "#ffffff"\n']

        and: 'the engine keeps `oillamp.toml` intact, uses its saved wallpaper and colour, and tells the application why'
            Files.readString(other.resolve('oillamp.toml')) == originalSettings
            restartedEnv.contains("OILLAMP_WALLPAPER='waves'")
            restartedEnv.contains("OILLAMP_BACKGROUND='#202833'")
            events.find { it instanceof LampEvent.Info && it.text().contains('the application\'s choices apply only') }

        when: 'the application gives `FirstStart.display` the word "navy" as the background'
            CliCommand.ConfigInput.FirstStart.display(Optional.empty(), Optional.of('navy'))

        then: 'it throws an `IllegalArgumentException`'
            thrown(IllegalArgumentException)
    }

    def '`LampClient.at` applies an overlay file and inline TOML to the lamp, and joining or reading its settings applies none'() {
        reportInfo '''
            An application can give `CliCommand.At` a TOML file as its `ConfigInput.File`, before the
            file exists. When the application calls `LampClient.at`, the engine reads the file and
            applies its settings, which `oillamp.toml` then saves. The application can later give
            `ConfigInput.Inline` to change the saved wallpaper while keeping the saved background
            colour. Joining a running session, or reading its settings with
            `CliCommand.Config.ShowEffective`, applies no overlay.
        '''
        given: 'a new lamp, a relative overlay path, and an engine environment with the first-start-only setting enabled'
            host.machine { it.environmentVariable('PWD', tmp.toString())
                             .environmentVariable('OILLAMP_APPLY_CONFIG_TOML_IF_ABSENT', '1') }
            var lamp = host.lampPath()
            var config = lamp.resolve('oillamp.toml')
            var file = Path.of('desktop settings.toml')
            assert host.engines.isEmpty() && Files.notExists(lamp) && Files.notExists(tmp.resolve(file))

        when: 'the application writes the overlay file and starts the lamp with it'
            Files.writeString(tmp.resolve(file), 'display = { wallpaper = "waves", background = "#202833" }')
            var running = host.client.at(CliCommand.At.of(lamp).withConfig(new CliCommand.ConfigInput.File(file)))
            var up = running.awaitRunning(Duration.ofSeconds(30))
            var saved = Files.readString(config)

        then: '`at` passes `--apply-config` and the engine saves `waves` and `#202833` in `oillamp.toml`'
            up
            host.engines.first().arguments == ['at', lamp.toString(), '--embedded', '--apply-config', file.toString()]
            saved.contains('wallpaper = "waves"')
            saved.contains('background = "#202833"')

        when: 'the application joins the current session, and reads the settings'
            var joined = host.client.join(lamp).withCloseable { it.awaitRunning(Duration.ofSeconds(30)) }
            host.settingsPage(lamp).web()

        then: '`follow` and `config show-effective` receive no overlay and `oillamp.toml` still has the original appearance'
            joined
            host.engines[1].arguments == ['follow', lamp.toString(), '--embedded']
            host.engines[2].arguments == ['config', lamp.toString(), 'show-effective', '--embedded']
            Files.readString(config) == saved

        when: 'the application closes the first session and starts the lamp again with inline TOML for the wallpaper'
            running.close()
            var toml = '# Keep the saved background\ndisplay.wallpaper = "waves-light"\n'
            var restarted = host.client.at(CliCommand.At.of(lamp).withConfig(new CliCommand.ConfigInput.Inline(toml)))
            var restartedUp = restarted.awaitRunning(Duration.ofSeconds(30))
            var updated = Files.readString(config)
            var runtime = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: '`at` passes the inline TOML as one argument and the engine saves and uses `waves-light` with `#202833`'
            restartedUp
            host.engines.last().arguments == ['at', lamp.toString(), '--embedded', '--apply-config-toml', toml]
            updated.contains('wallpaper = "waves-light"')
            updated.contains('background = "#202833"')
            runtime.contains("OILLAMP_WALLPAPER='waves-light'")
            runtime.contains("OILLAMP_BACKGROUND='#202833'")

        cleanup:
            restarted?.close()
            running?.close()
    }

    def 'oillamp keeps the sandbox on Eden AI\'s EU endpoint, whatever the host\'s environment says'() {
        reportInfo """
            Let's consider a team whose requests to language models must stay in the EU. Inside
            the sandbox, pi and opencode are set up to use Eden AI's EU endpoint and nothing else.
            Two things could undo that: the user's own `EDENAI_BASE_URL`, if oillamp copied it
            into the sandbox, and a tool in the sandbox that ignores these settings. So oillamp
            does not copy `EDENAI_BASE_URL` from the host, and the network policy it writes into
            a new lamp's `oillamp.toml` refuses the global endpoint, `api.edenai.run`, by name.

            The key, `EDENAI_API_KEY`, is not copied either. oillamp keeps it on the host and adds
            it to each model request on the way out, so there is no key in the sandbox that a tool
            could take elsewhere.

            The agent's guide `~/AGENTS.md` tells the agent about this, so that it does not look
            for a way around it. When a lamp's own rules leave out the rule for `api.edenai.run`,
            the guide no longer claims that the policy refuses it.
        """
        given: 'a host whose environment holds an Eden AI key, and points `EDENAI_BASE_URL` at the global endpoint'
            host.machine {
                it.environmentVariable('EDENAI_API_KEY', 'a-key')
                  .environmentVariable('EDENAI_BASE_URL', 'https://api.edenai.run/v3')
                  .environmentVariable('EDENAI_EU_ONLY', '')
            }
            var lamp = host.lampPath()

        when: '`oillamp at <dir>` creates a lamp and starts its session'
            host.oillamp.run('at', lamp.toString())
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))
            var agentHome = Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }
                                            .findFirst().orElseThrow()
            var guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'neither the key nor `EDENAI_BASE_URL` is in the sandbox\'s `runtime.env`'
            !runtimeEnv.contains('a-key')
            !runtimeEnv.contains('EDENAI_API_KEY')
            !runtimeEnv.contains('EDENAI_BASE_URL')

        and: 'the new `oillamp.toml` has a rule that refuses `api.edenai.run`, which the user can see and remove'
            var toml = Files.readString(lamp.resolve('oillamp.toml'))
            toml.contains('label  = "Eden AI only through its EU endpoint"')
            toml.contains('hosts  = ["api.edenai.run"]')

        and: '`~/AGENTS.md` tells the agent that models are reached through oillamp, that only EU models are offered, and that `api.edenai.run` is refused'
            guide.contains('through oillamp')
            guide.contains('Only models served in the EU are offered')
            guide.contains('`api.edenai.run`, is refused by the network policy')

        when: 'the lamp\'s `oillamp.toml` lists its own rules without that one, and `oillamp at <dir>` starts the session again'
            host.givenConfig(lamp, '''
                schema_version = 1

                [[network.rules]]
                label  = "block private, internal and loopback ranges"
                action = "deny"
                cidrs  = ["10.0.0.0/8"]
            '''.stripIndent())
            host.oillamp.run('at', lamp.toString())
            guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'the guide still says that only EU models are offered, but no longer that the policy refuses `api.edenai.run`'
            guide.contains('Only models served in the EU are offered')
            !guide.contains('is refused by the network policy')
    }

    def '`oillamp config check` checks the same merged settings that a session would use'() {
        reportInfo """
            A session merges the user-wide file `~/.config/oillamp/config.toml` with the lamp's
            own `oillamp.toml`. So `oillamp config <dir> check` checks both. If it read only the
            lamp's file, it could call a configuration valid that `oillamp at` then refuses.
        """
        given: 'a valid `oillamp.toml`, and a user-wide file that sets a desktop width of 10 pixels'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            host.givenGlobalConfig('''
                [display]
                width = 10
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004`, and locates the mistake in `~/.config/oillamp/config.toml`'
            outcome.status() == LampExitStatus.USAGE
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('.config/oillamp/config.toml')
    }

    def 'A value in the sandbox\'s `runtime.env` stays a value, whatever characters it holds'() {
        reportInfo """
            `.oillamp/session/runtime.env` holds the environment variables of a session. The
            container's first process reads it with `source`, as container root, and so does every
            shell of the agent. A value that closed its quotes could therefore run a command. The
            values come from, among other places, the name of the lamp's directory and the host's
            environment. So the scenario tries both with quotes, `\$(...)`, backticks and spaces,
            and then has bash `source` the file the way the container's first process does.
        """
        given: 'a lamp directory whose name, and a host variable `EDENAI_MAX_TOKENS` whose value, both contain shell code'
            var marker = tmp.resolve('ran')
            var hostile = "it's \$(touch ran)"
            var key = "k'\$(touch ran)\"`touch ran`"
            host.machine { it.environmentVariable('EDENAI_MAX_TOKENS', key) }
            var lamp = host.lampPath(hostile)

        when: '`oillamp at <dir>` writes `runtime.env`, and bash sources it'
            host.oillamp.run('at', lamp.toString())
            var sourced = new ProcessBuilder('bash', '-c',
                    'set -a; . "$1"; set +a; printf "%s\\n%s\\n" "$OILLAMP_LAMP_NAME" "$EDENAI_MAX_TOKENS"',
                    'bash', lamp.resolve('.oillamp/session/runtime.env').toString())
                    .directory(tmp.toFile()).redirectErrorStream(true).start()
            var values = sourced.inputStream.text.readLines()

        then: 'bash reads back exactly the values oillamp was given'
            sourced.waitFor() == 0
            values == [hostile, key]

        and: 'none of the commands in them ran'
            !Files.exists(marker)
    }

    def '`oillamp at` refuses a host value with a line break, rather than write it into `runtime.env`'() {
        reportInfo """
            The container's first process and every shell of the agent read the session's
            environment variables from `.oillamp/session/runtime.env` with `source`. Quoting
            cannot make a line break safe in a file that the shell reads line by line, and no real
            setting contains one. So when a variable from the host's environment holds a line
            break, `oillamp at` refuses to start the session. Its message names the variable, but
            does not show the value.
        """
        given: 'a host variable `EDENAI_MAX_TOKENS` whose value holds a line break and a second command'
            host.machine { it.environmentVariable('EDENAI_MAX_TOKENS', 'first-line\ntouch /tmp/pwned') }
            var lamp = host.lampPath()

        when: '`oillamp at <dir>` runs'
            var outcome = host.oillamp.run('at', lamp.toString())

        then: 'the session does not start, and the message names `EDENAI_MAX_TOKENS` and the line break'
            outcome.status() != LampExitStatus.SUCCESS
            outcome.console().contains('EDENAI_MAX_TOKENS')
            outcome.console().contains('line break')

        and: 'the message does not show the value'
            !outcome.console().contains('first-line')

        and: 'no `runtime.env` was written'
            !Files.exists(lamp.resolve('.oillamp/session/runtime.env'))
    }

    def 'The sandbox learns the address of the team\'s language model from the forward that `llm.forward` names'() {
        reportInfo """
            The table `[llm]` describes the team's own language model. `llm.forward` names the
            forward that leads to it, a fixed tunnel from a port inside the sandbox to the model's
            server. In `runtime.env`, the sandbox gets the model's address as it looks from inside
            the sandbox: 127.0.0.1, the forward's port, and `llm.base_path`. It also gets the list
            of models and the provider name, so that the agent's tools can be pointed at the
            model.
        """
        given: 'a forward "llm" from port 8000 to the model\'s server, and an `[llm]` table that names it'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"

                [llm]
                forward       = "llm"
                base_path     = "/v1"
                models        = ["coder-large", "coder-small"]
                provider_name = "corp"
            '''.stripIndent())

        when: '`oillamp at <dir>` starts the session'
            host.oillamp.run('at', lamp.toString())
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: '`runtime.env` holds the model\'s address inside the sandbox, the models, the provider name and the forward'
            runtimeEnv.contains("OILLAMP_LLM_BASE_URL='http://127.0.0.1:8000/v1'")
            runtimeEnv.contains("OILLAMP_LLM_MODELS='coder-large,coder-small'")
            runtimeEnv.contains("OILLAMP_LLM_PROVIDER='corp'")
            runtimeEnv.contains("OILLAMP_FORWARDS='llm:8000'")
    }

    def 'Host access is off unless a lamp turns it on, and `oillamp config check` refuses a checker without instructions and an allowlist folder that is not absolute'() {
        reportInfo """
            Host access gives the agent tools that reach the user's computer. What it may do there
            is `host_access.may`, which is `"nothing"` unless a lamp says otherwise, so a lamp
            whose file does not mention host access works as it did before the feature existed.

            Each request passes the lamp's guards first. With the checker among them, a separate
            call to a model judges the request against `host_access.checker_instructions`: the
            user's own words for what the agent may and may not do there. A checker with nothing
            to judge by says yes, so oillamp refuses empty instructions with `OIL-CONFIG-004`,
            naming `host_access.checker_instructions`, rather than start a lamp whose checker
            allows everything. A lamp whose `guards` are only `"allowlists"` asks no checker, and
            needs no instructions.

            The allowlists, `host_access.read_allowlist` and `host_access.change_allowlist`, are
            the folders the agent may reach. A folder in them is `~`, starts with `~/`, or is
            absolute; a relative one would mean whatever directory oillamp happened to start in,
            so it is refused with `OIL-CONFIG-004` too, naming its list.

            `host_access.checker_model` is not required. Without it, the checker uses the model
            the agent answers with, which is only known once a session starts with one.
        """
        given: 'a lamp that lets the agent read, with the checker, empty checker instructions, and a relative folder in each allowlist'
            var lamp = host.lampPath()
            host.givenConfig(lamp, """
                schema_version = 1

                [host_access]
                may = "read"
                guards = "allowlists_checker"
                checker_instructions = ""
                read_allowlist = ["relative/path"]
                change_allowlist = ["~/Documents", "also/relative"]
            """.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports three `OIL-CONFIG-004` errors, for the checker instructions and both allowlists, and none for `host_access.checker_model`'
            outcome.status() == LampExitStatus.USAGE
            outcome.errors().size() == 3
            outcome.errors().every { it.code().value() == 'OIL-CONFIG-004' }
            outcome.console().contains('host_access.checker_instructions')
            outcome.console().contains('host_access.read_allowlist = "relative/path"')
            outcome.console().contains('host_access.change_allowlist = "also/relative"')
            !outcome.console().contains('host_access.checker_model')

        and: 'with the allowlists as the only guard and absolute folders, the same empty instructions pass'
            host.givenConfig(lamp, """
                schema_version = 1

                [host_access]
                may = "read"
                guards = "allowlists"
                checker_instructions = ""
                read_allowlist = ["/srv/data"]
            """.stripIndent())
            host.oillamp.run('config', lamp.toString(), 'check').status() == LampExitStatus.SUCCESS

        and: 'a file without a `[host_access]` table passes, because host access is then off'
            host.givenConfig(lamp, 'schema_version = 1' + System.lineSeparator())
            host.oillamp.run('config', lamp.toString(), 'check').status() == LampExitStatus.SUCCESS
    }

    def '`host_access.checker_instructions` is one piece of text, which may span several lines'() {
        reportInfo """
            With host access on and the checker among the lamp's guards, a separate call to a
            model judges each request that the agent makes of the user's computer against
            `host_access.checker_instructions`. The instructions are the user's own words, not a
            checklist, so they are a single string, usually over several lines. Both of TOML's
            multi-line strings work. The literal one, between `'''`, keeps a backslash as a
            backslash, so it is the one to use for paths and regular expressions.
        """
        given: 'host access on, with checker instructions over two lines in a literal string, one of them with a backslash'
            var lamp = host.lampPath()
            host.givenConfig(lamp, """
                schema_version = 1

                [host_access]
                may = "read"
                checker_instructions = '''
                You may read ~/Documents.
                Never read ~/.ssh, nor anything under ~/\\.gnupg.
                '''
            """.stripIndent())

        when: '`oillamp config <dir> show-effective` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'it shows both lines as they were written, backslash included'
            outcome.status() == LampExitStatus.SUCCESS
            outcome.console().contains('You may read ~/Documents.')
            outcome.console().contains('Never read ~/.ssh, nor anything under ~/\\.gnupg.')

        and: 'with no `checker_model` of its own, the lamp\'s checker uses the agent\'s model'
            outcome.console().contains("checker the agent's model")
    }

    def '`host_access.may` says what the agent may do on the host, and `host_access.guards` what each request passes first: #may, #guards'() {
        reportInfo """
            With host access on, the agent may reach the user's computer through tools. Two words
            in the lamp's `oillamp.toml` say how far:

            - `host_access.may`, a ladder in which each step allows what the one before it does:
              `"nothing"` (the default: no tools at all), `"read"`, `"read_change"` (also write
              files, copy them out, open pages, notify) and `"read_change_run"` (also run
              commands with `host_bash`, which can do anything the user can).
            - `host_access.guards`, the chain each request passes, always in the same order:
              `"allowlists"` (only the folders), `"allowlists_checker"` (the default: then a
              checker model) and `"allowlists_checker_user"` (then the person too, for every
              command and for a folder outside the allowlists).

            Any other word is refused with `OIL-CONFIG-004`, naming the key: a typo must not open a
            tier, nor take a guard away. The scenario checks a lamp's file with
            `oillamp config <dir> check`, and reads what a valid one means with
            `oillamp config <dir> show-effective`.
        """
        given: 'a lamp whose file sets `may` and `guards`, or leaves them out'
            var lamp = host.lampPath()
            host.givenConfig(lamp, """
                schema_version = 1

                [host_access]
                ${may == null ? '' : "may = \"${may}\""}
                ${guards == null ? '' : "guards = \"${guards}\""}
                checker_instructions = "Build ~/project, and nothing else."
            """.stripIndent())

        when: '`oillamp config <dir> check` and `oillamp config <dir> show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'valid words pass, and `show-effective` says what they mean; any other is refused with `OIL-CONFIG-004`, naming the key'
            (checked.status() == LampExitStatus.SUCCESS) == (code == null)
            code == null ? shown.console().contains(means) : checked.reported(code)
            code == null || checked.console().contains(means)

        where:
            may                 | guards                     || code             | means
            null                | null                       || null             | 'host access  off'
            'read'              | null                       || null             | 'may read, guards allowlists_checker'
            'read_change'       | 'allowlists_checker'       || null             | 'may read_change, guards allowlists_checker'
            'read_change_run'   | 'allowlists_checker_user'  || null             | 'may read_change_run, guards allowlists_checker_user'
            'read'              | 'allowlists'               || null             | 'no checker: the allowlists are the only guard'
            'everything'        | null                       || 'OIL-CONFIG-004' | 'host_access.may'
            'read'              | 'checker'                  || 'OIL-CONFIG-004' | 'host_access.guards'
    }

    def 'A new lamp\'s `oillamp.toml` lets the agent do nothing on the host, and says next to each allowlist that a folder includes everything below it'() {
        reportInfo """
            A new lamp's `oillamp.toml` has the `[host_access]` table written out with its default
            values, each in a commented-out line, and a comment next to each key, because most users
            read that file as the documentation of the settings. By default the agent may do nothing
            on the host,
            `may = "nothing"`; the guards are the allowlists and then the checker,
            `guards = "allowlists_checker"`, for the day the user lets it do more; and both
            allowlists hold `~`, the user's home. The comments next to the allowlists say what a
            folder in them means: it includes everything below it, and links are followed, so a
            link cannot lead out of it.
        """
        given: 'a new lamp'
            var lamp = host.lampPath()
            host.oillamp.run('at', lamp.toString())

        when: 'the user reads its `oillamp.toml`, and `oillamp config <dir> show-effective` runs'
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the file shows the defaults in commented-out lines: the agent may do nothing, behind the allowlists and the checker, with `~` in both allowlists and no checker instructions yet'
            file.contains('\n# may                  = "nothing"                 # what the agent may do here: "nothing",\n')
            file.contains('\n# guards               = "allowlists_checker"      # what each request passes first:\n')
            file.contains('\n# read_allowlist       = ["~"]                     # folders it may read: "~", "~/…" or\n')
            file.contains('\n# change_allowlist     = ["~"]                     # folders it may read and change, and run\n')
            file.contains("\n# checker_instructions = '''\n# '''\n")

        and: 'the comments next to both allowlists say that a folder includes everything below it, and that a link cannot lead out'
            file.count('Each includes everything\n' + ' ' * 51 + '# below it') == 2
            file.count('link cannot lead out') == 2

        and: '`show-effective` says host access is off'
            shown.console().contains('host access  off')
    }

    def 'oillamp rewrites the `[host_access]` table an older oillamp wrote into a lamp\'s file, keeps the rest of the file, and the lamp starts'() {
        reportInfo """
            Let's consider a lamp made by an older oillamp, such as one of Genies' lamps. Its
            `oillamp.toml` says what the agent may do on the host in keys that no longer exist:
            `enabled`, `requirements`, `roots`, `commands`, `allow_additive` and `ask_the_user`.
            oillamp refuses a key it does not know, so without help such a lamp would no longer
            start.

            So whenever oillamp reads a lamp's `oillamp.toml` and finds one of those keys, it
            rewrites the table in the keys that replaced them, keeping what the old ones meant,
            and goes on with the rewritten file, without a word. The old keys go, with the comment
            lines below them that carry on their comments. `may`, `guards` and the two allowlists
            take the place of the first old key, with the comments a new lamp's file has.
            `requirements` becomes `checker_instructions` where it is, its value as it was written.
            Every other line stays as it was: the other tables, the user's own comments, and the
            keys of `[host_access]` that did not change.

            This lamp turned host access on and had the person approve each command
            (`commands = "ask"`), with no `roots`, which meant the user's home. That is
            `may = "read_change_run"`, `guards = "allowlists_checker_user"`, and `~` in both
            allowlists.
        """
        given: 'a lamp whose file an older oillamp wrote, with a comment and a table of the user\'s around `[host_access]`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1
                # my own note about this lamp

                [display]
                width  = 2560

                [host_access]
                enabled = true
                # Your own words. This is the only thing the checker judges by, and the agent never
                # sees it.
                requirements = \'\'\'
                {
                  "commands" : "The person approves every command themselves."
                }\'\'\'
                checker_model     = ""       # the model that judges; empty: the one the agent answers with
                roots             = []       # absolute paths the file tools, and a command's directory,
                                             # may name; empty means your home directory
                max_read_bytes    = 65536    # how much of one file the agent may be handed
                commands          = "ask"    # shell commands here: "off", "ask" (the checker, then you,
                                             # for every one) or "checker" (the checker alone)
                allow_additive    = true     # writing and copying files out, opening pages, notifications
                ask_the_user      = false    # ask you, rather than refuse, a request outside roots

                # my saves
                [autosave]
                startup = true
                '''.stripIndent())

        when: '`oillamp config <dir> check` reads the lamp'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it finds nothing wrong, and says nothing about the rewrite'
            checked.status() == LampExitStatus.SUCCESS
            checked.problems().isEmpty()

        and: 'the file has the new keys in place of the old ones, and every other line as it was'
            Files.readString(lamp.resolve('oillamp.toml')) == '''\
                schema_version = 1
                # my own note about this lamp

                [display]
                width  = 2560

                [host_access]
                may                  = "read_change_run"           # what the agent may do here: "nothing",
                                                                   # "read", "read_change" (also write files,
                                                                   # copy them out, open pages, notify) or
                                                                   # "read_change_run" (also run commands)
                guards               = "allowlists_checker_user"   # what each request passes first:
                                                                   # "allowlists", "allowlists_checker" (then
                                                                   # the checker model) or
                                                                   # "allowlists_checker_user" (then you too,
                                                                   # for every command, and for a folder
                                                                   # outside the allowlists, else refused)
                read_allowlist       = ["~"]                       # folders it may read: "~", "~/…" or
                                                                   # absolute paths. Each includes everything
                                                                   # below it, and links are followed, so a
                                                                   # link cannot lead out
                change_allowlist     = ["~"]                       # folders it may read and change, and run
                                                                   # commands in. Each includes everything
                                                                   # below it, and links are followed, so a
                                                                   # link cannot lead out
                # Your own words. This is the only thing the checker judges by, and the agent never
                # sees it.
                checker_instructions = \'\'\'
                {
                  "commands" : "The person approves every command themselves."
                }\'\'\'
                checker_model     = ""       # the model that judges; empty: the one the agent answers with
                max_read_bytes    = 65536    # how much of one file the agent may be handed

                # my saves
                [autosave]
                startup = true
                '''.stripIndent()

        when: 'a session starts in the lamp, with a model for the checker'
            var started = host.oillamp.run('at', lamp.toString(), '--model', 'azure/gpt-6.1-sol')

        then: 'it starts, and gives the agent the host tools, `host_bash` among them'
            started.succeeded()
            (started.events().find { it instanceof LampEvent.HostAccessEnabled } as LampEvent.HostAccessEnabled)
                    .tools().contains('host_bash')
    }

    def 'oillamp reads an older `[host_access]` table as the same settings in the new keys: #meaning'() {
        reportInfo """
            Let's consider the ways a lamp made by an older oillamp may have said what the agent
            may do on the host. oillamp rewrites each into the keys that replaced the old ones, so
            that the lamp does what it did:

            - `may` is `"nothing"` unless `enabled` was true. Then it is `"read_change_run"` when
              `commands` was `"ask"` or `"checker"`, else `"read"` when `allow_additive` was false,
              else `"read_change"`. A lamp that ran commands without the additive tier gets
              `"read_change_run"`: there is no step for running without changing, and taking the
              commands away would break what it was set up for.
            - `guards` is `"allowlists_checker_user"` when `commands` was `"ask"` or `ask_the_user`
              was true, else `"allowlists_checker"`.
            - both allowlists are what `roots` listed, or `["~"]` when it listed nothing, which
              meant the user's home.
            - `checker_instructions` is what `requirements` was.

            `executables`, from lamps older still, goes: it was empty in any lamp that started.
            A key the table already has in the new form is kept as it is.
        """
        given: 'a lamp whose `[host_access]` table has old keys'
            var lamp = host.lampPath()
            host.givenConfig(lamp, "schema_version = 1\n[host_access]\n${old}\nrequirements = 'Be careful.'\n")

        when: '`oillamp config <dir> check` reads the lamp'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'the lamp is valid, and its table has exactly the new keys'
            checked.status() == LampExitStatus.SUCCESS
            var table = new com.fasterxml.jackson.dataformat.toml.TomlMapper()
                    .readValue(Files.readString(lamp.resolve('oillamp.toml')), Map).host_access
            table == [may: may, guards: guards, read_allowlist: folders, change_allowlist: folders,
                      checker_instructions: 'Be careful.']

        where:
            meaning                                      | old                                                      || may               | guards                    | folders
            'off'                                        | 'enabled = false\ncommands = "checker"'                  || 'nothing'         | 'allowlists_checker'      | ['~']
            'on'                                         | 'enabled = true'                                         || 'read_change'     | 'allowlists_checker'      | ['~']
            'on, read only'                              | 'enabled = true\nallow_additive = false'                 || 'read'            | 'allowlists_checker'      | ['~']
            'commands, the checker alone'                | 'enabled = true\ncommands = "checker"'                   || 'read_change_run' | 'allowlists_checker'      | ['~']
            'commands, asking the person'                | 'enabled = true\ncommands = "ask"'                       || 'read_change_run' | 'allowlists_checker_user' | ['~']
            'commands without the additive tier'         | 'enabled = true\ncommands = "checker"\nallow_additive = false' || 'read_change_run' | 'allowlists_checker' | ['~']
            'asking the person past the roots'           | 'enabled = true\nask_the_user = true'                    || 'read_change'     | 'allowlists_checker_user' | ['~']
            'two roots'                                  | 'enabled = true\nroots = ["/srv/a", "/srv/b"]'           || 'read_change'     | 'allowlists_checker'      | ['/srv/a', '/srv/b']
            'the empty executables of an older lamp'     | 'enabled = true\nexecutables = []'                       || 'read_change'     | 'allowlists_checker'      | ['~']
            'a new key beside the old ones'              | 'enabled = true\nmay = "read"'                           || 'read'            | 'allowlists_checker'      | ['~']
    }

    def 'oillamp reads old `[host_access]` keys in `~/.config/oillamp/config.toml` as the new ones, and never rewrites that file'() {
        reportInfo """
            Settings in `~/.config/oillamp/config.toml` apply to every lamp of the user, beneath
            each lamp's own `oillamp.toml`. That file may still say what the agent may do on the
            host in the keys of an older oillamp. oillamp reads them as the keys that replaced
            them, as it does a lamp's own file, but it never rewrites the user-wide file: it is
            the user's, outside any lamp, and the same file may be read by an older oillamp too.
        """
        given: 'a user-wide file that turns host access on in the old keys, with one root'
            var global = '[host_access]\nenabled = true\nrequirements = "Only the shared folder."\nroots = ["/srv/shared"]\n'
            host.givenGlobalConfig(global)

        and: 'a lamp whose own file says nothing about host access'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')

        when: '`oillamp config <dir> show-effective` reads the lamp\'s settings'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the lamp has the user-wide settings, in the new keys'
            shown.status() == LampExitStatus.SUCCESS
            shown.console().contains('may read_change, guards allowlists_checker')
            shown.console().contains('read /srv/shared; read and change /srv/shared')
            shown.console().contains('| Only the shared folder.')

        and: 'neither file was rewritten'
            Files.readString(host.home.resolve('.config/oillamp/config.toml')) == global
            Files.readString(lamp.resolve('oillamp.toml')) == 'schema_version = 1\n'
    }

    def 'oillamp reads an older lamp file as the new keys and leaves the file as it was, #when'() {
        reportInfo """
            oillamp rewrites a lamp's `oillamp.toml` that still has `[host_access]` keys of an
            older oillamp into the keys that replaced them. A dry run promises to change nothing,
            and a lamp directory oillamp may not write in cannot take a new file. In both cases
            oillamp reads the old keys as the new ones all the same, every time it reads the
            file, and the lamp is as valid as it would be rewritten.
        """
        given: 'a lamp whose file has old keys'
            var lamp = host.lampPath()
            var old = 'schema_version = 1\n[host_access]\nenabled = true\nrequirements = "Be careful."\n'
            host.givenConfig(lamp, old)
            if (readOnly) Files.setPosixFilePermissions(lamp, java.nio.file.attribute.PosixFilePermissions.fromString('r-x------'))

        when: '`oillamp config <dir> check` reads the lamp'
            var checked = host.oillamp.run(*(['config', lamp.toString(), 'check'] + options))

        then: 'the lamp is valid, and its file is as it was'
            checked.status() == LampExitStatus.SUCCESS
            Files.readString(lamp.resolve('oillamp.toml')) == old

        and: '`oillamp config <dir> show-effective` reads the old keys as the agent may read and change'
            host.oillamp.run(*(['config', lamp.toString(), 'show-effective'] + options)).console()
                    .contains('may read_change, guards allowlists_checker')

        cleanup:
            Files.setPosixFilePermissions(lamp, java.nio.file.attribute.PosixFilePermissions.fromString('rwx------'))

        where:
            when                                   | options       | readOnly
            'in a dry run'                         | ['--dry-run'] | false
            'when oillamp may not write next to it'| []            | true
    }

    def 'oillamp leaves an older lamp file as it is while the lamp\'s session runs, reads it as the new keys, and rewrites it once the session has ended'() {
        reportInfo """
            oillamp changes a lamp's `oillamp.toml` only while it holds the lamp's lock, which a
            running session holds the whole time, and `oillamp config <dir> apply` while it writes. The
            rewrite of older `[host_access]` keys follows the same rule: otherwise a late rewrite
            of the old settings could write over a change made a moment earlier. So while a
            session runs, a command that reads the file, such as `oillamp config <dir> check`,
            leaves it as it is and reads the old keys as the new ones. The next read once the
            session has ended rewrites the file.

            Here the lamp's file is given old keys while its session runs, as an older program
            might write them.
        """
        given: 'a lamp whose session runs'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            var running = host.client.at(CliCommand.At.of(lamp))
            assert running.awaitRunning(Duration.ofSeconds(30))

        and: 'its file then gets host access in the old keys'
            var old = 'schema_version = 1\n[host_access]\nenabled = true\nrequirements = "Be careful."\n'
            host.givenConfig(lamp, old)

        when: '`oillamp config <dir> check` reads the lamp while the session runs'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'the lamp is valid, and its file is as it was'
            checked.status() == LampExitStatus.SUCCESS
            Files.readString(lamp.resolve('oillamp.toml')) == old

        when: 'the session ends, and `oillamp config <dir> check` reads the lamp again'
            running.close()
            host.oillamp.run('config', lamp.toString(), 'check')

        then: 'the file has the new keys'
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            file.contains('may                  = "read_change"')
            !file.contains('enabled')

        cleanup:
            running?.close()
    }

    def 'oillamp moves `viewer.open_on_start` of an older lamp to `[open_on_start]`, and keeps the rest of the file: #where'() {
        reportInfo """
            Whether the desktop viewer opens used to be `open_on_start` under `[viewer]`. It is now
            `viewer` under `[open_on_start]`, beside the shell window and OpenCode. oillamp refuses
            keys it does not know, so without help a lamp with the old key would no longer start.
            So oillamp moves the setting the first time it reads the lamp's file, with its comment,
            and leaves every other line as it was. A future version will no longer do this.
        """
        given: 'a lamp whose file has the old key'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n# my note\n[viewer]\nopen_on_start = false  # no viewer\nmax_fps = 20\n' + before)

        when: '`oillamp config <dir> show-effective` reads the lamp'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the viewer stays closed at the start, and nothing is said about the move'
            shown.status() == LampExitStatus.SUCCESS
            shown.console().contains("at start     shell ${shell}, viewer off, opencode web off")
            shown.problems().isEmpty()

        and: 'the file has the setting in its new place'
            Files.readString(lamp.resolve('oillamp.toml')) == 'schema_version = 1\n# my note\n[viewer]\nmax_fps = 20\n' + after

        where:
            where                     | before                             || shell | after
            'without the new table'   | ''                                 || 'on'  | '\n[open_on_start]\nviewer = false  # no viewer\n'
            'with the new table'      | '[open_on_start]\nshell = false\n' || 'off' | '[open_on_start]\nviewer = false  # no viewer\nshell = false\n'
    }

    def 'oillamp moves the comments of an old `viewer.open_on_start` with it, and keeps the line endings of the file: #endings'() {
        reportInfo """
            A comment directly above the old key, and one beside it that goes on in the lines below,
            are about that key. Left behind under `[viewer]`, they would seem to describe the next
            setting there. So they move along. A commented-out setting above the key is about
            something else, and stays. A file with the line endings of Windows keeps them.
        """
        given: 'a lamp whose old key has comments above and beside it'
            var lamp = host.lampPath()
            var old = """\
                schema_version = 1
                [viewer]
                # clipboard = "both"
                # I watch over ssh,
                # so keep it closed.
                open_on_start = false  # not on
                                       # this machine
                max_fps = 20
                """.stripIndent()
            host.givenConfig(lamp, old.replace('\n', newline))

        when: '`oillamp config <dir> check` reads the lamp'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'the setting moved with its comments, and the rest is as it was'
            checked.status() == LampExitStatus.SUCCESS
            Files.readString(lamp.resolve('oillamp.toml')) == """\
                schema_version = 1
                [viewer]
                # clipboard = "both"
                max_fps = 20

                [open_on_start]
                # I watch over ssh,
                # so keep it closed.
                viewer = false  # not on
                                # this machine
                """.stripIndent().replace('\n', newline)

        where:
            endings   | newline
            'Unix'    | '\n'
            'Windows' | '\r\n'
    }

    def 'oillamp does not replace an `oillamp.toml` that is a symbolic link to rewrite an old key in it'() {
        reportInfo """
            A user may keep the settings of several lamps in one place, and link to them. Writing
            the file anew would put a file in the place of the link, and later changes to the shared
            file would no longer reach the lamp. So oillamp reads the old key as the new one each
            time, and leaves both the link and the file as they are.
        """
        given: 'a lamp whose `oillamp.toml` links to a file with the old key'
            var lamp = host.lampPath()
            Files.createDirectories(lamp)
            var shared = tmp.resolve('shared.toml')
            var old = 'schema_version = 1\n[viewer]\nopen_on_start = false\n'
            Files.writeString(shared, old)
            Files.createSymbolicLink(lamp.resolve('oillamp.toml'), shared)

        when: '`oillamp config <dir> show-effective` reads the lamp'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the viewer stays closed, and the link and its file are as they were'
            shown.console().contains('viewer off')
            Files.isSymbolicLink(lamp.resolve('oillamp.toml'))
            Files.readString(shared) == old
    }

    def 'A lamp\'s `open_on_start.viewer` wins over an old `viewer.open_on_start` in `~/.config/oillamp/config.toml`, which stays as it is'() {
        reportInfo """
            The user-wide file may still have the old key. oillamp reads it as the new one before
            it lays the lamp's own file over it, so the lamp's setting wins as it always does, and
            a lamp that says nothing gets the user-wide one. The user-wide file is never rewritten.
        """
        given: 'a user-wide file that keeps the viewer closed, in the old key'
            var global = '[viewer]\nopen_on_start = false\n'
            host.givenGlobalConfig(global)

        and: 'a lamp with the setting, or without it'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n' + own)

        when: '`oillamp config <dir> show-effective` reads the settings'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the viewer is as expected, and the user-wide file as it was'
            shown.console().contains("viewer ${viewer}, opencode web off")
            Files.readString(host.home.resolve('.config/oillamp/config.toml')) == global

        where:
            own                                || viewer
            ''                                 || 'off'
            '[open_on_start]\nviewer = true\n' || 'on'
    }

    def 'oillamp refuses a file with both `viewer.open_on_start` and `open_on_start.viewer`, and names both'() {
        reportInfo """
            The two keys may say different things, and oillamp cannot know which one the user
            means. It leaves the file as it is and says which key to remove.
        """
        given: 'a lamp whose file has both keys'
            var lamp = host.lampPath()
            var both = 'schema_version = 1\n[viewer]\nopen_on_start = true\n[open_on_start]\nviewer = false\n'
            host.givenConfig(lamp, both)

        when: '`oillamp config <dir> check` reads the lamp'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it is a mistake that names both, and the file is as it was'
            checked.status() == LampExitStatus.USAGE
            checked.reported('OIL-CONFIG-004')
            checked.console().contains('viewer.open_on_start')
            checked.console().contains('`viewer` under [open_on_start]')
            Files.readString(lamp.resolve('oillamp.toml')) == both
    }

    def 'Applied settings drop the commented-out `open_on_start` default that an older oillamp wrote under `[viewer]`'() {
        reportInfo """
            A lamp file shows each default as a commented-out line, and oillamp keeps comments it
            does not know when it writes the file anew. The old line `# open_on_start = true` would
            stay as a note about a key that no longer exists, so it goes.
        """
        given: 'a lamp whose file shows the old default'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            host.givenConfig(lamp, 'schema_version = 1\n\n[viewer]\n# open_on_start = true\nmax_fps = 20\n')

        when: 'the user applies a wallpaper'
            var applied = host.oillamp.run('config', lamp.toString(), 'apply-toml', 'display.wallpaper = "waves"')

        then: 'the new file has the setting, the user\'s own, and not the old default'
            applied.status() == LampExitStatus.SUCCESS
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            file.contains('max_fps       = 20')
            file.contains('[open_on_start]')
            !file.contains('open_on_start = true')
    }

    def '`oillamp config check` #verdict `schedule.max_delay_minutes = #value`'() {
        reportInfo """
            `schedule.max_delay_minutes` says how late a job's run may start. A running session
            checks the schedule as it starts, every 30 seconds after that, and whenever someone
            changes the schedule. When it sees a job whose time lies more than this many minutes
            in the past, oillamp does not wake the agent for it. The default is 30. 0 turns the
            limit off, as 0 does for `recording.max_age_days` and `recording.max_total_gb`.

            The largest value is 10080, the minutes of one week, the same upper bound
            `schedule.min_agent_interval_minutes` has. oillamp measures how late a run is from the
            first time the job was due and did not run. With a limit of, say, ten days, a weekly
            job due on a Monday and seen by a session on the Wednesday of the week after would
            still run, nine days late, although its next Monday has passed too: the agent would do
            last week's work. Up to a week, a run is never later than one period of a weekly job.
            A negative number of minutes has no meaning.

            The scenario checks the edges with `oillamp config <dir> check`: -1 and 10081 are
            refused with `OIL-CONFIG-004`, naming the key and what it expects; 0 and 10080 pass.
        """
        given: 'a lamp whose `oillamp.toml` sets `schedule.max_delay_minutes`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, "schema_version = 1\n[schedule]\nmax_delay_minutes = ${value}\n")

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'a value from 0 to 10080 passes, and any other is refused, naming the key and the range'
            (outcome.status() == LampExitStatus.SUCCESS) == accepted
            outcome.reported('OIL-CONFIG-004') == !accepted
            !accepted == outcome.console().contains('schedule.max_delay_minutes')
            !accepted == outcome.console().contains('a number of minutes from 0 to 10080, 0 for no limit')

        where:
            value  || accepted
            -1     || false
            0      || true
            10080  || true
            10081  || false

            verdict = accepted ? 'accepts' : 'refuses'
    }

    def 'oillamp publishes opencode\'s port 4096 for a lamp whose `oillamp.toml` has no `[web]` section'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` has no `[web]` section at all, as every lamp
            made before the section existed. The person working with it wants to open opencode's
            web interface in their own browser. They start it in the sandbox's shell with
            `opencode serve --port 4096`, and expect a link on their machine that leads to it.

            So such a lamp behaves as `publish = "listed"` with `ports = { opencode = 4096 }`.
            `oillamp config <dir> show-effective` says so, and `runtime.env` tells the sandbox, in
            `OILLAMP_WEB`, to serve that one port. oillamp starts opencode itself only when asked to: a published
            port is only a way in, which answers once something in the sandbox listens there.
        """
        given: 'a lamp whose `oillamp.toml` says nothing about `[web]`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')

        when: '`oillamp config <dir> show-effective` runs, and `oillamp at <dir>` starts the session'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')
            host.oillamp.run('at', lamp.toString())
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: '`show-effective` says that the listed port `opencode`, 4096, is published'
            shown.console().contains('web          listed: opencode 4096')

        and: '`runtime.env` tells the sandbox to serve that port, as `OILLAMP_WEB=\'opencode:4096\'`'
            runtimeEnv.contains("OILLAMP_WEB='opencode:4096'")
    }

    def 'oillamp publishes nothing when `[web]` says #how'() {
        reportInfo """
            Let's consider a person who does not want any page from the sandbox in their browser.
            A page opened from a published port runs in the browser, and from there it can send
            requests to the person's other local web servers and to other lamps' published ports.
            A company that locks its lamps down has the same concern.

            `publish = "off"` publishes nothing, whatever `ports` lists. `publish = "listed"` with
            `ports = {}` lists nothing, and so publishes nothing either. In both cases the sandbox
            gets an empty `OILLAMP_WEB` in `runtime.env` and serves no web socket.
        """
        given: 'a lamp whose `[web]` section says #how'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[web]\n' + web)

        when: '`oillamp config <dir> show-effective` runs, and `oillamp at <dir>` starts the session'
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')
            host.oillamp.run('at', lamp.toString())
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: '`show-effective` says so, and `runtime.env` holds an empty `OILLAMP_WEB`'
            shown.console().contains(effective)
            runtimeEnv.contains("OILLAMP_WEB=''")

        where:
            how                                         | web                                                   || effective
            '`publish = "off"`, with a port listed'     | 'publish = "off"\nports = { opencode = 4096 }\n'      || 'web          off'
            '`publish = "listed"` and `ports = {}`'     | 'publish = "listed"\nports = {}\n'                    || 'web          listed: no ports'
    }

    def 'oillamp refuses `web.publish = "#value"`, and names the levels it knows'() {
        reportInfo """
            `web.publish` decides which web servers inside the sandbox the person's browser may
            open. There are four levels: `off`, `listed`, `ask` and `any`. A typo, or a word that is
            none of them, must not be read as one of the four, because any guess could publish more
            or less than the person meant. So oillamp refuses it with `OIL-CONFIG-004`, names
            `web.publish`, and lists the four levels.
        """
        given: 'a lamp whose `oillamp.toml` sets `web.publish = "#value"`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[web]\npublish = "' + value + '"\n')

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `web.publish`, and names the four levels'
            outcome.status() == LampExitStatus.USAGE
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('web.publish')
            outcome.console().contains('"off", "listed", "any" or "ask"')

        where:
            value << ['on', 'yes', 'all']
    }

    def 'oillamp accepts `web.publish = "#value"`, which publishes #what'() {
        reportInfo """
            Let's consider two people. One uses a lamp as a personal assistant and wants every web
            page the agent builds to open in their browser without being asked: `publish = "any"`.
            The other wants to decide each time: `publish = "ask"`, under which oillamp asks before
            it publishes a port the agent opened. Both levels publish the listed ports as well.
            `oillamp config <dir> check` accepts both, and `show-effective` says what each means.
        """
        given: 'a lamp whose `oillamp.toml` sets `web.publish = "#value"` and no ports of its own'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[web]\npublish = "' + value + '"\n')

        when: '`oillamp config <dir> check` and `show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the configuration is valid, and `show-effective` says what the level publishes'
            checked.status() == LampExitStatus.SUCCESS
            shown.console().contains(effective)

        where:
            value | what                                                   || effective
            'any' | 'opencode\'s port and every port the agent opens'      || 'web          any: opencode 4096, and every port the agent opens'
            'ask' | 'opencode\'s port and each port the person allows'     || 'web          ask: opencode 4096, and each port the agent opens that you allow'
    }

    def 'oillamp refuses to publish port #port, because #why'() {
        reportInfo """
            Each entry of `web.ports` names a port inside the sandbox that the person's browser may
            open. Some ports must never be published. 3128 is the sandbox's egress proxy and 3129
            is where the agent's tools reach the model service through oillamp; publishing either
            would let a page in the browser use them. A port of `[[network.forwards]]` leads to a
            target the person chose for the sandbox only, such as a company's model service, and
            publishing it would hand that target to the browser. Ports below 1024 are not used in
            the sandbox at all.

            So oillamp refuses such an entry with `OIL-CONFIG-004`, names the key, such as
            `web.ports.site`, and says what the port is used for, so that the person knows which
            entry to change.
        """
        given: 'a lamp with a forward "llm" on port 8000, and a web port "site" on port #port'
            var lamp = host.lampPath()
            host.givenConfig(lamp, """
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"

                [web]
                ports = { site = ${port} }
            """.stripIndent())

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `web.ports.site`, and says why'
            outcome.status() == LampExitStatus.USAGE
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('web.ports.site')
            outcome.console().contains(explanation)

        where:
            port | why                                         || explanation
            3128 | 'it is the sandbox\'s egress proxy'          || 'egress proxy'
            3129 | 'it is where the model service is reached'  || 'model service through oillamp'
            8000 | 'it is the forward "llm"'                   || 'the forward "llm"'
            80   | 'it is below 1024'                          || 'between 1024 and 65535'
    }

    def 'A lamp whose `oillamp.toml` was written before `[web]` existed still loads, and publishes opencode\'s port'() {
        reportInfo """
            Let's consider a lamp made by an older oillamp. Its `oillamp.toml` is the commented
            file that oillamp wrote then, which is today's file without the `[web]` section. oillamp
            refuses unknown keys, but here keys were only added, so the old file must still load
            exactly as before, and the lamp must start. It publishes what a lamp without `[web]`
            publishes: opencode's port 4096.
        """
        given: 'a lamp whose `oillamp.toml` is today\'s commented file without its `[web]` section'
            var lamp = host.lampPath()
            host.oillamp.run('at', lamp.toString())
            var file = lamp.resolve('oillamp.toml')
            var lines = Files.readAllLines(file)
            var start = lines.findIndexOf { it.startsWith('[web]') }
            var end = lines.findIndexOf(start + 1) { it.startsWith('[') }
            // The comment above [web] belongs to it as well; it starts after the blank line before.
            var commentStart = lines.subList(0, start).findLastIndexOf { it.isBlank() } + 1
            Files.write(file, lines.subList(0, commentStart) + lines.subList(end, lines.size()))

        when: '`oillamp config <dir> check` and `oillamp config <dir> show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the file has no `[web]` section, and is valid'
            !Files.readString(file).contains('[web]')
            checked.status() == LampExitStatus.SUCCESS

        and: 'the lamp publishes opencode\'s port 4096'
            shown.console().contains('web          listed: opencode 4096')
    }

    def '`show-effective` reports the AG-UI server as `off` for a lamp whose `oillamp.toml` #how'() {
        reportInfo """
            A lamp's session can run a server through which chat clients, such as a web page or an
            app on a phone, talk to the agent over the AG-UI protocol. Whoever can use that server
            can do what the agent can do, so it runs only when the person asks for it in the
            `[agui]` section of `oillamp.toml`.

            A lamp made before the section existed has no `[agui]` section, and it must not start
            serving its agent after an update of oillamp. `serve = "off"` turns the server off just
            as completely: oillamp then does not read the section's other keys, so a port or token
            hash left there from an earlier setup is no mistake. `oillamp config <dir> check`
            accepts both files, and `oillamp config <dir> show-effective` prints `agui` as `off`.
        """
        given: 'a lamp whose `oillamp.toml` #how'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n' + agui)

        when: '`oillamp config <dir> check` and `oillamp config <dir> show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the configuration is valid, and `show-effective` prints `agui` as `off`'
            checked.status() == LampExitStatus.SUCCESS
            shown.console().contains('agui         off')

        where:
            how                                                     | agui
            'has no `[agui]` section'                               | ''
            'sets `serve = "off"`, with port 80 and a broken hash'  | '\n[agui]\nserve = "off"\nport = 80\ntokens_as_sha256 = ["not-a-hash"]\n'
            'sets `serve = "off"`, with a login whose username is the same as another\'s' | '\n[agui]\nserve = "off"\nport = 7700\nlogins_as_sha256 = { alice = "' + 'a' * 64 + '", " alice" = "' + 'b' * 64 + '" }\n'
    }

    def 'oillamp accepts the logins of `logins_as_sha256` beside the hashes of `tokens_as_sha256`, and either alone'() {
        reportInfo """
            Let's consider a person whose chat app on a phone has no camera access and no clipboard
            for a 64-digit token. The chat app can make the token from a username and a password
            instead (`docs/AGUI.md`, "Tokens from a username and a password"), and the person lists
            that login in `[agui]` under `logins_as_sha256`: a table with the username as the key and
            the SHA-256 of the token as the value, here the login of `alice` from the contract's test
            vectors. A username that is not a bare TOML key, such as `Zoë`, is quoted.

            The server needs at least one way in, a token hash or a login. A lamp file made before
            logins existed has only `tokens_as_sha256`, and a person who uses logins alone may leave
            `tokens_as_sha256` empty. `oillamp config <dir> check` accepts all three, and
            `oillamp config <dir> show-effective` counts the tokens and the logins.
        """
        given: 'a lamp whose `[agui]` section serves locally on port 7700 with #ways'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[agui]\nserve = "local"\nport = 7700\n' + agui)

        when: '`oillamp config <dir> check` and `oillamp config <dir> show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the configuration is valid, and `show-effective` prints #effective'
            checked.status() == LampExitStatus.SUCCESS
            shown.console().contains('agui         ' + effective)

        where:
            ways                      | agui                                                                                                                         || effective
            'a token hash alone'      | 'tokens_as_sha256 = ["' + 'a' * 64 + '"]\n'                                                                                  || 'local on port 7700, 1 token, no web pages'
            'two logins alone'        | 'tokens_as_sha256 = []\nlogins_as_sha256 = { alice = "55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037", "Zo\u00eb" = "' + 'B' * 64 + '" }\n' || 'local on port 7700, 0 tokens, 2 logins, no web pages'
            'a token hash and a login' | 'tokens_as_sha256 = ["' + 'a' * 64 + '"]\nlogins_as_sha256 = { alice = "55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037" }\n' || 'local on port 7700, 1 token, 1 login, no web pages'
    }

    def 'oillamp accepts `[agui]` with `serve = "#serve"`, and `show-effective` says who can reach the server'() {
        reportInfo """
            Let's consider a person who wants to talk to their agent through an AG-UI client. With
            `serve = "local"`, only programs on their own machine can reach the server. With
            `serve = "open"`, other machines can reach it too, such as a reverse proxy that serves
            it over HTTPS under the person's domain, `agent.example.com`, which the person lists in
            `hosts` so that the server answers requests addressed to that name. With
            `serve = "anywhere"`, the person's own devices reach it too, through the lamp's address,
            while the server listens on this machine only.

            Each way the server needs a `port` on this machine and at least one token. The file
            holds only the SHA-256 of each token, in `tokens_as_sha256`, so that sharing the file
            shares no way in; here one hash for each of two clients. `allowed_web_origins` lists
            the web pages that may use the server, here a chat page at
            `https://chat.example.com`.

            `oillamp config <dir> check` accepts the section, and `oillamp config <dir>
            show-effective` prints who can reach the server, its port, how many tokens it accepts
            and which web pages may use it, but never a token hash.
        """
        given: 'a lamp whose `[agui]` section sets `serve = "#serve"`, port 7700, two token hashes and one web origin'
            var lamp = host.lampPath()
            host.givenConfig(lamp, """
                schema_version = 1

                [agui]
                serve = "${serve}"
                port = 7700
                tokens_as_sha256 = [
                  "e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b",
                  "953fd0e9c248e9af960fbd097ee968cf0df29b5d11f8eac17a8ef7ca7d3df7e8",
                ]
                allowed_web_origins = ["https://chat.example.com"]
                ${hosts}
            """.stripIndent())

        when: '`oillamp config <dir> check` and `oillamp config <dir> show-effective` run'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'the configuration is valid, and `show-effective` prints #effective'
            checked.status() == LampExitStatus.SUCCESS
            shown.console().contains('agui         ' + effective)

        and: 'it prints neither token hash'
            !shown.console().contains('e907add8a0b88e21')
            !shown.console().contains('953fd0e9c248e9af')

        where:
            serve      | hosts                           || effective
            'local'    | ''                              || 'local on port 7700, 2 tokens, web pages from https://chat.example.com'
            'open'     | 'hosts = ["agent.example.com"]' || 'open as agent.example.com on port 7700, 2 tokens, web pages from https://chat.example.com'
            'anywhere' | ''                              || 'anywhere on port 7700, 2 tokens, web pages from https://chat.example.com'
    }

    def 'oillamp refuses `[agui]` with `serve = "local"` and #mistake'() {
        reportInfo """
            When `[agui]` turns the AG-UI server on, a mistake in the section must not be guessed
            around. A server without a token would let anyone in. A hash, a web origin or a host
            name that oillamp left out because it could not read it would lock out a client the
            person meant to let in, and they would look for the cause in the client. And `hosts`
            belongs to `serve = "open"`: with `serve = "local"`, only programs on this machine can
            reach the server, so a host name there means the person expected something else.
            A login in `logins_as_sha256` needs a username a chat app can make, with no more than
            64 characters and no `|`, and the SHA-256 of its token as the value, not the password.
            Two keys that a chat app would make into the same username, such as `Zoë` typed once
            precomposed and once with a combining mark, could not be told apart.

            So `oillamp config <dir> check` refuses the section with `OIL-CONFIG-004`, names the
            key, and says what it expected there.
        """
        given: 'a lamp whose `[agui]` section sets `serve = "local"` and #mistake'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[agui]\nserve = "local"\n' + agui)

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `agui.#key`, and says what it expected'
            outcome.status() == LampExitStatus.USAGE
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('agui.' + key)
            outcome.console().contains(expected)

        where:
            mistake                                     | agui                                                              || key                   | expected
            'no `port`'                                 | "tokens_as_sha256 = [\"${'a' * 64}\"]\n"                          || 'port'                | 'a port between 1024 and 65535'
            'port 80'                                   | "port = 80\ntokens_as_sha256 = [\"${'a' * 64}\"]\n"               || 'port'                | 'a port between 1024 and 65535'
            'no token hash'                             | 'port = 7700\n'                                                   || 'tokens_as_sha256'    | 'at least one token'
            'a token itself instead of its hash'        | 'port = 7700\ntokens_as_sha256 = ["first-client-token"]\n'        || 'tokens_as_sha256'    | '64 hexadecimal digits'
            'a web origin with a path'                  | "port = 7700\ntokens_as_sha256 = [\"${'a' * 64}\"]\nallowed_web_origins = [\"https://chat.example.com/\"]\n" || 'allowed_web_origins' | 'no path'
            'a host name'                               | "port = 7700\ntokens_as_sha256 = [\"${'a' * 64}\"]\nhosts = [\"agent.example.com\"]\n" || 'hosts' | 'hosts are for serve = "open"'
            'an empty login table and no token hash'    | 'port = 7700\nlogins_as_sha256 = {}\n'                            || 'tokens_as_sha256'    | 'or list a login in logins_as_sha256'
            'logins as a list'                          | "port = 7700\nlogins_as_sha256 = [\"alice\"]\n"                   || 'logins_as_sha256'    | 'a table with a username as each key'
            'a login with a `|` in its username'        | "port = 7700\nlogins_as_sha256 = { \"al|ce\" = \"${'a' * 64}\" }\n" || 'logins_as_sha256'    | '1 to 64 characters once the spaces around it are left out, without | or control characters'
            'a login with 65 letters in its username'   | "port = 7700\nlogins_as_sha256 = { ${'a' * 65} = \"${'a' * 64}\" }\n" || 'logins_as_sha256'    | '1 to 64 characters'
            'a login with a blank username'             | "port = 7700\nlogins_as_sha256 = { \" \" = \"${'a' * 64}\" }\n"   || 'logins_as_sha256'    | '1 to 64 characters'
            'a login whose value is the password'       | "port = 7700\nlogins_as_sha256 = { alice = \"correct horse\" }\n"   || 'logins_as_sha256.alice' | 'the SHA-256 of the login\'s token as 64 hexadecimal digits'
            'two logins of one username, once decomposed' | "port = 7700\nlogins_as_sha256 = { \"Zo\u00eb\" = \"${'a' * 64}\", \"Zoe\u0308\" = \"${'b' * 64}\" }\n" || 'logins_as_sha256' | 'expected each username once'
    }

    def '`~/AGENTS.md` names the ports the human can open in their browser, and how opencode\'s web interface gets there'() {
        reportInfo """
            Let's consider an agent asked to build a small web site, or a person who wants to use
            opencode's web interface. The agent can only help if it knows which of its ports the
            person can open in their browser through oillamp. So the guide `~/AGENTS.md`, which
            every session writes, lists the published ports. For a port named `opencode` it says
            that `opencode serve --port 4096` starts the web interface, that the person starts
            it, not oillamp, and that it prints the password the web interface asks for. With
            `web.publish = "off"` it says that nothing is published, and that the person would have
            to enable `[web]`.
        """
        given: 'a lamp whose `oillamp.toml` has no `[web]` section'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')

        when: '`oillamp at <dir>` starts the session'
            host.oillamp.run('at', lamp.toString())
            var agentHome = Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }
                                            .findFirst().orElseThrow()
            var guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'the guide lists port 4096 as `opencode`, and says how to start opencode\'s web interface'
            guide.contains('## Web servers the human can open')
            guide.contains('- `4096` → opencode')
            guide.contains('`opencode serve --port 4096`')
            guide.contains('Or they have oillamp start it with the\nsession')
            guide.contains('it prints a\npassword, which the web interface asks for.')

        when: 'the lamp sets `web.publish = "off"`, and `oillamp at <dir>` starts the session again'
            host.givenConfig(lamp, 'schema_version = 1\n\n[web]\npublish = "off"\n')
            host.oillamp.run('at', lamp.toString())
            guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'the guide says that nothing is published, and that the human would have to enable `[web]`'
            guide.contains('Nothing in this sandbox is published')
            guide.contains('enable `[web]`')
            !guide.contains('`opencode serve')
    }

    def '`~/AGENTS.md` names the provider under which opencode offers the Eden AI models: `edenai-eu`, or `edenai` for a lamp that pins opencode 1'() {
        reportInfo """
            Let's consider an agent that runs opencode without its interface, as
            `opencode run -m <provider>/<model> ...`. It needs the provider ID under which
            opencode's configuration lists the Eden AI models, and that ID depends on opencode's
            major version. opencode 2 adds its own catalog to any provider whose ID it knows, so
            the image's configuration lists the EU models under `edenai-eu`. opencode 1 has them
            under its built-in provider `edenai`. opencode 1 also never asks a model for more than
            32000 tokens, which opencode 2 does not limit.

            A lamp gets opencode 2 unless `agent_tools.versions.opencode` in its `oillamp.toml`
            pins a release that starts with `0.` or `1.`. The guide `~/AGENTS.md`, which every
            session writes, names the provider for the lamp's version, and mentions the cap of
            32000 tokens only for opencode 1.
        """
        given: 'a lamp whose `agent_tools.versions.opencode` is #version'
            var lamp = host.lampPath()
            host.givenConfig(lamp, "schema_version = 1\n\n[agent_tools]\nversions = { opencode = \"$version\" }\n")

        when: '`oillamp at <dir>` starts the session'
            host.oillamp.run('at', lamp.toString())
            var agentHome = Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }
                                            .findFirst().orElseThrow()
            var guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'the guide names the provider `#provider`, and shows it in an `opencode run -m` command'
            guide.contains("under the provider `${provider}`")
            guide.contains("`opencode run -m ${provider}/<model> ...`")

        and: 'it mentions opencode\'s cap of 32000 tokens only for opencode 1'
            guide.contains('its own cap of 32000') == capMentioned

        where:
            version  || provider    | capMentioned
            'latest' || 'edenai-eu' | false
            '2.2.7'  || 'edenai-eu' | false
            '1.19.5' || 'edenai'    | true
    }

    def 'A lamp with a forward on port 4096 and no `[web]` section still starts, and oillamp leaves the default opencode port out'() {
        reportInfo """
            Let's consider a lamp made before `[web]` existed, with a forward "llm" on port 4096 in
            its `[[network.forwards]]`. A lamp without `[web]` publishes opencode's port 4096 by
            default. Publishing a forward's port would hand the forward's target, which the person
            chose for the sandbox only, to their browser, so the two cannot go together. But this
            lamp's file never asked for the web port; refusing it would stop a lamp that started
            yesterday from starting today.

            So oillamp leaves the default port out, says so with the warning `OIL-CONFIG-005`, and
            the lamp starts. `OILLAMP_WEB` in `runtime.env` is empty: nothing is published on 4096.
            A lamp whose own `web.ports` lists a forward's port is still refused.
        """
        given: 'a lamp with a forward "llm" on port 4096 and no `[web]` section'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = 4096
                target = "llm.corp.example.com:8000"
            '''.stripIndent())

        when: '`oillamp config <dir> check` runs, and `oillamp at <dir>` starts the session'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')
            var started = host.oillamp.run('at', lamp.toString())
            var runtimeEnv = Files.readString(lamp.resolve('.oillamp/session/runtime.env'))

        then: 'the configuration is valid, with the warning `OIL-CONFIG-005` naming the forward "llm"'
            checked.status() == LampExitStatus.SUCCESS
            checked.reported('OIL-CONFIG-005')
            checked.console().contains("'llm'")

        and: 'the session starts, says the same, and publishes nothing on port 4096'
            started.reported('OIL-CONFIG-005')
            runtimeEnv.contains("OILLAMP_WEB=''")
            runtimeEnv.contains("OILLAMP_FORWARDS='llm:4096'")
    }

    def 'A lamp\'s `web.ports` replaces the list in `~/.config/oillamp/config.toml`, so a lamp can publish fewer ports'() {
        reportInfo """
            Let's consider a person whose `~/.config/oillamp/config.toml` publishes two ports for
            every lamp, `opencode = 4096` and `site = 8080`, and one lamp in which only opencode
            should be reachable from the browser. Tables in the configuration files are usually
            merged key by key, which would leave `site` published whatever the lamp says.

            `web.ports` is a list of ports by name, not a group of settings, so a lamp's own
            `web.ports` replaces the global one as a whole, as an array would. The lamp publishes
            exactly the ports it lists. A lamp that lists none of its own keeps the global list.
        """
        given: 'a user-wide file that publishes `opencode = 4096` and `site = 8080`'
            host.givenGlobalConfig('''
                [web]
                ports = { opencode = 4096, site = 8080 }
            '''.stripIndent())

        and: 'a lamp that lists only `opencode = 4096`, and a lamp that lists no ports'
            var narrow = host.lampPath('narrow')
            host.givenConfig(narrow, 'schema_version = 1\n\n[web]\nports = { opencode = 4096 }\n')
            var plain = host.lampPath('plain')
            host.givenConfig(plain, 'schema_version = 1\n')

        when: '`oillamp config <dir> show-effective` runs for both'
            var narrowShown = host.oillamp.run('config', narrow.toString(), 'show-effective')
            var plainShown = host.oillamp.run('config', plain.toString(), 'show-effective')

        then: 'the lamp with its own list publishes only opencode, and the other publishes both from the user-wide file'
            narrowShown.console().contains('web          listed: opencode 4096\n')
            plainShown.console().contains('web          listed: opencode 4096, site 8080')
    }

    def '`~/AGENTS.md` tells the agent that with `web.publish = "#value"` #what'() {
        reportInfo """
            Let's consider an agent asked to build a web site, in a lamp whose `oillamp.toml` sets
            `publish = "#value"` under `[web]`. The agent should know what happens when it starts its
            own web server, so that it can tell the person where to look. With `any`, a server on
            127.0.0.1 and a port from 1024 up becomes openable for the person by itself, with a link
            named `port-<number>`. With `ask`, the person is asked first, and may say no. The guide
            `~/AGENTS.md` says which.
        """
        given: 'a lamp whose `oillamp.toml` sets `web.publish = "#value"`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[web]\npublish = "' + value + '"\n')

        when: '`oillamp at <dir>` starts the session'
            host.oillamp.run('at', lamp.toString())
            var agentHome = Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }
                                            .findFirst().orElseThrow()
            var guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: 'the guide still lists opencode\'s port, and says what happens to a server the agent starts'
            guide.contains('- `4096` → opencode')
            guide.contains(says)
            guide.contains('`port-<number>`')

        where:
            value | what                                                     || says
            'any' | 'a server it starts becomes openable by itself'          || 'becomes openable for the human by itself'
            'ask' | 'the person is asked about a server it starts first'     || 'oillamp asks the human whether to publish that port'
    }

    def 'An application reads `[web]` of a lamp whose `oillamp.toml` has none as `listed` with opencode on 4096, and writing it adds the table'() {
        reportInfo """
            Let's consider an application with a settings page for the web servers a lamp publishes,
            such as the desktop app Genies, and a lamp whose `oillamp.toml` has no `[web]` table, as
            every lamp made before the table existed. The application reads the settings with
            `Config.ShowEffective`, which runs `oillamp config <dir> show-effective`, and gets what a
            session of the lamp would publish: `LampWebPublishing.LISTED`, with one listed port,
            `opencode` on 4096.

            It writes the person's choice with `Config.Apply`, which passes `publish`
            and `ports` as TOML to `oillamp config <dir> apply -`. A file without the table gets it,
            with `publish` and `ports`. `web(LampConfig.Web)` returns the values as the file now has them,
            with the listed ports sorted by name, and reading again gives the same.
        """
        given: 'a lamp that has run once, whose `oillamp.toml` has no `[web]` table'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)

        expect: '`Config.ShowEffective` reads `LISTED`, with `opencode` on 4096 as the only listed port'
            settings.web() == new LampConfig.Web(LampWebPublishing.LISTED,
                    Tuple.of(LampConfig.Web.ListedPort, new LampConfig.Web.ListedPort('opencode', 4096)))

        when: 'the application writes `ASK`, with `site` on 8080 and `opencode` on 4096, in that order'
            var written = settings.web(new LampConfig.Web(LampWebPublishing.ASK, Tuple.of(LampConfig.Web.ListedPort,
                    new LampConfig.Web.ListedPort('site', 8080), new LampConfig.Web.ListedPort('opencode', 4096))))

        then: 'it gets back `ASK` with both ports sorted by name, and reading again gives the same'
            written == new LampConfig.Web(LampWebPublishing.ASK, Tuple.of(LampConfig.Web.ListedPort,
                    new LampConfig.Web.ListedPort('opencode', 4096), new LampConfig.Web.ListedPort('site', 8080)))
            settings.web() == written

        and: 'the file has a `[web]` table that holds `publish` and `ports`, and sets nothing else'
            var saved = new com.fasterxml.jackson.dataformat.toml.TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/web/publish').asText() == 'ask'
            saved.at('/web/ports').properties().collectEntries { [it.key, it.value.asInt()] } == [opencode: 4096, site: 8080]
            saved.properties().findAll { !it.value.isObject() || !it.value.isEmpty() }*.key.toSet() == ['schema_version', 'web'] as Set
    }

    def '`oillamp config <dir> apply-toml` writes only the key it is given: `web.publish` keeps the listed ports, and `web.ports = {}` lists none and keeps `publish`'() {
        reportInfo """
            Let's consider a person at a terminal who changes one setting of `[web]` at a time
            with `oillamp config <dir> apply-toml`. `web.publish = "<level>"` writes `publish` and
            nothing else, so the listed ports stay. `web.ports = { <name> = <port>, ... }` writes
            `ports` and nothing else, and an empty table, `web.ports = {}`, lists no ports at all.
            After writing, the command prints the settings as the file now has them.

            Here the lamp's file has `publish = "ask"` and lists `opencode` on 4096. The person
            first switches publishing off, then lists no ports.
        """
        given: 'a lamp that has run once, whose `[web]` has `publish = "ask"` and lists `opencode` on 4096'
            var lamp = aLampThatHasRun('schema_version = 1\n\n[web]\npublish = "ask"\nports = { opencode = 4096 }\n')

        when: '`oillamp config <dir> apply-toml \'web.publish = "off"\'` runs'
            var toml = new com.fasterxml.jackson.dataformat.toml.TomlMapper()
            var off = host.oillamp.run('config', lamp.toString(), 'apply-toml', 'web.publish = "off"')
            var afterOff = toml.readTree(Files.readString(lamp.resolve('oillamp.toml')))

        then: 'the file has `publish = "off"` and still lists `opencode` on 4096, and the command prints that nothing is published'
            off.succeeded()
            afterOff.at('/web/publish').asText() == 'off'
            afterOff.at('/web/ports').properties().collectEntries { [it.key, it.value.asInt()] } == [opencode: 4096]
            off.console().contains('web          off\n')

        when: '`oillamp config <dir> apply-toml \'web.ports = {}\'` runs'
            var cleared = host.oillamp.run('config', lamp.toString(), 'apply-toml', 'web.ports = {}')
            var afterClearing = toml.readTree(Files.readString(lamp.resolve('oillamp.toml')))

        then: 'the file lists no ports and still has `publish = "off"`'
            cleared.succeeded()
            afterClearing.at('/web/publish').asText() == 'off'
            afterClearing.at('/web/ports').isEmpty()
            !afterClearing.at('/web/ports').isMissingNode()
    }

    def 'Writing `[web]` into the commented `oillamp.toml` of a new lamp turns on the lines of `publish` and `ports` with their comments in their columns, and changes no other line'() {
        reportInfo """
            A new lamp's `oillamp.toml` is a commented file that oillamp writes, and then the
            person's own. In its `[web]` table, `publish` and `ports` are commented-out lines that
            show their defaults, `# publish = "listed"` and `# ports   = { opencode = 4096 }`, each
            with a comment beside it, in a column, that explains the value.
            `Config.Apply` sets the two values on those lines and nothing else: it
            removes the `# `, writes the new value, and pads it so that each comment stands in the
            column of the comment lines below it. Every other line of the file stays as it was.

            Here an application writes `LampWebPublishing.ANY` with no listed ports.
        """
        given: 'a new lamp that has run once, with the `oillamp.toml` oillamp wrote for it'
            var lamp = aLampThatHasRun()
            var file = lamp.resolve('oillamp.toml')
            var before = Files.readAllLines(file)

        when: 'an application writes `ANY` with no listed ports'
            var written = host.settingsPage(lamp)
                    .web(new LampConfig.Web(LampWebPublishing.ANY, Tuple.of(LampConfig.Web.ListedPort)))

        then: 'it gets back `ANY` with no ports'
            written == new LampConfig.Web(LampWebPublishing.ANY, Tuple.of(LampConfig.Web.ListedPort))

        and: 'the file differs from before only in the two lines, each turned on and padded so that its comment stands in the column of the comment lines below it'
            var after = Files.readAllLines(file)
            after.size() == before.size()
            var changed = (0..<after.size()).findAll { after[it] != before[it] }
            changed.size() == 2
            before[changed[0]].startsWith('# publish = "listed"')
            before[changed[1]].startsWith('# ports   = { opencode = 4096 }')
            after[changed[0]] ==~ /publish = "any"\s+# "listed": the ports below.*/
            after[changed[1]] ==~ /ports   = \{\}\s+# name = port inside the sandbox.*/
            changed.every { after[it].indexOf('#') == after[it + 1].indexOf('#') }
    }

    def '`Config.Apply` refuses to change `[web]` while a session runs, and the file stays as it was'() {
        reportInfo """
            A session reads `oillamp.toml` only as it starts, and publishes the listed ports then.
            A change to `[web]` while it runs would not reach it, and the file would no longer say
            what the session does. So `Config.Apply` throws a `LampFailedException`
            with the status `LAMP_BUSY` while a session runs the lamp, and writes nothing. Reading
            with `Config.ShowEffective` works all the same.
        """
        given: 'a lamp whose `oillamp.toml` has no `[web]` table, and whose session runs'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            var settings = host.settingsPage(lamp)
            var session = aRunningSession(lamp)

        when: 'an application writes `OFF`'
            settings.web(new LampConfig.Web(LampWebPublishing.OFF, Tuple.of(LampConfig.Web.ListedPort)))

        then: 'it throws a `LampFailedException` with `LAMP_BUSY`, and the file is as it was'
            var busy = thrown(LampFailedException)
            busy.status() == LampExitStatus.LAMP_BUSY
            Files.readString(lamp.resolve('oillamp.toml')) == file

        and: 'reading still works, and gives `LISTED`'
            settings.web().publish() == LampWebPublishing.LISTED

        cleanup:
            host.oillamp.run('stop', lamp.toString())
            session?.join(20_000)
    }

    def '`Config.Apply` refuses to list #what, and leaves `oillamp.toml` as it was'() {
        reportInfo """
            What `Config.Apply` writes must be a `[web]` table that the lamp's next
            session accepts, so it is checked by the same rules as the file itself: a name is up to
            32 lowercase letters, digits and dashes; a port is from 1024 to 65535 and none of
            oillamp's own in the sandbox: 3128, the egress proxy; 3129, the way to the model
            service; 3130, the MCP relay, even in a lamp without MCP servers; and 2828, where
            `lamp fetch` drives its headless Firefox; each name and each port is listed
            once; and no listed port is the port of one of the lamp's `[[network.forwards]]`.

            A listed port that breaks a rule is refused with a `LampFailedException` with the
            status `USAGE`, whose problem says which rule, and the file is not written. Here the
            lamp has a forward "llm" on port 8000.
        """
        given: 'a lamp that has run once, with a forward "llm" on port 8000'
            var lamp = aLampThatHasRun('''
                schema_version = 1

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"
            '''.stripIndent())
            var file = Files.readString(lamp.resolve('oillamp.toml'))

        when: 'an application lists #what'
            host.settingsPage(lamp).web(new LampConfig.Web(LampWebPublishing.LISTED,
                    Tuple.of(LampConfig.Web.ListedPort, ports.collect { new LampConfig.Web.ListedPort(it.key, it.value) } as LampConfig.Web.ListedPort[])))

        then: 'it throws a `LampFailedException` with `USAGE`, whose problem says "#says"'
            var refused = thrown(LampFailedException)
            refused.status() == LampExitStatus.USAGE
            refused.problem().whatHappened().contains(says)

        and: 'the file is as it was'
            Files.readString(lamp.resolve('oillamp.toml')) == file

        where:
            what                                              | ports              || says
            'port 2828, where `lamp fetch` drives Firefox'    | [fetch: 2828]      || '`lamp fetch` drives its headless Firefox'
            'port 3128, the sandbox\'s egress proxy'          | [proxy: 3128]      || 'egress proxy'
            'port 3130, the MCP relay'                        | [relay: 3130]      || 'the lamp\'s MCP servers through oillamp'
            'port 80, below 1024'                             | [site: 80]         || 'between 1024 and 65535'
            'a name with a capital letter and a space'        | ['My Site': 8080]  || 'lowercase letters, digits and dashes'
            'port 8080 under two names'                       | [a: 8080, b: 8080] || 'port 8080 is already listed as "a"'
            'port 8000, the forward "llm"'                    | [llm: 8000]        || 'the forward "llm"'
    }

    /** A lamp that has run one session; its `oillamp.toml` is the one oillamp writes, or `toml`. */
    private Path aLampThatHasRun(String toml = null) {
        var lamp = host.lampPath()
        if (toml != null) host.givenConfig(lamp, toml)
        assert host.oillamp.run('at', lamp.toString()).succeeded()
        lamp
    }

    /** Starts a session of `lamp` whose windows stay open, and returns its thread once it is up. */
    private Thread aRunningSession(Path lamp) {
        host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
        var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        var session = Thread.start { oillamp.run('at', lamp.toString()) }
        var deadline = System.currentTimeMillis() + 30_000
        while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
            assert System.currentTimeMillis() < deadline : 'the session never came up'
            Thread.sleep(50)
        }
        session
    }
}
