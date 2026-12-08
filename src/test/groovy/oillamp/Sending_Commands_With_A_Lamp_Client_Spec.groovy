package oillamp

import dev.cli.CliCommand
import dev.cli.LampId
import dev.lamp.LampClient
import dev.lamp.LampEvent
import dev.lamp.LampExitStatus
import dev.lamp.LampFailedException
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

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

    def 'A prompt that is to come on the engine\'s standard input is refused before any engine starts'() {
        reportInfo """
            `Agent.Prompt.Source.FromStandardInput` stands for a prompt that a program writes to the
            engine's standard input, which `LampClient.run` has no text to send for yet. It says so
            with an `IllegalArgumentException`, and starts no engine process.
        """
        given: 'a client whose launcher fails the scenario if the engine is started'
            var client = LampClient.launchedBy({ arguments, environment -> throw new AssertionError('an engine was started') })

        when: 'the application sends `Agent.Prompt` from standard input'
            client.run(new CliCommand.Agent.Prompt(host.lampPath(), new CliCommand.Agent.Prompt.Source.FromStandardInput()))

        then: 'the client refuses with an `IllegalArgumentException` that names standard input'
            var refused = thrown(IllegalArgumentException)
            refused.message.contains('standard input')
    }
}
