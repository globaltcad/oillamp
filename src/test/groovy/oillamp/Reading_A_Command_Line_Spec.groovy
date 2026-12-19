package oillamp

import dev.cli.CliCommand
import dev.cli.LampConfig
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.oillamp.CliCommandParserUtil
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title
import sprouts.Association
import sprouts.Tuple
import sprouts.ValueSet

import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@Title('Reading a command line')
@Narrative('''
`CliCommand` says what oillamp is asked, and has two ways in. A person types a command line, which
the engine reads into a `CliCommand`. An application builds the `CliCommand`, and
`CliCommand.arguments()` writes it as the words `oillamp` is called with, which the engine reads
again. If the two ever disagree, an application asks for one thing and the engine does another. So
they are each other's inverse, and these scenarios keep them in step: for a command of every kind,
and every switch, what is written reads back as the same command.

Two things are lost on the way and so are left out of the comparison. An id of a snapshot or a
conversation written whole, a `Full`, is only text on a command line, and the engine reads it back
as the `Partial` it reads every id as. And text that never goes on a command line, such as the
TOML of `config apply -`, a prompt, a tool's answer or a model's key, travels beside it, in
`standardInput()` and `environment()`: the command line only says that it does, with `-`,
`--prompt-stdin` or the name of an environment variable, and what the engine reads back holds the
name but not the text.
''')
@Subject([CliCommand])
class Reading_A_Command_Line_Spec extends Specification {

    static final Path LAMP = Path.of('/lamps/north')
    static final Instant NOON = Instant.parse('2026-10-01T12:00:00Z')
    static final Clock CLOCK = Clock.fixed(NOON, ZoneOffset.UTC)

    // TODO: This violates encapsulation. `CliCommandParserUtil` is an internal, package-private class of
    // the engine, which this spec can only call because Groovy ignores Java's access rules. Ideally this
    // spec is refactored to use the public API only. That is not possible yet, because the public API has
    // no way to ask the engine which `CliCommand` it reads from a command line without running it.
    /** What the engine reads `line` as: the command, or the failure's words. */
    static CliCommand read(List<String> line) {
        var result = CliCommandParserUtil.parse(Tuple.of(String, line), CLOCK)
        assert result.ok: "the engine refused ${line}: ${result.problems()*.whatHappened()}"
        result.value().command()
    }

    static ValueSet flags(Class type, constants) { ValueSet.of(type, constants as List) }

    static snapshot(String id) { new LampId.Save.Partial(id) }
    static conversation(String id) { new LampId.Conversation.Partial(id) }

