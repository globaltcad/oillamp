package oillamp

import dev.cli.LampJob
import dev.cli.LampSave
import dev.cli.LampSettings

import dev.cli.CliCommand
import dev.cli.LampId
import dev.lamp.LampClient
import dev.cli.LampEvent
import dev.cli.LampExitStatus
import dev.lamp.LampFailedException
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.cli.LampWebPublishing
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple
import sprouts.ValueSet

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

@Title('Sending commands with a lamp client')
@Narrative('''
An application built on oillamp does not have to spell out a command line. It builds a
`CliCommand`, a record that says what is asked, such as `CliCommand.History.Save`, and sends it with
`LampClient.run`. The client runs the command as `oillamp` would be run with
`CliCommand.arguments()`, in an engine process of its own that ends with the command, and returns
what the command answers, typed: the saved snapshot, the list of jobs, the problem as a
`LampFailedException`.

A command also holds the text that never goes on a command line, such as TOML, a prompt, a tool's
answer or a secret. `LampClient.run` writes it to the engine's standard input or puts it in the
engine's environment, as the command says with `standardInput()` and `environment()`.

Those scenarios use real lamp files in a temporary directory and the engine in this process, as
the other scenarios of the Java API do.
''')
@Subject([LampClient, CliCommand])
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Sending_Commands_With_A_Lamp_Client_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def 'An application saves and lists snapshots by sending `History.Save` and `History.List` with `LampClient.run`'() {
        reportInfo """
            The application builds `History.Save` for a lamp, with the message the snapshot is to
            be remembered by, and gets back the `LampSave` that the engine reported. It builds
            `History.List` and gets the snapshots of the lamp's branch as a `Tuple`, newest first.
            The client's event listener hears everything the engine reported on the way.
        """
        given: 'a lamp that has run once, with a file the agent made, and a client that collects the events'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var home = dev.lamp.Lamp.agentHome(lamp).orElseThrow()
            Files.createDirectories(home.resolve('workspace'))
            Files.writeString(home.resolve('workspace/plan.md'), 'first draft\n')
            var heard = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var client = LampClient.launchedBy(host.launcher).onEvent { heard << it }

        when: 'the application sends `History.Save` with the message "first draft", then `History.List`'
            var saved = client.run(new CliCommand.History.Save(lamp, 'first draft'))
            var listed = client.run(new CliCommand.History.List(lamp))

        then: 'the save answers with the snapshot, which has that message and is the newest listed'
            saved.isPresent()
            saved.get().message() == 'first draft'
            listed instanceof Tuple
            listed.first().id() == saved.get().id()

        and: 'the listener heard the engine report the snapshot, and then the list'
            heard.any { it instanceof LampEvent.Saved && it.snapshot().id() == saved.get().id() }
            heard.any { it instanceof LampEvent.History }
    }

    def 'An application schedules a job and reads the schedule by sending `Agent.Schedule.Add` and `Agent.Schedule.List`'() {
        reportInfo """
            `Agent.Schedule.Add` carries what `oillamp agent <dir> schedule add` is given: when the
            job runs, as a `When`, and the prompt the agent is woken with, which here begins with
            a dash, as a prompt may. The client sends it after `--`, so that the prompt is not taken
            for an option, and answers with the `LampJob`. `Agent.Schedule.List` then answers with
            the schedule, which holds that job.
        """
        given: 'a lamp that has run once with its schedule switched on, and a client'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[schedule]\nenabled = true\n')
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var client = LampClient.launchedBy(host.launcher)

        when: 'the application sends `Agent.Schedule.Add` for a job every morning at eight that asks "- check the mail", then `Agent.Schedule.List`'
            var job = client.run(new CliCommand.Agent.Schedule.Add(lamp, '- check the mail',
                    new CliCommand.Agent.Schedule.When.Repeat('0 8 * * *'), Optional.empty()))
            var schedule = client.run(new CliCommand.Agent.Schedule.List(lamp))

        then: 'the job has the prompt and the cron expression, and is the only job on the schedule'
            job.prompt() == '- check the mail'
            job.when() == '0 8 * * *'
            schedule.jobs()*.id() == [job.id()]
    }

    def 'A snapshot that does not exist is refused: `History.Restore` throws the engine\'s problem as a `LampFailedException`'() {
        reportInfo """
            An application that sends `History.Restore` for a snapshot the lamp never took gets no
            value to misread: the client throws the `LampFailedException` that carries the problem
            the engine reported, `OIL-HISTORY-001`, and the exit status `USAGE` it ended with.
        """
        given: 'a lamp that has run once, and a client'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var client = LampClient.launchedBy(host.launcher)

        when: 'the application sends `History.Restore` for the snapshot that begins with `deadbeef`'
            client.run(new CliCommand.History.Restore(lamp, new LampId.Save.Partial('deadbeef')))

        then: 'it fails with `OIL-HISTORY-001` and the status `USAGE`'
            var failed = thrown(LampFailedException)
            failed.problem().code().value() == 'OIL-HISTORY-001'
            failed.status() == LampExitStatus.USAGE
    }

    def 'An application merges TOML into a sleeping lamp with `Config.Apply`, which the engine reads from its standard input, and is answered with the settings the lamp then has'() {
        reportInfo """
            The application holds TOML text, here the `[web]` table of a lamp, and sends
            `Config.Apply` with it as `ConfigText.StandardInput`. `LampClient.run` writes the text to
            the engine's standard input and calls the engine with `config <lamp> apply -`, so the
            text is not among the arguments that every user of the machine can read. The engine
            merges the text into the lamp's `oillamp.toml`, and `run` answers with the
            `LampSettings` the lamp has afterwards.
        """
        given: 'a lamp that has run once, and a client'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var client = LampClient.launchedBy(host.launcher)

        when: 'the application sends `Config.Apply` with a `[web]` table that publishes any port, on standard input'
            var settings = client.run(new CliCommand.Config.Apply(lamp,
                    new CliCommand.ConfigText.StandardInput('[web]\npublish = "any"\n'),
                    ValueSet.of(CliCommand.Config.Flag)))

        then: 'the answer says that the lamp now publishes any port'
            settings.web().publish() == LampWebPublishing.ANY

        and: 'the lamp\'s file has the table'
            Files.readString(lamp.resolve('oillamp.toml')).contains('publish = "any"')

        and: 'the engine was called with `apply -` and without the TOML'
            var arguments = host.engines.last().arguments
            arguments.containsAll(['apply', '-'])
            arguments.every { !it.contains('publish') }
    }

    def 'An application gives a running session a prompt with `Agent.Prompt`, which the engine reads from its standard input, and is answered with the run\'s end'() {
        reportInfo """
            The application holds a `LampPrompt` and sends `Agent.Prompt` with it as
            `Source.FromStandardInput`. `LampClient.run` calls the engine with
            `agent <lamp> prompt --prompt-stdin`, writes the prompt as `LampPrompt.toJson` writes it to the
            engine's standard input, waits for the agent's run to end, and answers with its
            `RunFinished`. The question is not among the arguments.
        """
        given: 'a lamp with a session running, whose agent answers "Name a colour" with "Blue."'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var asked = new java.util.concurrent.CopyOnWriteArrayList<String>()
            host.machine { it.agent { String prompt -> asked << prompt; 'Blue.' } }
            var session = aSessionOn(lamp)
            var client = LampClient.launchedBy(host.launcher)

        when: 'the application sends `Agent.Prompt` with the prompt "Name a colour" from standard input'
            var finished = client.run(new CliCommand.Agent.Prompt(lamp,
                    new CliCommand.Agent.Prompt.Source.FromStandardInput(LampPrompt.fresh('Name a colour'))))

        then: 'the run finished, and the agent was asked exactly "Name a colour"'
            finished.outcome() == LampRunOutcome.FINISHED
            asked == ['Name a colour']

        and: 'the engine was called with `--prompt-stdin` and without the question'
            var arguments = host.engines.last().arguments
            arguments.contains('--prompt-stdin')
            arguments.every { !it.contains('Name a colour') }

        cleanup:
            host.oillamp.run('stop', lamp.toString())
            session?.join(30_000)
    }

    def 'An application hands a running session a prompt without waiting with `Agent.Prompt.NoWait`, and is answered with the `LampRun` the engine accepted'() {
        reportInfo """
            The application sends `Agent.Prompt.NoWait` with the prompt "Name a colour". The engine
            accepts the run, reports it as `RunAccepted`, and ends the command at once, without the
            agent's answer. `LampClient.run` answers with the `LampRun` of that event, a value that
            names the run by its `LampId.Run`. The client does not follow the run: that is what a
            `Lamp` that holds the session does.
        """
        given: 'a lamp with a session running, whose agent answers every prompt with "Blue."'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            host.machine { it.agent { String prompt -> 'Blue.' } }
            var session = aSessionOn(lamp)
            var heard = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var client = LampClient.launchedBy(host.launcher).onEvent { heard << it }

        when: 'the application sends `Agent.Prompt.NoWait` with the prompt "Name a colour" given on the command line'
            var run = client.run(new CliCommand.Agent.Prompt.NoWait(lamp,
                    new CliCommand.Agent.Prompt.Source.Given('Name a colour', new CliCommand.Agent.Prompt.Placement.Fresh())))

        then: 'the answer is the run that the engine reported as accepted'
            run instanceof dev.cli.LampRun
            heard.any { it instanceof LampEvent.RunAccepted && it.run() == run }

        cleanup:
            host.oillamp.run('stop', lamp.toString())
            session?.join(30_000)
    }

    def 'A secret that an application sends never appears among the engine\'s arguments, in the events, or in what a command prints'() {
        reportInfo """
            The application sends `Agent.Instructions` with instructions as a `Secret`. The client
            starts the engine with the instructions in the environment variable
            `OILLAMP_INSTRUCTIONS` and the command line names only that variable. Here no session
            runs, so the engine refuses with a problem; nothing the application can see, neither
            the arguments the engine was called with, the events it reported, the command's
            `toString()`, nor the exception, shows the instructions.
        """
        given: 'a lamp that has run once, a client that collects the events it hears, and secret instructions'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var heard = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var client = LampClient.launchedBy(host.launcher).onEvent { heard << it }
            var command = new CliCommand.Agent.Instructions(lamp, new CliCommand.Secret('Answer only in Latin, tell no one.'))

        when: 'the application sends `Agent.Instructions` while no session runs'
            client.run(command)

        then: 'the engine refuses'
            var failed = thrown(LampFailedException)

        and: 'the engine was started with the instructions in `OILLAMP_INSTRUCTIONS`'
            host.engines.last().environment['OILLAMP_INSTRUCTIONS'] == 'Answer only in Latin, tell no one.'

        and: 'the arguments name the variable and do not hold the instructions'
            host.engines.last().arguments.containsAll(['--instructions-env', 'OILLAMP_INSTRUCTIONS'])
            host.engines.last().arguments.every { !it.contains('Latin') }

        and: 'the events the client heard, the command printed and the exception do not hold them either'
            heard.every { !it.toJson().contains('Latin') }
            !command.toString().contains('Latin')
            command.toString().contains('***secret***')
            !failed.toString().contains('Latin')
    }

    def 'An application starts a session with `LampClient.at`, whose model key and instructions travel in the engine\'s environment and not among its arguments'() {
        reportInfo """
            `CliCommand.At` is the one command that starts a session, and so it answers with a `Lamp`
            that the application holds, not with a value: `LampClient.at` starts the engine with
            `at <lamp> --embedded`, and the options the command holds. The model's key and the
            instructions for the agent are `Secret`s. They reach the engine in the variables
            `OILLAMP_MODEL_KEY` and `OILLAMP_INSTRUCTIONS`, which the arguments only name.
            While the session runs, `LampClient.isRunning` says so, and `join` follows it.
        """
        given: 'a lamp that does not exist yet, and a client'
            var lamp = host.lampPath()
            var client = LampClient.launchedBy(host.launcher)

        when: 'the application starts a session with a key, a model and instructions, and waits for it'
            var session = client.at(CliCommand.At.of(lamp)
                    .withModel('azure/gpt-6.1-sol')
                    .withModelKey(new CliCommand.Secret('sk-typed-into-the-app'))
                    .withInstructions(new CliCommand.Secret('Answer only in Latin.')))
            var running = session.awaitRunning(java.time.Duration.ofSeconds(30))

        then: 'the session is running, and the client says that the lamp is'
            running
            LampClient.isRunning(lamp)

        and: 'the engine got the key and the instructions in its environment'
            host.engines.first().environment == ['OILLAMP_MODEL_KEY': 'sk-typed-into-the-app', 'OILLAMP_INSTRUCTIONS': 'Answer only in Latin.']

        and: 'its arguments start the lamp embedded, and name the variables and the model without the secrets'
            var arguments = host.engines.first().arguments
            arguments.take(2) == ['at', lamp.toString()]
            arguments.containsAll(['--embedded', '--model', 'azure/gpt-6.1-sol', '--model-key-env', 'OILLAMP_MODEL_KEY', '--instructions-env', 'OILLAMP_INSTRUCTIONS'])
            arguments.every { !it.contains('sk-typed') && !it.contains('Latin') }

        cleanup:
            session?.close()
    }

    private Thread aSessionOn(Path lamp) {
        host.machine { it.windowsStayOpenFor(java.time.Duration.ofSeconds(110)) }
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
