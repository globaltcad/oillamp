package oillamp

import dev.lamp.LampClient
import dev.cli.CliCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.dataformat.toml.TomlMapper
import dev.lamp.Lamp
import dev.cli.LampEvent
import dev.cli.LampExitStatus
import dev.cli.LampWallpaper
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

@Title('Writing a lamp\'s `oillamp.toml`')
@Narrative('''
A lamp's settings come from four places, and for each setting the last place that sets it wins:

1. oillamp's built-in defaults;
2. `~/.config/oillamp/config.toml`, the user-wide file, for every lamp of the user;
3. the lamp's own `oillamp.toml`;
4. TOML applied as the lamp starts, with `oillamp at --apply-config <file>` or
   `--apply-config-toml <text>`, or by an application through `LampClient.at`, or applied to a
   sleeping lamp with `oillamp config <dir> apply <file>` or `apply-toml <text>`. oillamp saves the applied settings into
   the lamp's `oillamp.toml`, so the next start has them too.

Tables merge key by key. An array replaces the earlier array as a whole, and so does the table
`web.ports`. The array `network.mcp` merges by each server's `name`.

`oillamp.toml` is also the documentation of the settings: most users read it to learn what they
can set. So oillamp writes every setting into it, each with its comment. A setting the lamp sets
is an active line, such as `wallpaper = "waves-dark"`. A setting the lamp leaves to the
user-wide file or to the defaults is commented out with its default value, such as
`# width  = 1920`, so that the file shows it without setting it. Examples that are not defaults
are indented further, such as `#   label  = "internal maven mirror"`.

When applied settings change an existing `oillamp.toml`, oillamp writes the whole file again in
that layout, and carries the user's own comments over to the settings and tables they were
written for.
''')
@Subject([OilLamp, LampClient])
class Writing_The_Lamp_File_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def 'A new lamp made #how gets an `oillamp.toml` that sets only the settings it was given, and shows the defaults of the others in commented-out lines'() {
        reportInfo """
            Let's consider the three ways a new lamp gets its `oillamp.toml`: a person runs
            `oillamp at <dir>`; a person or a setup script runs `oillamp at <dir>
            --apply-config-toml <text>`; or an application such as Genies chooses a wallpaper with
            `ConfigInput.FirstStart.display` and calls
            `LampClient.at`.

            Each way, oillamp writes the same documented file. The settings the lamp was given are
            active lines, each in its documented place and with oillamp's comment beside it. Every
            other setting is a commented-out line holding its default value. So when a person
            removes the `# ` in front of every commented-out setting, and of the lines its value
            continues on, the lamp's settings stay exactly as they were: the comments show the
            defaults truthfully.
        """
        given: 'a path where no lamp exists yet'
            var lamp = host.lampPath()