    def 'Every command, written as arguments, is read back as the same command'() {
        reportInfo """
            For one command of every kind, `arguments()` writes the words and the engine's reading
            of them gives an equal command. The commands carry what is hard to write: a message that
            starts with a dash, TOML text, a lamp path, several lamps, optional values left out and
            given, and ids typed as the start of an id.
        """
        when: 'the command is written as arguments and read again'
            var arguments = command.arguments().toList()
            var again = read(arguments)

        then: 'what the engine reads is the command that was written'
            again == command

        where:
            command << [
                new CliCommand.NoCommand(),
                new CliCommand.Version(),
                new CliCommand.Help(),
                new CliCommand.About(),
                new CliCommand.Guide(),
                new CliCommand.Completion(),
                new CliCommand.Image(),
                new CliCommand.Doctor(Optional.empty(), ValueSet.of(CliCommand.Doctor.Flag)),
                new CliCommand.Doctor(Optional.of(LAMP), flags(CliCommand.Doctor.Flag, CliCommand.Doctor.Flag.values())),
                new CliCommand.Config.Check(LAMP, ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.Config.ShowEffective(LAMP, ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.Config.ShowPath(LAMP, ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.File(Path.of('extra.toml')), ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.StandardInput(Optional.empty()), flags(CliCommand.Config.Flag, [CliCommand.Config.Flag.DRY_RUN])),
                new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.Patch(Optional.empty()), ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.Inline('-[web]\npublish = "any"\n'), ValueSet.of(CliCommand.Config.Flag)),
                new CliCommand.At(LAMP, Optional.empty(), Optional.empty(), CliCommand.ModelOverride.NONE,
                        Optional.empty(), Optional.empty(), Optional.empty(), NO_TOKENS, ValueSet.of(CliCommand.At.Flag)),
                new CliCommand.At(LAMP, Optional.of(new CliCommand.ConfigInput.File(Path.of('overlay.toml'))),
                        Optional.of(Path.of('/data/work')),
                        new CliCommand.ModelOverride(Optional.of(URI.create('https://api.eu.edenai.run')),
                                Optional.of('MY_KEY'), Optional.of('azure/gpt-6.1-sol')),
                        Optional.of('MY_INSTRUCTIONS'), Optional.empty(), Optional.of(new CliCommand.At.HostAccessGrant('MY_RULES')),
                        TOKEN_VARIABLES,
                        // Every switch that goes with the others; the rest contradict one of these.
                        flags(CliCommand.At.Flag, CliCommand.At.Flag.values() - [CliCommand.At.Flag.NO_WINDOWS,
                                CliCommand.At.Flag.NO_VIEWER, CliCommand.At.Flag.SPAWN_SHELL, CliCommand.At.Flag.NO_OPENCODE_WEB])),
                new CliCommand.At(LAMP, Optional.of(new CliCommand.ConfigInput.Inline('[display]\nwallpaper = "waves"\n')),
                        Optional.empty(), CliCommand.ModelOverride.NONE, Optional.empty(), Optional.empty(), Optional.empty(),
                        NO_TOKENS, ValueSet.of(CliCommand.At.Flag)),
                new CliCommand.Update(LAMP, flags(CliCommand.Update.Flag, CliCommand.Update.Flag.values())),
                new CliCommand.View(LAMP, ValueSet.of(CliCommand.View.Flag)),
                new CliCommand.Shell(LAMP, ValueSet.of(CliCommand.Shell.Flag)),
                new CliCommand.Stop(LAMP),
                new CliCommand.Status(LAMP),
                new CliCommand.Follow(LAMP, ValueSet.of(CliCommand.Follow.Flag)),
                new CliCommand.Acp(LAMP, Optional.empty()),
                new CliCommand.Acp(LAMP, Optional.of('azure/gpt-6.1-sol')),
                new CliCommand.List(),
                new CliCommand.Gui(ValueSet.of(CliCommand.Gui.Flag)),
                new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.PERSONAL])),
                new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.TECHNICAL])),
                new CliCommand.Remove(Tuple.of(Path, [LAMP, Path.of("/lamps/south")])),
                new CliCommand.Remove.Yes(Tuple.of(Path, [LAMP, Path.of("/lamps/south")])),
                new CliCommand.Remove.DryRun(Tuple.of(Path, [LAMP])),
                new CliCommand.Recordings(LAMP, Optional.empty(), ValueSet.of(CliCommand.Recordings.Flag)),
                new CliCommand.Recordings(LAMP, Optional.of('20260101-120000'), flags(CliCommand.Recordings.Flag, CliCommand.Recordings.Flag.values())),
                new CliCommand.History.List(LAMP),
                new CliCommand.History.List.All(LAMP),
                new CliCommand.History.Save(LAMP, ''),
                new CliCommand.History.Save(LAMP, '-before the upgrade'),
                new CliCommand.History.Restore(LAMP, snapshot('3fa9c1')),
                new CliCommand.History.Branches(LAMP),
                new CliCommand.History.Branch(LAMP, new LampId.Branch('rust-rewrite'), Optional.empty()),
                new CliCommand.History.Branch(LAMP, new LampId.Branch('rust-rewrite'), Optional.of(snapshot('3fa9c1'))),
                new CliCommand.History.Branch.Delete(LAMP, new LampId.Branch('rust-rewrite')),
                new CliCommand.History.Branch.Delete.Yes(LAMP, new LampId.Branch('rust-rewrite')),
                new CliCommand.History.Switch(LAMP, new LampId.Branch('main')),
                new CliCommand.History.Reset(LAMP, snapshot('3fa9c1')),
                new CliCommand.History.Reset.Yes(LAMP, snapshot('3fa9c1')),
                new CliCommand.History.Prune(LAMP),
                new CliCommand.History.Prune.Yes(LAMP),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('Say hello', new CliCommand.Agent.Prompt.Placement.Fresh())),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('- starts with a dash', new CliCommand.Agent.Prompt.Placement.Fresh())),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('go on', new CliCommand.Agent.Prompt.Placement.In(conversation('01a0ec69')))),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('after', new CliCommand.Agent.Prompt.Placement.After(conversation('01a0ec69'), 'msg-4'))),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('instead', new CliCommand.Agent.Prompt.Placement.InsteadOf(conversation('01a0ec69'), 'msg-2'))),
                new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(Optional.empty())),
                new CliCommand.Agent.Prompt.NoWait(LAMP, new CliCommand.Agent.Prompt.Source.Given('Say hello', new CliCommand.Agent.Prompt.Placement.Fresh())),
                new CliCommand.Agent.Prompt.NoWait(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(Optional.empty())),
                new CliCommand.Agent.Cancel(LAMP, Optional.empty()),
                new CliCommand.Agent.Cancel(LAMP, Optional.of(new LampId.Run('run-3'))),
                new CliCommand.Agent.Conversations(LAMP, Optional.empty()),
                new CliCommand.Agent.Conversations(LAMP, Optional.of(conversation('01a0ec69'))),
                new CliCommand.Agent.Model(LAMP, 'azure/gpt-6.1-sol'),
                new CliCommand.Agent.Model(LAMP, 'azure/gpt-6.1-sol', Optional.of('NEW_KEY'), Optional.empty()),
                new CliCommand.Agent.Instructions(LAMP, 'MY_INSTRUCTIONS'),
                new CliCommand.Agent.Allow(LAMP, new LampId.Question('question-3')),
                new CliCommand.Agent.Deny(LAMP, new LampId.Question('question-3')),
                new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'), ValueSet.of(CliCommand.Agent.ToolResult.Flag), Optional.empty(), Optional.empty()),
                new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'),
                        flags(CliCommand.Agent.ToolResult.Flag, CliCommand.Agent.ToolResult.Flag.values()), Optional.of(new LampId.Run('run-3')), Optional.empty()),
                new CliCommand.Agent.Schedule.List(LAMP),
                new CliCommand.Agent.Schedule.Add(LAMP, '- check the mail', new CliCommand.Agent.Schedule.When.Repeat('0 9 * * 1-5'), Optional.empty()),
                new CliCommand.Agent.Schedule.Add(LAMP, 'once', new CliCommand.Agent.Schedule.When.Once(NOON.plusSeconds(7200)),
                        Optional.of(NOON.plusSeconds(86400))),
                new CliCommand.Agent.Schedule.Remove(LAMP, new LampId.Job('job-3')),
                new CliCommand.Agent.Schedule.Enable(LAMP, new LampId.Job('job-3')),
                new CliCommand.Agent.Schedule.Disable(LAMP, new LampId.Job('job-3')),
                new CliCommand.Agent.Schedule.Pause(LAMP),
                new CliCommand.Agent.Schedule.Resume(LAMP),
            ]
    }

    def 'An `At` command cannot hold two switches that contradict each other: #first and #second'() {
        reportInfo """
            An application builds the command itself, so the check of a typed command line does not
            protect it. The record refuses the pair as it is made, with the words a person who
            typed both options would read.
        """
        when: 'an application switches on both'
            CliCommand.At.of(LAMP).with(first).with(second)

        then: 'it gets an exception that says which options clash'
            var refused = thrown(IllegalArgumentException)
            refused.message.contains(option)

        where:
            first                                | second                              || option
            CliCommand.At.Flag.SPAWN_SHELL        | CliCommand.At.Flag.NO_SHELL          || '--no-shell'
            CliCommand.At.Flag.NO_VIEWER          | CliCommand.At.Flag.SPAWN_VIEWER      || '--spawn-viewer'
            CliCommand.At.Flag.SPAWN_OPENCODE_WEB | CliCommand.At.Flag.NO_OPENCODE_WEB   || '--no-opencode-web'
            CliCommand.At.Flag.NO_WINDOWS         | CliCommand.At.Flag.SPAWN_SHELL       || '--no-windows'
    }

    def 'Each switch of each command, written alone, is read back as that switch and no other'() {
        reportInfo """
            A switch is written as `--` and its constant's name in lower case with dashes, and the
            engine reads the same option back into the same constant. A constant that was misspelt,
            or taken by the wrong command, would show here: the engine refuses an option the
            command does not take.
        """
        when: 'the command with one switch is written and read again'
            var command = build(flags(type, [flag]))
            var again = read(command.arguments().toList())

        then: 'the engine reads the same command, with that switch'
            again == command

        where:
            [type, build, flag] << [
                [CliCommand.Doctor.Flag,  { f -> new CliCommand.Doctor(Optional.of(LAMP), f) }],
                [CliCommand.Config.Flag,  { f -> new CliCommand.Config.Check(LAMP, f) }],
                [CliCommand.At.Flag,      { f -> new CliCommand.At(LAMP, Optional.empty(), Optional.empty(), CliCommand.ModelOverride.NONE, Optional.empty(), Optional.empty(), Optional.empty(), NO_TOKENS, f) }],
                [CliCommand.Update.Flag,  { f -> new CliCommand.Update(LAMP, f) }],
                [CliCommand.View.Flag,    { f -> new CliCommand.View(LAMP, f) }],
                [CliCommand.Shell.Flag,   { f -> new CliCommand.Shell(LAMP, f) }],
                [CliCommand.Follow.Flag,  { f -> new CliCommand.Follow(LAMP, f) }],
                [CliCommand.Recordings.Flag, { f -> new CliCommand.Recordings(LAMP, Optional.empty(), f) }],
                [CliCommand.Agent.ToolResult.Flag, { f -> new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'), f, Optional.empty(), Optional.empty()) }],
                [CliCommand.Gui.Flag, { f -> new CliCommand.Gui(f) }],
            ].collectMany { type, build -> type.enumConstants.collect { [type, build, it] } }
    }

    def 'A command line as a person types it is read as the command it means, and that command writes it back in one normal form'() {
        reportInfo """
            People type short forms and different orders: `-m` for `--message`, `--message=x`, options
            before the arguments, a time as `in 2h` (written `in~2h` in the table, `~` standing for the space inside one argument). The engine reads them as the command they
            mean. Writing that command as arguments and reading them again gives the command back.
        """
        when: 'the typed line is read, written as arguments, and read again'
            var command = read(typed.tokenize(' ').collect { it.replace('~', ' ') })
            var again = read(command.arguments().toList())

        then: 'the line meant the expected command, and the written form means it too'
            command == expected
            again == expected

        where:
            typed                                                    || expected
            '--verbose history /lamps/north save -m draft'           || new CliCommand.History.Save(LAMP, 'draft')
            'history /lamps/north save --message=draft'              || new CliCommand.History.Save(LAMP, 'draft')
            'history /lamps/north list --all'                        || new CliCommand.History.List.All(LAMP)
            'history /lamps/north'                                   || new CliCommand.History.List(LAMP)
            'gui'                                                     || new CliCommand.Gui(ValueSet.of(CliCommand.Gui.Flag))
            'gui --personal'                                          || new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.PERSONAL]))
            'gui --technical'                                         || new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.TECHNICAL]))
            'history /lamps/north reset 3fa9c1 -y'                   || new CliCommand.History.Reset.Yes(LAMP, snapshot('3fa9c1'))
            'remove /lamps/north --yes --dry-run'                    || new CliCommand.Remove.DryRun(Tuple.of(Path, [LAMP]))
            'agent /lamps/north schedule add --at=in~2h x'           || new CliCommand.Agent.Schedule.Add(LAMP, 'x',
                                                                            new CliCommand.Agent.Schedule.When.Once(Instant.parse('2026-10-01T12:00:00Z').plusSeconds(7200)), Optional.empty())
            'at /lamps/north --no-viewer --init --model=azure/x'     || new CliCommand.At(LAMP, Optional.empty(), Optional.empty(),
                                                                            new CliCommand.ModelOverride(Optional.empty(), Optional.empty(), Optional.of('azure/x')),
                                                                            Optional.empty(), Optional.empty(), Optional.empty(), NO_TOKENS,
                                                                            flags(CliCommand.At.Flag, [CliCommand.At.Flag.INIT, CliCommand.At.Flag.NO_VIEWER]))
    }

    def '`oillamp gui` asks for the technical tone by default, and the personal tone with `--personal`'() {
        reportInfo """
            Oillamp's `gui` command starts Oillamp - GUI in the technical tone unless the user
            has already chosen a tone, which wins like a chosen palette does. The command tells
            the app its default through an environment variable; `--personal` asks for the
            playful tone, and `--technical` names the technical default explicitly.
        """
        expect:
            new CliCommand.Gui(ValueSet.of(CliCommand.Gui.Flag)).environment()
                    .get(CliCommand.Gui.TONE_VARIABLE) == Optional.of('TECHNICAL')
            new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.PERSONAL])).environment()
                    .get(CliCommand.Gui.TONE_VARIABLE) == Optional.of('PLAYFUL')
            new CliCommand.Gui(flags(CliCommand.Gui.Flag, [CliCommand.Gui.Flag.TECHNICAL])).environment()
                    .get(CliCommand.Gui.TONE_VARIABLE) == Optional.of('TECHNICAL')
    }

    def 'A `Secret` compares by its text, and prints as `***secret***` wherever it is printed'() {
        reportInfo """
            A command that holds a model's key holds it as a `CliCommand.Secret`. Printing the
            `Secret`, or the command that holds it, as a log line or a failed comparison in a test
            does, never shows the text. Two `Secret`s with the same text are equal, so that commands
            that hold them can be compared; `value()` is the one way to read the text.
        """
        given: 'two secrets with one text, and a third with another'
            var key = new CliCommand.Secret('sk-live-7d3f')
            var same = new CliCommand.Secret('sk-live-7d3f')
            var other = new CliCommand.Secret('sk-live-0000')

        expect: 'they are equal when their texts are, and `value()` gives the text'
            key == same
            key.hashCode() == same.hashCode()
            key != other
            key.value() == 'sk-live-7d3f'

        and: 'the secret prints as `***secret***`'
            key.toString() == '***secret***'

        and: 'a record that holds the secret prints it the same way, without the text'
            var printed = Optional.of(key).toString()
            printed.contains('***secret***')
            !printed.contains('sk-live-7d3f')
    }

    def 'A command that holds text which never goes on a command line is read back as the command line says it: with `-`, `--prompt-stdin` or the variable\'s name, and without the text'() {
        reportInfo """
            The command written as arguments names where the text travels, and the engine reads the
            arguments into a command that holds that name and not the text, since the text is not
            on the command line. So the command read back equals the one written, with every
            `Secret` and every text that travels on standard input taken out.
        """
        when: 'the command is written as arguments and read again'
            var again = read(command.arguments().toList())

        then: 'the engine reads the command as it is written on the line, without the text'
            again == expected

        where:
            [command, expected] << [
                [new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.StandardInput('[web]\npublish = "any"\n'), ValueSet.of(CliCommand.Config.Flag)),
                 new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.StandardInput(Optional.empty()), ValueSet.of(CliCommand.Config.Flag))],
                [new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(LampPrompt.fresh('Say hello'))),
                 new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(Optional.empty()))],
                [new CliCommand.Agent.Prompt.NoWait(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(LampPrompt.fresh('Say hello'))),
                 new CliCommand.Agent.Prompt.NoWait(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(Optional.empty()))],
                [new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'), ValueSet.of(CliCommand.Agent.ToolResult.Flag), Optional.empty(), Optional.of('42')),
                 new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'), ValueSet.of(CliCommand.Agent.ToolResult.Flag), Optional.empty(), Optional.empty())],
                [new CliCommand.Agent.Instructions(LAMP, new CliCommand.Secret('Answer in Latin.')),
                 new CliCommand.Agent.Instructions(LAMP, 'OILLAMP_INSTRUCTIONS')],
                [new CliCommand.Agent.Model(LAMP, 'azure/gpt-6.1-sol', new CliCommand.Secret('sk-new')),
                 new CliCommand.Agent.Model(LAMP, 'azure/gpt-6.1-sol', Optional.of('OILLAMP_MODEL_KEY'), Optional.empty())],
                [keyedStart(), namedStart()],
            ]
    }

    static final Association<String, CliCommand.At.McpToken> NO_TOKENS =
            Association.betweenSorted(String, CliCommand.At.McpToken)
    static final Association<String, CliCommand.At.McpToken> TOKEN_VARIABLES =
            NO_TOKENS.put('tickets', new CliCommand.At.McpToken('TICKETS_TOKEN', Optional.empty()))

    static CliCommand.At keyedStart() {
        new CliCommand.At(LAMP, Optional.empty(), Optional.empty(),
                new CliCommand.ModelOverride(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(new CliCommand.Secret('sk-live-7d3f'))),
                Optional.empty(), Optional.of(new CliCommand.Secret('Answer in Latin.')),
                Optional.of(new CliCommand.At.HostAccessGrant(new CliCommand.Secret('Never touch ~/.ssh'))),
                NO_TOKENS.put('wiki', new CliCommand.At.McpToken('OILLAMP_MCP_TOKEN_WIKI', Optional.of(new CliCommand.Secret('wiki-token-9')))),
                ValueSet.of(CliCommand.At.Flag))
    }

    static CliCommand.At namedStart() {
        new CliCommand.At(LAMP, Optional.empty(), Optional.empty(),
                new CliCommand.ModelOverride(Optional.empty(), Optional.of('OILLAMP_MODEL_KEY'), Optional.empty()),
                Optional.of('OILLAMP_INSTRUCTIONS'), Optional.empty(),
                Optional.of(new CliCommand.At.HostAccessGrant('OILLAMP_CHECKER_INSTRUCTIONS')),
                NO_TOKENS.put('wiki', new CliCommand.At.McpToken('OILLAMP_MCP_TOKEN_WIKI', Optional.empty())),
                ValueSet.of(CliCommand.At.Flag))
    }

    def 'What a command holds that never goes on a command line is in `standardInput()` and `environment()`, and nowhere in `arguments()`'() {
        reportInfo """
            `standardInput()` is the text the engine reads from its standard input, `environment()` the
            variables it is started with. A command that holds no such text has neither. A command that
            does has it in exactly one of the two, and the text is not among its `arguments()`, which
            any user of the machine can read in the process list.
        """
        expect: 'the text is where the command says, and not in the arguments'
            command.standardInput() == input
            command.environment().collectEntries { [(it.first()): it.second()] } == variables
            command.arguments().toList().every { argument -> secrets.every { !argument.contains(it) } }

        where:
            [command, input, variables, secrets] << [
                [new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.StandardInput('[web]\npublish = "any"\n'), ValueSet.of(CliCommand.Config.Flag)),
                 Optional.of('[web]\npublish = "any"\n'), [:], ['publish']],
                [new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.File(Path.of('extra.toml')), ValueSet.of(CliCommand.Config.Flag)),
                 Optional.empty(), [:], []],
                [new CliCommand.Config.Apply(LAMP, new CliCommand.ConfigText.Patch(LampConfig.Patch.none().withHostAccess(
                        new LampConfig.HostAccessPatch(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                                Optional.of('Never touch the vault.')))), ValueSet.of(CliCommand.Config.Flag)),
                 Optional.of('[host_access]\nchecker_instructions = "Never touch the vault."\n'), [:], ['vault']],
                [new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.FromStandardInput(LampPrompt.fresh('Say hello'))),
                 Optional.of(LampPrompt.fresh('Say hello').toJson()), [:], ['Say hello']],
                [new CliCommand.Agent.Prompt(LAMP, new CliCommand.Agent.Prompt.Source.Given('Say hello', new CliCommand.Agent.Prompt.Placement.Fresh())),
                 Optional.empty(), [:], []],
                [new CliCommand.Agent.ToolResult(LAMP, new LampId.ToolCall('call_1'), ValueSet.of(CliCommand.Agent.ToolResult.Flag), Optional.empty(), Optional.of('forty-two')),
                 Optional.of('forty-two'), [:], ['forty-two']],
                [new CliCommand.Agent.Instructions(LAMP, new CliCommand.Secret('Answer in Latin.')),
                 Optional.empty(), ['OILLAMP_INSTRUCTIONS': 'Answer in Latin.'], ['Latin']],
                [keyedStart(), Optional.empty(),
                 ['OILLAMP_MODEL_KEY': 'sk-live-7d3f', 'OILLAMP_INSTRUCTIONS': 'Answer in Latin.', 'OILLAMP_CHECKER_INSTRUCTIONS': 'Never touch ~/.ssh',
                  'OILLAMP_MCP_TOKEN_WIKI': 'wiki-token-9'],
                 ['sk-live', 'Latin', '.ssh', 'wiki-token']],
                [namedStart(), Optional.empty(), [:], []],
            ]
    }

    def 'A command that names a variable and also holds the text for it is refused, as is a secret that cannot be used'() {
        reportInfo """
            A `ModelOverride` with a `key` names no variable of its own, since the command chooses the
            one the key travels in. Instructions that are blank, or that no agent could use because
            they are longer than 64 KiB, are refused when the command is built and not when the
            engine reads them.
        """
        when: 'the command is built'
            build()

        then: 'it is refused, and the message says why'
            var refused = thrown(IllegalArgumentException)
            refused.message.contains(reason)

        where:
            [build, reason] << [
                [{ new CliCommand.ModelOverride(Optional.empty(), Optional.of('MY_KEY'), Optional.empty(), Optional.of(new CliCommand.Secret('sk-live-7d3f'))) }, 'not both'],
                [{ new CliCommand.ModelOverride(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(new CliCommand.Secret(' '))) }, 'cannot be blank'],
                [{ new CliCommand.Agent.Instructions(LAMP, new CliCommand.Secret('')) }, 'cannot be blank'],
                [{ new CliCommand.Agent.Instructions(LAMP, new CliCommand.Secret('x' * (64 * 1024 + 1))) }, '64 KiB'],
                [{ new CliCommand.At.HostAccessGrant(new CliCommand.Secret(' ')) }, 'cannot be blank'],
            ]
    }
}