        when: "the lamp is made $how"
            switch (how) {
                case 'by `oillamp at`':
                    assert host.oillamp.run('at', lamp.toString()).succeeded()
                    break
                case 'by `oillamp at --apply-config-toml`':
                    assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml',
                            'display.wallpaper = "waves-dark"\nnetwork.default = "deny"\n').succeeded()
                    break
                case 'by an application through `LampClient.at`':
                    var running = host.client.at(CliCommand.At.of(lamp).withConfig(CliCommand.ConfigInput.FirstStart.display(Optional.of(LampWallpaper.WAVES_DARK), Optional.of('#1b2a44'))))
                    assert running.awaitRunning(Duration.ofSeconds(30))
                    running.close()
                    break
            }
            var file = Files.readString(lamp.resolve('oillamp.toml'))

        then: 'the file sets exactly the settings the lamp was given'
            settingsIn(file) == settings

        and: 'it has a header for every table of settings'
            TABLES.every { table -> file.contains("\n[$table]\n") }

        and: 'it shows the desktop width oillamp uses by default, 1920, in a commented-out line'
            file.readLines().any { it ==~ /# width\s+= 1920/ }

        and: 'it explains the wallpapers in the comment beside `wallpaper`, whether the line is active or not'
            file.readLines().any { it ==~ /(# )?wallpaper\s+= "[a-z-]+"\s+# "lamp": the lamp on a panel/ }

        and: 'it explains the AG-UI server above its table'
            file.contains('# A server through which chat clients talk to the agent over AG-UI')

        when: 'a person removes the `# ` in front of every commented-out setting, and `oillamp config <dir> show-effective` reads both files'
            var turnedOn = host.lampPath('turned-on')
            host.givenConfig(turnedOn, withTheDefaultsTurnedOn(file))

        then: 'the file with every default turned on means the same settings as the file oillamp wrote'
            host.oillamp.run('config', turnedOn.toString(), 'check').succeeded()
            effectiveSettings(turnedOn) == effectiveSettings(lamp)

        where:
            how                                             || settings
            'by `oillamp at`'                               || ['schema_version': 1]
            'by `oillamp at --apply-config-toml`'           || ['schema_version': 1, 'display.wallpaper': 'waves-dark',
                                                                 'network.default': 'deny']
            'by an application through `LampClient.at`'     || ['schema_version': 1, 'display.wallpaper': 'waves-dark',
                                                                 'display.background': '#1b2a44']
    }

    def 'The settings in `~/.config/oillamp/config.toml` reach a new lamp, because the new `oillamp.toml` shows the defaults only in comments'() {
        reportInfo """
            Let's consider a user whose `~/.config/oillamp/config.toml` gives every lamp a
            2560x1440 desktop and one network rule, which allows the company's package mirror. The
            user makes a new lamp with `oillamp at <dir>`.

            The new lamp's `oillamp.toml` names the desktop size and the shipped network rules, but
            only in commented-out lines. So it sets neither, and the lamp takes both from the
            user-wide file. Were they active lines, the lamp's own `width = 1920` and its two
            shipped rules would override what the user chose for every lamp.
        """
        given: 'a user-wide file with a 2560x1440 desktop and one rule that allows a company mirror'
            host.givenGlobalConfig('''
                [display]
                width  = 2560
                height = 1440

                [[network.rules]]
                label  = "company mirror"
                action = "allow"
                hosts  = ["nexus.corp.example.com"]
            '''.stripIndent())

        when: 'the user makes a new lamp with `oillamp at <dir>`'
            var lamp = host.lampPath()
            var made = host.oillamp.run('at', lamp.toString())

        then: 'the lamp has a 2560x1440 desktop and the one rule from the user-wide file'
            made.succeeded()
            made.console().contains('network: default allow, 1 rule')
            effectiveSettings(lamp).contains('2560x1440')

        and: 'the lamp\'s `oillamp.toml` sets neither the desktop size nor any network rule'
            settingsIn(Files.readString(lamp.resolve('oillamp.toml'))) == ['schema_version': 1]
    }

    def 'oillamp takes the desktop width from the last of the four places that sets it, and never writes the user-wide width into `oillamp.toml`: #places'() {
        reportInfo """
            Let's consider one setting, the desktop width `display.width`, which oillamp's defaults
            set to 1920. Three more places can set it: the user-wide file
            `~/.config/oillamp/config.toml`, the lamp's own `oillamp.toml`, and
            `oillamp at <dir> --apply-config-toml 'display.width = …'` as the lamp starts. The last
            of these that sets the width wins. Here the user-wide file says 2560, the lamp's file
            3000 and the applied TOML 3840, each only in the rows where it sets the width at all.

            oillamp saves the applied width into the lamp's `oillamp.toml`, but never the width of
            the user-wide file. So when the user later changes the user-wide file to 1280, every
            lamp whose own file does not set the width follows, and the others keep their own.
            `oillamp config <dir> show-effective` prints the width in effect, as in `2560x1080`.
        """
        given: 'a user-wide file that sets the width, or none'
            if (userWide) host.givenGlobalConfig("[display]\nwidth = $userWide\n")

        and: 'a lamp whose `oillamp.toml` sets the width, or a path where no lamp exists yet'
            var lamp = host.lampPath()
            if (lampFile) host.givenConfig(lamp, "schema_version = 1\n\n[display]\nwidth = $lampFile\n")

        when: 'the lamp starts, with the width in applied TOML or without'
            var started = applied ? host.oillamp.run('at', lamp.toString(), '--apply-config-toml', "display.width = $applied")
                                  : host.oillamp.run('at', lamp.toString())

        then: "the desktop is $effective pixels wide"
            started.succeeded()
            effectiveSettings(lamp).contains("${effective}x1080")

        and: 'the lamp\'s `oillamp.toml` sets the width only when the lamp\'s file or the applied TOML did'
            settingsIn(Files.readString(lamp.resolve('oillamp.toml')))['display.width'] == saved

        when: 'the user changes the user-wide file to a width of 1280'
            host.givenGlobalConfig("[display]\nwidth = 1280\n")

        then: "the desktop is $afterwards pixels wide"
            effectiveSettings(lamp).contains("${afterwards}x1080")

        where:
            userWide | lampFile | applied || effective | saved | afterwards
            null     | null     | null    || 1920      | null  | 1280
            2560     | null     | null    || 2560      | null  | 1280
            2560     | 3000     | null    || 3000      | 3000  | 3000
            null     | null     | 3840    || 3840      | 3840  | 3840
            2560     | null     | 3840    || 3840      | 3840  | 3840
            2560     | 3000     | 3840    || 3840      | 3840  | 3840

            setBy = [userWide ? 'the user-wide file' : null, lampFile ? 'the lamp\'s file' : null,
                     applied ? 'the applied TOML' : null].findAll()
            places = setBy ? "set by ${setBy.join(', ')}" : 'set by none of them'
    }

    def 'Between #between, #rule'() {
        reportInfo """
            Let's consider how two places of settings combine when both set the same thing. The
            later place wins, and how it wins depends on what it sets:

            - a table, such as `[display]`, merges key by key: the later place overrides only the
              keys it sets;
            - an array, such as the network rules `[[network.rules]]`, replaces the earlier array
              as a whole, so a lamp's policy is never a mix of rules that nobody wrote down in one
              place;
            - the table `web.ports` also replaces the earlier one as a whole, so a lamp can list
              fewer ports than the user-wide file;
            - the MCP servers `[[network.mcp]]` merge by `name`: a later server with the same name
              replaces the earlier one, and the others stay.

            The rules are the same between the user-wide file `~/.config/oillamp/config.toml` and
            the lamp's `oillamp.toml`, and between the lamp's `oillamp.toml` and TOML applied with
            `oillamp at <dir> --apply-config-toml`. `oillamp config <dir> show-effective` prints
            the result.
        """
        given: "the earlier settings in $between"
            var lamp = host.lampPath()
            if (between.startsWith('the user-wide file')) {
                host.givenGlobalConfig(earlier)
                host.givenConfig(lamp, "schema_version = 1\n\n$later")
            } else {
                host.givenConfig(lamp, "schema_version = 1\n\n$earlier")
            }

        when: 'the lamp starts, with `--apply-config-toml` and the later settings in the rows about applied TOML'
            var started = between.startsWith('the user-wide file') ? host.oillamp.run('at', lamp.toString())
                    : host.oillamp.run('at', lamp.toString(), '--apply-config-toml', later)

        then: "`show-effective` prints `$shown`"
            started.succeeded()
            effectiveSettings(lamp).contains(shown)

        where:
            [between, rule, earlier, later, shown] <<
                    ['the user-wide file and the lamp\'s `oillamp.toml`', 'the lamp\'s `oillamp.toml` and applied TOML'].collect { places ->
                        [
                            [places, 'a table merges key by key',
                             '[display]\nwidth  = 2560\nheight = 1440\n', '[display]\nwidth = 3840\n',
                             '3840x1440'],
                            [places, 'the network rules replace the earlier rules',
                             ruleTable('company mirror', 'allow') + ruleTable('second mirror', 'allow'),
                             ruleTable('no intranet', 'deny'),
                             'network      default allow, 1 rule(s)'],
                            [places, 'an empty list of network rules replaces the earlier rules',
                             ruleTable('company mirror', 'allow'), '[network]\nrules = []\n',
                             'network      default allow, 0 rule(s)'],
                            [places, '`web.ports` replaces the earlier ports',
                             '[web]\nports = { opencode = 4096, docs = 8080 }\n', '[web]\nports = { app = 3000 }\n',
                             'web          listed: app 3000\n'],
                            [places, 'an MCP server with a new name joins the earlier one',
                             mcpTable('company', 'https://mcp.example.com/company'),
                             mcpTable('mine', 'https://mcp.example.com/mine'),
                             'mcp          company https://mcp.example.com/company, mine https://mcp.example.com/mine\n'],
                            [places, 'an MCP server with the same name replaces the earlier one',
                             mcpTable('company', 'https://mcp.example.com/v1'),
                             mcpTable('company', 'https://mcp.example.com/v2'),
                             'mcp          company https://mcp.example.com/v2\n'],
                        ]
                    }.sum()
    }

    def 'Applying `#applied` to the `oillamp.toml` oillamp wrote for a new lamp turns on that setting\'s line and changes no other line'() {
        reportInfo """
            Let's consider a lamp made with `oillamp at <dir>`, whose `oillamp.toml` oillamp wrote:
            every setting is a commented-out line holding its default. The user then starts the
            lamp with `oillamp at <dir> --apply-config-toml '$applied'`.

            oillamp writes the whole file again, but since it wrote the file itself, the new file
            differs from the old one in a single line: the setting's commented-out line becomes
            an active line with the applied value, in the same place and with the same comment
            beside it. TOML can write one setting in several forms, such as a dotted key or an
            inline table; each gives the same line. Applying the same TOML once more changes
            nothing.
        """
        given: 'a lamp that `oillamp at <dir>` made, and the lines of its `oillamp.toml`'
            var lamp = host.lampPath()
            host.oillamp.run('at', lamp.toString())
            var file = lamp.resolve('oillamp.toml')
            var before = Files.readAllLines(file)

        when: 'the user starts the lamp with the TOML applied'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', applied).succeeded()
            var after = Files.readAllLines(file)

        then: "the file differs in one line only: the commented-out line of the setting is now `$line`"
            after.size() == before.size()
            var changed = (0..<after.size()).findAll { after[it] != before[it] }
            changed.size() == 1
            after[changed[0]] == line
            before[changed[0]].startsWith('# ' + line.takeWhile { it != ' ' && it != '=' })

        when: 'the user applies the same TOML once more'
            host.oillamp.run('at', lamp.toString(), '--apply-config-toml', applied)

        then: 'the file is as it was after the first time'
            Files.readAllLines(file) == after

        where:
            applied                                 || line
            'display.width = 2560'                  || 'width  = 2560'
            '[display]\nwidth = 2560'               || 'width  = 2560'
            'display = { width = 2560 }'            || 'width  = 2560'
            'recording.enabled = true'              || 'enabled        = true     # true to record the desktop for the whole session'
            'network.default = "deny"'              || 'default        = "deny"   # applies when no rule matches'
            'web.publish = "ask"'                   || 'publish = "ask"               # "listed": the ports below; a link answers once a server'
            'schedule.max_agent_jobs = 3'           || 'max_agent_jobs             = 3    # how many jobs the agent may have at once'
            'agent_tools.max_parallel_subagents = 8' || 'max_parallel_subagents = 8'
    }

    def 'Applying settings to an `oillamp.toml` the user wrote keeps each of the user\'s comments with the setting or table it was written for'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` the user wrote by hand, with comments of
            their own: one above the `[display]` table, one above the `width` key, one beside each
            of `width` and `wallpaper`, a block of notes that stands apart from the settings
            after an empty line, and a note at the end of the file. The user then starts the lamp
            with `oillamp at <dir> --apply-config-toml` to change the wallpaper and switch on the
            schedule.

            oillamp writes the whole file again in the documented layout. A comment directly
            above a table's header or a key stays directly above it, and a comment beside a value
            stays beside it, in place of the comment oillamp would write there. A block of notes
            after an empty line stays after the setting it followed, and a note at the end of the
            file stays at the end. Each comment appears once. The settings the file did not set
            are added as commented-out lines with their defaults, such as `# height = 1080`.
        """
        given: 'a lamp whose `oillamp.toml` the user wrote, with their own comments'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                # Sized for the projector in room 4.
                [display]
                # The projector cannot show more.
                width = 1280         # pixels
                wallpaper = "lamp"   # we liked this one

                # Ask Kim before changing the size:
                # the projector is shared.

                # Last checked on 2026-12-01.
                '''.stripIndent())

        when: 'the user starts the lamp with a new wallpaper and the schedule switched on, as applied TOML'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml',
                    'display.wallpaper = "waves"\nschedule.enabled = true\n').succeeded()
            var text = Files.readString(lamp.resolve('oillamp.toml'))
            var lines = text.readLines()
            var at = { String start -> lines.findIndexOf { it.startsWith(start) } }

        then: 'the file sets the user\'s width, the new wallpaper and the schedule, and nothing else'
            settingsIn(text) == ['schema_version': 1, 'display.width': 1280, 'display.wallpaper': 'waves',
                                 'schedule.enabled': true]

        and: 'the comment above `[display]` is still directly above it, and the one above `width` directly above `width`'
            lines[at('[display]') - 1] == '# Sized for the projector in room 4.'
            lines[at('width') - 1] == '# The projector cannot show more.'

        and: 'the comments beside `width` and `wallpaper` are still beside their values, and oillamp\'s comment about the wallpapers is not added below the user\'s'
            lines[at('width')] ==~ /width\s+= 1280\s+# pixels/
            lines[at('wallpaper')] ==~ /wallpaper\s+= "waves"\s+# we liked this one/
            lines[at('wallpaper') + 1].isBlank()

        and: 'the block of notes still follows `wallpaper`, after an empty line, and the last note is still at the end'
            lines[at('# Ask Kim') - 1].isBlank()
            lines[at('# Ask Kim') + 1] == '# the projector is shared.'
            at('# Ask Kim') > at('wallpaper')
            at('# Ask Kim') < at('# background')
            lines.findAll { !it.isBlank() }.last() == '# Last checked on 2026-12-01.'

        and: 'each of the user\'s comments is in the file once'
            ['Sized for the projector', 'cannot show more', '# pixels', 'we liked this one', 'Ask Kim',
             'the projector is shared', 'Last checked'].every { text.count(it) == 1 }

        and: 'the settings the file did not set are there as commented-out defaults, such as the height and the AG-UI server'
            lines.any { it ==~ /# height\s+= 1080/ }
            lines.any { it ==~ /# serve\s+= "off".*/ }
    }

    def 'A setting that a lamp\'s `oillamp.toml` sets to its default value stays set when applied settings change the file'() {
        reportInfo """
            Let's consider a lamp made by an older oillamp, which wrote every default into
            `oillamp.toml` as an active line: `width  = 1920`, `height = 1080`, `memory = "16g"`.
            Each of these lines sets its setting, even though the value is the default. Meanwhile
            the user-wide file `~/.config/oillamp/config.toml` asks for a 2560x1440 desktop, which
            this lamp overrides.

            When the user starts the lamp with `--apply-config-toml` to change the wallpaper,
            oillamp writes the file again and keeps those lines active. If it turned them into
            commented-out defaults because their values are the defaults, the lamp's desktop
            would grow to the user-wide 2560x1440 without anyone asking for it. The old file's
            comment at the top stays at the top, once, in place of the one oillamp writes today.
        """
        given: 'a user-wide file with a 2560x1440 desktop'
            host.givenGlobalConfig('[display]\nwidth  = 2560\nheight = 1440\n')

        and: 'a lamp whose `oillamp.toml` an older oillamp wrote, with the defaults as active lines'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                # oillamp lamp configuration. Edited by you, never visible to the agent.
                schema_version = 1

                [display]
                width  = 1920
                height = 1080
                wallpaper = "lamp"        # "lamp": the lamp on a panel

                [limits]
                memory = "16g"
                '''.stripIndent())

        when: 'the user starts the lamp with `display.wallpaper = "waves"` as applied TOML'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.wallpaper = "waves"').succeeded()
            var text = Files.readString(lamp.resolve('oillamp.toml'))

        then: 'the file still sets the width, the height and the memory to their defaults, besides the new wallpaper'
            settingsIn(text) == ['schema_version': 1, 'display.width': 1920, 'display.height': 1080,
                                 'display.wallpaper': 'waves', 'limits.memory': '16g']

        and: 'so the desktop stays 1920x1080'
            effectiveSettings(lamp).contains('1920x1080')

        and: 'the old file\'s first comment is still the first line, appears once, and the comment oillamp writes there today is not added'
            text.readLines().first() == '# oillamp lamp configuration. Edited by you, never visible to the agent.'
            text.count('Edited by you') == 1
            !text.contains('A setting commented out with')
    }

    def 'Applied network rules replace the rule tables of `oillamp.toml` with their comments, and an applied MCP server replaces only the server of its name'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` lists two network rules and two MCP
            servers, each with a comment of the user's directly above its table. The user starts
            the lamp with `oillamp at <dir> --apply-config-toml` and one new rule, together with a
            new address for the MCP server named `docs`.

            Network rules replace the earlier rules as a whole. So the file then lists only the
            new rule, and the comments above the old rule tables are gone with them. MCP servers
            merge by `name`. So the table of `docs` holds the new address and keeps the user's
            comment above it, and the server `tickets`, which the applied TOML does not name, stays
            as it was, with its comment.
        """
        given: 'a lamp whose `oillamp.toml` has two rules and two MCP servers, each with the user\'s comment above it'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                # The mirror of the build team.
                [[network.rules]]
                label  = "build mirror"
                action = "allow"
                hosts  = ["mirror.build.example.com"]

                # Nothing inside the office network.
                [[network.rules]]
                label  = "no office"
                action = "deny"
                cidrs  = ["10.0.0.0/8"]

                # Our manuals.
                [[network.mcp]]
                name = "docs"
                url  = "https://mcp.example.com/docs-v1"

                # The ticket system.
                [[network.mcp]]
                name = "tickets"
                url  = "https://mcp.example.com/tickets"
                '''.stripIndent())

        when: 'the user starts the lamp with one new rule and a new address for `docs`, as applied TOML'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', '''\
                [[network.rules]]
                label  = "package registry"
                action = "allow"
                hosts  = ["registry.npmjs.org"]

                [[network.mcp]]
                name = "docs"
                url  = "https://mcp.example.com/docs-v2"
                '''.stripIndent()).succeeded()
            var text = Files.readString(lamp.resolve('oillamp.toml'))
            var settings = new TomlMapper().readTree(text)
            var lines = text.readLines()

        then: 'the file lists only the new rule, and the comments above the old rules are gone'
            settings.at('/network/rules').size() == 1
            settings.at('/network/rules/0/label').asText() == 'package registry'
            !text.contains('The mirror of the build team.')
            !text.contains('Nothing inside the office network.')

        and: 'the file lists both MCP servers: `tickets` as it was, then `docs` at its new address, since an applied server goes after those it does not replace'
            settings.at('/network/mcp').collect { it.get('name').asText() + ' ' + it.get('url').asText() } ==
                    ['tickets https://mcp.example.com/tickets', 'docs https://mcp.example.com/docs-v2']

        and: 'the user\'s comment is still directly above the table of each MCP server'
            var names = lines.findIndexValues { it ==~ /name\s+= "(docs|tickets)"/ }*.intValue()
            lines[names[0] - 2] == '# The ticket system.'
            lines[names[1] - 2] == '# Our manuals.'
            names.every { lines[it - 1] == '[[network.mcp]]' }
    }

    def 'Applied settings keep the meaning of a setting that `oillamp.toml` writes as #form'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` the user wrote in one of the forms TOML
            allows besides a plain `key = value` line under its table: $form. The user starts the
            lamp with `oillamp at <dir> --apply-config-toml 'display.wallpaper = "waves"'`.

            oillamp writes the whole file again in its own layout, which may write the setting in
            another form. The setting keeps its value, and the file is still valid: it holds the
            user's setting and the new wallpaper, and nothing else.
        """
        given: "a lamp whose `oillamp.toml` writes a setting as $form"
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n' + toml)
            var settingsBefore = settingsIn(Files.readString(lamp.resolve('oillamp.toml')))

        when: 'the user starts the lamp with a new wallpaper as applied TOML'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', 'display.wallpaper = "waves"').succeeded()
            var text = Files.readString(lamp.resolve('oillamp.toml'))

        then: 'the file holds the user\'s setting with its value, and the new wallpaper'
            settingsIn(text) == settingsBefore + ['display.wallpaper': 'waves']

        and: '`oillamp config <dir> check` finds the file valid'
            host.oillamp.run('config', lamp.toString(), 'check').succeeded()

        where:
            form                                          | toml
            'an inline table'                             | 'display = { width = 1280, height = 720 }\n'
            'a dotted key at the top of the file'         | 'limits.memory = "8g"\n'
            'a list over several lines'                   | '[image]\nextra_apt_packages = [\n    "ffmpeg",\n    "imagemagick",\n]\n'
            'a text over several lines'                   | '[host_access]\nchecker_instructions = \'\'\'\nNever touch ~/secrets.\nAsk before deleting.\n\'\'\'\n'
            'a text with quotes and a backslash in it'    | '[git]\nidentity = "custom"\nname = "Ada \\"the agent\\" L\\\\L"\nemail = "ada@example.com"\n'
            'a table of web ports'                        | '[web]\nports = { opencode = 4096, site = 8080 }\n'
    }

    // ─── applying settings to a sleeping lamp ──────────────────────────────────────────────

    def '`oillamp config <dir>` saves TOML #how into a sleeping lamp\'s `oillamp.toml` without starting it, and changes only the lines of the settings it sets'() {
        reportInfo """
            Let's consider a lamp that sleeps: no session runs, and the person wants to change a
            setting for the next start without starting the lamp now. As `oillamp at` takes TOML
            with `--apply-config <file>` or `--apply-config-toml <text>`, `oillamp config <dir>`
            takes it with `apply <file>` or `apply-toml <text>`, here $how. It merges the TOML into
            the lamp's `oillamp.toml` as `oillamp at` would, and starts nothing. `apply -` reads the
            TOML from standard input: a program that embeds oillamp passes it that way, so that what
            it holds, such as the checker's instructions, never shows in the list of the machine's
            processes.

            Here the lamp's `oillamp.toml` is the one oillamp wrote for it, and the TOML sets the
            desktop width and the level of web publishing. The file changes in exactly the two lines
            of those settings, which are turned on with the applied values. The command then prints
            the settings the lamp now has, as `oillamp config <dir> show-effective` does. Applying
            the same TOML again leaves the file as it is.
        """
        given: 'a sleeping lamp, with the `oillamp.toml` oillamp wrote for it'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = lamp.resolve('oillamp.toml')
            var before = Files.readAllLines(file)
            var toml = 'display.width = 2560\n[web]\npublish = "ask"\n'

        when: "`oillamp config <dir>` is given the TOML $how"
            var applied = apply(lamp, toml, how)
            var after = Files.readAllLines(file)

        then: 'it succeeds, prints the new width and publishing level, and reports no session'
            applied.succeeded()
            applied.console().contains('2560x1080')
            applied.console().contains('web          ask:')
            !applied.events().any { it instanceof LampEvent.Summary }

        and: 'the file differs only in the lines of `width` and `publish`, which are turned on with the applied values'
            after.size() == before.size()
            (0..<after.size()).findAll { after[it] != before[it] }.collect { after[it] } ==
                    ['width  = 2560', 'publish = "ask"               # "listed": the ports below; a link answers once a server']

        when: 'the same TOML is applied again'
            assert apply(lamp, toml, how).succeeded()

        then: 'the file is as it was after the first time'
            Files.readAllLines(file) == after

        where:
            how << ['as text, with `apply-toml <text>`', 'in a file, with `apply <file>`',
                    'on standard input, with `apply -`']
    }

    def '`oillamp config <dir> apply-toml` refuses #what, and leaves `oillamp.toml` as it was'() {
        reportInfo """
            Let's consider TOML given to `oillamp config <dir> apply-toml` that the lamp cannot take:
            $what. oillamp checks the merged settings, the user-wide file's included, before it
            writes anything, by the same rules as `oillamp config <dir> check`. It refuses the TOML
            with the problem code of the mistake, `$code`, names `$names`, and leaves the lamp's
            `oillamp.toml` byte for byte as it was.
        """
        given: 'a sleeping lamp, and the text of its `oillamp.toml`'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var before = Files.readString(lamp.resolve('oillamp.toml'))

        when: '`oillamp config <dir> apply-toml` runs with the TOML'
            var applied = host.oillamp.run('config', lamp.toString(), 'apply-toml', toml)

        then: "it fails with `$code`, naming `$names`"
            applied.status() == LampExitStatus.USAGE
            applied.reported(code)
            applied.console().contains(names)

        and: 'the file is as it was'
            Files.readString(lamp.resolve('oillamp.toml')) == before

        where:
            what                                       | toml                                     || code             | names
            'a word `host_access.may` does not know'   | 'host_access.may = "everything"'         || 'OIL-CONFIG-004' | 'host_access.may'
            'a level of web publishing that is not one'| 'web.publish = "sometimes"'              || 'OIL-CONFIG-004' | 'web.publish'
            'a desktop 10 pixels wide'                 | 'display.width = 10'                     || 'OIL-CONFIG-004' | 'display.width'
            'a key that oillamp does not know'         | 'display.colour = "blue"'                || 'OIL-CONFIG-002' | 'display.colour'
            'checker instructions of more than 64 KiB' | "host_access.checker_instructions = \"${'x' * 70_000}\"" || 'OIL-CONFIG-004' | 'more than 64 KiB'
            'text that is not TOML'                    | 'display.width = = 3'                    || 'OIL-CONFIG-001' | 'oillamp config apply-toml'
    }

    def '`oillamp config <dir> apply-toml` refuses to change `oillamp.toml` while the lamp\'s session runs, and the file stays as it was'() {
        reportInfo """
            Let's consider a lamp whose session runs. A session reads `oillamp.toml` only as it
            starts, so a change written now would not apply to it, and the file would say something
            the running session does not do. `oillamp config <dir> apply-toml` therefore refuses while the
            session runs, as the lamp is busy, and writes nothing.
        """
        given: 'a lamp whose session runs, and the text of its `oillamp.toml`'
            var lamp = host.lampPath()
            var running = host.client.at(CliCommand.At.of(lamp))
            assert running.awaitRunning(Duration.ofSeconds(30))
            var before = Files.readString(lamp.resolve('oillamp.toml'))

        when: '`oillamp config <dir> apply-toml` runs with a new desktop width'
            var applied = host.oillamp.run('config', lamp.toString(), 'apply-toml', 'display.width = 2560')

        then: 'it fails as busy, and the file is as it was'
            applied.status() == LampExitStatus.LAMP_BUSY
            Files.readString(lamp.resolve('oillamp.toml')) == before

        cleanup:
            running?.close()
    }

    def '`oillamp config <dir> apply-toml` saves an applied setting without copying the settings of `~/.config/oillamp/config.toml` into the lamp\'s file'() {
        reportInfo """
            Let's consider a user whose `~/.config/oillamp/config.toml` gives every lamp a
            2560x1440 desktop, and a sleeping lamp whose `oillamp.toml` sets no desktop size. The
            person applies `limits.memory = "8g"` with `oillamp config <dir> apply-toml`.

            The lamp's file then sets the memory and still no desktop size, so the lamp keeps taking
            the size from the user-wide file, and follows when the user changes it there.
        """
        given: 'a user-wide file with a 2560x1440 desktop, and a sleeping lamp'
            host.givenGlobalConfig('[display]\nwidth  = 2560\nheight = 1440\n')
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        when: '`oillamp config <dir> apply-toml` runs with `limits.memory = "8g"`'
            assert host.oillamp.run('config', lamp.toString(), 'apply-toml', 'limits.memory = "8g"').succeeded()

        then: 'the lamp\'s file sets the memory and nothing else'
            settingsIn(Files.readString(lamp.resolve('oillamp.toml'))) == ['schema_version': 1, 'limits.memory': '8g']

        and: 'the lamp still has the user-wide 2560x1440 desktop'
            effectiveSettings(lamp).contains('2560x1440')
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** The tables a lamp's `oillamp.toml` documents, in the order it has them. */
    static final List<String> TABLES = ['display', 'viewer', 'terminal', 'recording', 'history', 'limits', 'network',
                                        'web', 'agui', 'acp', 'llm', 'model', 'git', 'agent_tools', 'image', 'host',
                                        'timeouts', 'schedule', 'autosave', 'host_access']

    static String ruleTable(String label, String action) {
        "[[network.rules]]\nlabel  = \"$label\"\naction = \"$action\"\nhosts  = [\"${label.replace(' ', '-')}.example.com\"]\n\n"
    }

    static String mcpTable(String name, String url) {
        "[[network.mcp]]\nname = \"$name\"\nurl  = \"$url\"\n\n"
    }

    /** Gives `oillamp config <dir>` the TOML as text, in a file, or on standard input, as `how` says. */
    private def apply(Path lamp, String toml, String how) {
        if (how.contains('apply-toml')) return host.oillamp.run('config', lamp.toString(), 'apply-toml', toml)
        if (how.contains('apply <file>')) {
            Path file = Files.writeString(tmp.resolve('settings.toml'), toml)
            return host.oillamp.run('config', lamp.toString(), 'apply', file.toString())
        }
        host.machine { it.standardInput(new ByteArrayInputStream(toml.getBytes('UTF-8'))) }
        host.oillamp.run('config', lamp.toString(), 'apply', '-')
    }

    /** What `oillamp config <dir> show-effective` prints for the lamp. */
    private String effectiveSettings(Path lamp) {
        var outcome = host.oillamp.run('config', lamp.toString(), 'show-effective')
        assert outcome.succeeded()
        outcome.events().find { it instanceof LampEvent.Answer }.text()
    }

    /**
     * Every setting a TOML text sets, by its dotted key, such as `display.width`: a list as the
     * whole list, and an empty table as nothing, since a table header alone sets nothing.
     */
    static Map<String, Object> settingsIn(String toml) {
        var mapper = new TomlMapper()
        var settings = new TreeMap<String, Object>()
        var collect
        collect = { String path, JsonNode node ->
            if (node.isObject()) node.properties().each { collect(path ? "$path.$it.key" : it.key, it.value) }
            else settings[path] = mapper.convertValue(node, Object)
        }
        collect('', mapper.readTree(toml))
        settings
    }

    /**
     * The file with the `# ` removed from the front of each commented-out setting or table
     * header, such as `# width  = 1920` or `# [[network.rules]]`, and from the lines its value
     * continues on. Prose comments and examples, which are indented further, such as
     * `#   label = "…"`, stay as they are.
     */
    static String withTheDefaultsTurnedOn(String toml) {
        var out = []
        int depth = 0
        boolean inText = false
        for (String line : toml.split('\n', -1)) {
            boolean continuing = depth > 0 || inText
            if (continuing && line.startsWith('#')) line = line.substring(line.startsWith('# ') ? 2 : 1)
            else if (!continuing && line ==~ /# (\[|[A-Za-z0-9_-]+\s*=).*/) line = line.substring(2)
            else { out << line; continue }
            out << line
            // Follow the brackets and the triple-quoted text of the line's value, up to its comment.
            for (int i = 0; i < line.length(); i++) {
                if (line.startsWith("'''", i)) { inText = !inText; i += 2; continue }
                if (inText) continue
                char c = line.charAt(i)
                if (c == '#') break
                if (c == '"') { i++; while (i < line.length() && line.charAt(i) != '"') i += line.charAt(i) == '\\' ? 2 : 1; continue }
                if (c == '[' || c == '{') depth++
                if (c == ']' || c == '}') depth--
            }
            if (line ==~ /\s*\[\[?[^\]]+\]\]?.*/) depth = 0   // a table header opens no value
        }
        out.join('\n')
    }
}
