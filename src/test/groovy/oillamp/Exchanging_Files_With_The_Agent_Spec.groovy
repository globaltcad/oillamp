package oillamp

import dev.cli.CliCommand
import dev.cli.LampAgentProgress
import dev.cli.LampAttachment
import dev.cli.LampEvent
import dev.cli.LampFile
import dev.cli.LampId
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.lamp.Lamp
import dev.lamp.LampFailedException
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Exchanging files with the agent')
@Narrative('''
A person attaches a photo to a question, and the agent answers with a report it wrote. A Java program
that embeds oillamp, such as a chat window, does both through the `Lamp` API:

- `LampPrompt.withAttachments` attaches files of this computer to a message, each as a
  `LampAttachment`: a name, a media type and a path. oillamp copies them into the agent's home when
  it accepts the message. It also takes a file a conversation has already, as a `LampFile`.
- `LampPrompt.acceptingFiles` says that the program can take files from the agent. During that run
  the agent has the tool `send_file`, which puts a copy of a file into the conversation.
- A file in a conversation is a `LampFile`, whichever of the two sent it. A question has its files in
  `LampMessage.ToAgent.files`, and a call of `send_file` has its file in `LampMessage.ToolResult.files`.
- `Lamp.openFile` reads the content of a `LampFile`.

Sending a file into the conversation is not the same as `lamp show`, with which the agent asks the
person to look at its desktop.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent and its program pi.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Exchanging_Files_With_The_Agent_Spec extends Specification {

    @TempDir Path tmp

    def 'The agent is told where an attached file is, now and in the next run, and the conversation keeps what the person wrote'() {
        reportInfo '''
            Let's consider a person who attaches `holiday plan.txt` to the question "When do we leave?".
            The program passes the file to `LampPrompt.withAttachments`, and deletes its own copy as soon
            as `Lamp.prompt` has returned.

            oillamp has copied the file into the agent's home by then, and adds a list of the attached
            files to the message the agent receives: name, media type and path. pi keeps that message,
            so the agent reads the path again in the next run. The person never wrote the list, so
            the conversation that `Lamp.conversations` returns has the question as they wrote it, with
            the file beside it.
        '''
        given: 'a running lamp whose agent notes each question and the earlier messages it is given'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            var earlier = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                questions << prompt
                earlier << agent.priorMessages()*.text()
                'On Friday.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'the file `holiday plan.txt`'
            var plan = Files.writeString(tmp.resolve('holiday plan.txt'), 'Friday, 7:40')

        when: 'the program asks "When do we leave?" with the file attached, and then deletes its copy of the file'
            var run = lamp.prompt(LampPrompt.fresh('When do we leave?').withAttachments(LampAttachment.of(plan)), { })
            Files.delete(plan)
            run.awaitEnd()

        then: 'the agent received the question with the name, the media type and the path of the file'
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.startsWith('When do we leave?')
            question.contains('holiday plan.txt (text/plain): /home/agent/.oillamp/files/')

        and: 'the file is at that path in the agent\'s home'
            var path = (question =~ '/home/agent/(.oillamp/files/.*/holiday plan.txt)')[0][1] as String
            Files.readString(Lamp.agentHome(host.lampPath()).orElseThrow().resolve(path)) == 'Friday, 7:40'

        when: 'the program reads the conversation'
            var conversation = lamp.conversations().first()
            var asked = conversation.entries().first().message() as LampMessage.ToAgent

        then: 'the question has the text the person wrote, and the file'
            asked.text() == 'When do we leave?'
            asked.files()*.name() == ['holiday plan.txt']
            asked.files()*.mediaType() == ['text/plain']

        when: 'the program asks "And who drives?" in the same conversation, without a file'
            earlier.clear()
            lamp.prompt(LampPrompt.in(conversation.id(), 'And who drives?'), { }).awaitEnd()

        then: 'the first question the agent is given again still names the path'
            earlier.poll(5, TimeUnit.SECONDS).first().contains('/home/agent/' + path)

        cleanup:
            lamp?.close()
    }

    def 'A picture is also shown to the model when its content is a PNG, JPEG, GIF or WebP picture'() {
        reportInfo '''
            A model that can see needs the picture itself and not only its path. oillamp gives pi the
            attached pictures with the question. It decides by how a file begins, and not by its
            media type: a model service refuses the whole question when a picture is not what it is said to
            be. So the text file that claims to be a PNG picture stays a file the agent is told
            about.
        '''
        given: 'a running lamp whose agent notes the media types of the pictures pi was given, and the question'
            var host = new ScenarioHost(tmp)
            var pictures = new LinkedBlockingQueue<List<String>>()
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                pictures << agent.picturesGiven()
                questions << prompt
                'A heron.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'a PNG picture called `bird.png`, and a text file called `notes.png`'
            var bird = Files.write(tmp.resolve('bird.png'), 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='.decodeBase64())
            var notes = Files.writeString(tmp.resolve('notes.png'), 'seen at the lake')

        when: 'the program sends both files as `image/png`, with no text'
            var end = lamp.prompt(LampPrompt.fresh('', new LampAttachment('bird.png', 'image/png', bird), new LampAttachment('notes.png', 'image/png', notes)), { }).awaitEnd()

        then: 'the run succeeds, pi was given one PNG picture, and the message names both files'
            end.outcome() == LampRunOutcome.FINISHED
            pictures.poll(5, TimeUnit.SECONDS) == ['image/png']
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.contains('/bird.png')
            question.contains('/notes.png')

        cleanup:
            lamp?.close()
    }

    def 'A message whose file cannot be read is refused with `OIL-RUN-003`, and the agent is not asked'() {
        reportInfo '''
            Let's consider a person who attached a file and deleted it before they pressed send. An
            agent that is asked about a file it does not have would give a useless answer. `Lamp.prompt`
            therefore throws a `LampFailedException` that names the file, and no run begins. The
            same holds for a directory.
        '''
        given: 'a running lamp whose agent notes each question'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'Fine.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the program attaches a file that is not there'
            lamp.prompt(LampPrompt.fresh('What does it say?').withAttachments(LampAttachment.of(tmp.resolve('letter.txt'))), { })

        then: '`Lamp.prompt` refuses the message, and names the file'
            var missing = thrown(LampFailedException)
            missing.problem().code().value() == 'OIL-RUN-003'
            missing.problem().toString().contains('letter.txt')

        when: 'the program attaches a directory'
            lamp.prompt(LampPrompt.fresh('What does it say?').withAttachments(LampAttachment.of(Files.createDirectory(tmp.resolve('letters')))), { })

        then: '`Lamp.prompt` refuses this message too, and the agent was asked nothing'
            var directory = thrown(LampFailedException)
            directory.problem().code().value() == 'OIL-RUN-003'
            questions.empty

        cleanup:
            lamp?.close()
    }

    def 'A program can attach content it has in memory, and no file of it stays outside the agent\'s home'() {
        reportInfo '''
            Let's consider a chat server that receives a film of 40 MiB over the network. It gives the bytes to
            `LampAttachment.of` and writes no file itself. The attachment has a copy of them, so that the prompt stays
            as it is, and can be sent again.

            On its way to the session such content is for a moment in a directory of the lamp that only
            the user can read, `.oillamp/handover`. Nothing is left there, whether the lamp accepts the prompt or refuses it.
            What a program left that died in the middle of it is deleted when the next session starts.
        '''
        given: 'a lamp in which a program that died left a file in `.oillamp/handover`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'A nice film.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var handover = host.lampPath().resolve('.oillamp/handover')
            Files.writeString(Files.createDirectories(handover.resolve('prompt-1')).resolve('file-1'), 'left behind')

        when: 'the next session starts'
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        then: 'the file is gone'
            !Files.exists(handover)

        when: 'the program attaches 40 MiB as `film.mp4`, uses its array for something else, and sends the prompt twice'
            var bytes = new byte[40 * 1024 * 1024]
            new Random(1).nextBytes(bytes)
            var original = bytes.clone()
            var film = LampAttachment.of('film.mp4', 'video/mp4', bytes)
            Arrays.fill(bytes, (byte) 0)
            var prompt = LampPrompt.fresh('How is this?', film)
            var ends = [lamp.prompt(prompt, { }).awaitEnd(), lamp.prompt(prompt, { }).awaitEnd()]

        then: 'both conversations have the file, with the bytes it was attached with'
            var files = ends.collect { (lamp.conversation(it.conversation().orElseThrow()).orElseThrow().line().first().message() as LampMessage.ToAgent).files().first() }
            files*.name() == ['film.mp4', 'film.mp4']
            files[0] == files[1]
            lamp.openFile(files[0].id()).orElseThrow().withCloseable { Arrays.equals(it.content().readAllBytes(), original) }

        and: '`.oillamp/handover` is empty'
            Files.list(handover).withCloseable { it.toList() }.isEmpty()

        when: 'it sends the film in a conversation the lamp does not have'
            lamp.prompt(LampPrompt.in(new LampId.Conversation.Full('no-such-conversation'), 'And this?', film), { })

        then: 'the lamp refuses the prompt, and `.oillamp/handover` is empty again'
            thrown(LampFailedException)
            Files.list(handover).withCloseable { it.toList() }.isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'An attachment made from content is a value, and its text does not give the content away'() {
        reportInfo '''
            Programs compare prompts, and write them into logs. Two attachments with the same name, media type
            and bytes are equal, and as text an attachment only says how many bytes it has. A prompt with it
            also survives `LampPrompt.toJson` and `LampPrompt.fromJson`.
        '''
        given: 'two attachments with the text "my diary", and one with "my recipes"'
            var diary = LampAttachment.of('notes.txt', 'text/plain', 'my diary'.bytes)
            var same = LampAttachment.of('notes.txt', 'text/plain', 'my diary'.bytes)
            var other = LampAttachment.of('notes.txt', 'text/plain', 'my recipes'.bytes)

        expect: 'the first two are equal, and differ from the third'
            diary == same
            diary.hashCode() == same.hashCode()
            diary != other

        and: 'the text of the first has the number of bytes, and not the bytes'
            diary.toString().contains('8 bytes')
            !diary.toString().contains('my diary')

        and: 'a prompt with it is the same after it was written as JSON and read again'
            var prompt = LampPrompt.fresh('Read this', diary)
            LampPrompt.fromJson(prompt.toJson()) == prompt
    }

    def 'A person can send an earlier message again with other words and the same files, and the program only passes on the `LampFile`s'() {
        reportInfo '''
            Let's consider a chat window in which a person changes the message "Is it ripe?", which they
            sent with `tomato.txt`. The program may no longer have the file. The message it read with
            `Lamp.conversations` has the `LampFile`, though, and `LampPrompt.insteadOf` takes that in place of a
            `LampAttachment`. The new message then has the same file, with one copy of it in the agent's
            home.

            When the agent has deleted the file meanwhile, `Lamp.prompt` refuses the message with
            `OIL-RUN-003`, as it does for an attachment that is gone.
        '''
        given: 'a running lamp whose agent notes each question'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'Yes.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'a conversation with the message "Is it ripe?" and `tomato.txt`, whose original is gone'
            var original = Files.writeString(tmp.resolve('tomato.txt'), 'red, soft')
            var id = lamp.prompt(LampPrompt.fresh('Is it ripe?', LampAttachment.of(original)), { }).awaitEnd().conversation().orElseThrow()
            Files.delete(original)
            questions.clear()

        when: 'the program sends "Can I eat it?" instead of that message, with the files of that message'
            var first = lamp.conversation(id).orElseThrow().entries().first().message() as LampMessage.ToAgent
            var head = lamp.conversationHead(id, first.id()).orElseThrow()
            lamp.prompt(LampPrompt.insteadOf(head, 'Can I eat it?', first.files() as LampFile[]), { }).awaitEnd()
            var second = lamp.conversation(id).orElseThrow().line().first().message() as LampMessage.ToAgent

        then: 'the agent received the new question with the path of the file, and the new message has the same `LampFile`'
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.startsWith('Can I eat it?')
            question.contains('/home/agent/' + first.files().first().pathInAgentHome())
            second.text() == 'Can I eat it?'
            second.files() == first.files()

        when: 'the agent deletes the file, and the program sends the message once more'
            Files.delete(Lamp.agentHome(host.lampPath()).orElseThrow().resolve(first.files().first().pathInAgentHome()))
            lamp.prompt(LampPrompt.insteadOf(head, 'And now?', first.files() as LampFile[]), { })

        then: '`Lamp.prompt` refuses it, and names the file'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-RUN-003'
            refused.problem().toString().contains('tomato.txt')

        cleanup:
            lamp?.close()
    }

    def 'A program that accepts files receives the file the agent sends, and can read it after the agent has deleted its own'() {
        reportInfo '''
            Let's consider a person who asks for a report. The agent writes `report.csv`, sends it with
            its tool `send_file`, and then deletes the file it wrote. `send_file` made a copy, so the
            file in the conversation is still there.

            The program learns of the file from the `LampAgentProgress.ToolResult` while the run goes
            on, and finds the same `LampFile` in the conversation later. It reads no text of the
            agent's and no path. `Lamp.openFile` gives it the content.
        '''
        given: 'a running lamp whose agent writes `report.csv`, sends it, and deletes it'
            var host = new ScenarioHost(tmp)
            var told = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                var report = Lamp.agentHome(host.lampPath()).orElseThrow().resolve('report.csv')
                Files.writeString(report, 'tomatoes,12')
                told << agent.sendFile('/home/agent/report.csv')
                Files.delete(report)
                'I sent you the report.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the program asks for the report with `LampPrompt.acceptingFiles`, and records the events of the run'
            var events = new CopyOnWriteArrayList<LampEvent>()
            lamp.prompt(LampPrompt.fresh('How many tomatoes do we have?').acceptingFiles(), { LampEvent event -> events << event }).awaitEnd()
            var live = events.findAll { it instanceof LampEvent.RunProgress }*.progress().findAll { it instanceof LampAgentProgress.ToolResult }

        then: 'the event of the tool\'s result has the file, and the agent was told that the file is in the conversation'
            live*.files()*.toList().flatten()*.name() == ['report.csv']
            told.poll(5, TimeUnit.SECONDS).contains('report.csv is in the conversation')

        and: 'the conversation has the same file, in the result of `send_file`'
            LampFile sent = live.first().files().first()
            var results = lamp.conversations().first().entries()*.message().findAll { it instanceof LampMessage.ToolResult }
            results*.files()*.toList().flatten() == [sent]

        and: '`Lamp.openFile` gives the content, for a running lamp and by the directory of the lamp'
            lamp.openFile(sent.id()).orElseThrow().withCloseable { new String(it.content().readAllBytes(), 'UTF-8') } == 'tomatoes,12'
            Lamp.openFile(host.lampPath(), sent.id()).orElseThrow().withCloseable { new String(it.content().readAllBytes(), 'UTF-8') } == 'tomatoes,12'

        cleanup:
            lamp?.close()
    }

    def 'The agent has the tool `send_file` only in a run whose program accepts files'() {
        reportInfo '''
            A program that does not know about files from the agent would show nothing, while the agent
            believed that the person has the file. So the agent has `send_file` only when the message was
            sent with `LampPrompt.acceptingFiles`, and no longer in the run after it.
        '''
        given: 'a running lamp whose agent notes in each run whether it has `send_file`'
            var host = new ScenarioHost(tmp)
            var has = new LinkedBlockingQueue<Boolean>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent -> has << agent.canSendFiles(); 'Done.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the program sends a message, then one with `acceptingFiles`, then one without it again'
            lamp.prompt(LampPrompt.fresh('First'), { }).awaitEnd()
            lamp.prompt(LampPrompt.fresh('Second').acceptingFiles(), { }).awaitEnd()
            lamp.prompt(LampPrompt.fresh('Third'), { }).awaitEnd()

        then: 'the agent had `send_file` in the second run only'
            (1..3).collect { has.poll(5, TimeUnit.SECONDS) } == [false, true, false]

        cleanup:
            lamp?.close()
    }

    def 'When the agent sends a file that is not there, or a directory, the call fails, and the conversation gets no file'() {
        reportInfo '''
            The agent can mistype a path, or try to send a whole directory. `send_file` then fails with a
            sentence the agent can act on, and the run goes on.
        '''
        given: 'a running lamp whose agent sends a file that is not there, and then its directory `photos`'
            var host = new ScenarioHost(tmp)
            var told = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                Files.createDirectories(Lamp.agentHome(host.lampPath()).orElseThrow().resolve('photos'))
                told << agent.sendFile('/home/agent/photo.jpg')
                told << agent.sendFile('/home/agent/photos')
                'I could not send the photos.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the program asks for the photos'
            var end = lamp.prompt(LampPrompt.fresh('Send me the photos').acceptingFiles(), { }).awaitEnd()
            var results = lamp.conversations().first().entries()*.message().findAll { it instanceof LampMessage.ToolResult }

        then: 'the agent was told what is wrong each time'
            told.poll(5, TimeUnit.SECONDS) == 'There is no file /home/agent/photo.jpg.'
            told.poll(5, TimeUnit.SECONDS).startsWith('/home/agent/photos is a directory.')

        and: 'the run succeeded, and the conversation has two failed results without a file'
            end.outcome() == LampRunOutcome.FINISHED
            results*.failed() == [true, true]
            results.every { it.files().empty }

        cleanup:
            lamp?.close()
    }

    @Requires({ Files.isExecutable(Path.of('/usr/bin/python3')) })
    def '`send_file` puts a file into the conversation and reports no `LookAtDesktop`, and `lamp show` does the opposite'() {
        reportInfo '''
            The agent has two ways to bring something to a person. `send_file` puts a copy of a file
            into the conversation. `lamp show "the chart"` asks the person to look at the agent's
            desktop, and the session reports it as a `LookAtDesktop` event. A program opens the desktop
            for that event, so a file that was sent must not cause one, and a desktop the person is
            asked to look at must not leave anything in the conversation.

            The scenario runs the real `lamp` script against the socket the session listens on. The
            guide that oillamp writes for the agent, `AGENTS.md`, explains the difference, also to an agent
            that does not have `send_file` in its run.
        '''
        given: 'a running lamp whose agent sends `chart.svg` in one run, and runs `lamp show "the chart"` in another'
            var host = new ScenarioHost(tmp)
            var script = Path.of('src/main/resources/image/rootfs/usr/local/bin/lamp').toAbsolutePath().toString()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Send me the chart') {
                    Files.writeString(Lamp.agentHome(host.lampPath()).orElseThrow().resolve('chart.svg'), '<svg/>')
                    agent.sendFile('/home/agent/chart.svg')
                } else {
                    var show = new ProcessBuilder('bash', script, 'show', 'the chart').redirectErrorStream(true)
                    show.environment().put('LAMP_DESKTOP_SOCKET', host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/desktop.sock').toString())
                    var shown = show.start()
                    shown.inputStream.readAllBytes()
                    assert shown.waitFor() == 0
                }
                'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var looks = new LinkedBlockingQueue<LampEvent.LookAtDesktop>()
            var lamp = host.client.onEvent { if (it instanceof LampEvent.LookAtDesktop) looks << it }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var filesIn = { LampId.Conversation id -> lamp.conversation(id).orElseThrow().entries()*.message()
                    .findAll { !(it instanceof LampMessage.FromAgent) }*.files()*.toList().flatten()*.name() }

        when: 'the agent sends the file'
            var sending = lamp.prompt(LampPrompt.fresh('Send me the chart').acceptingFiles(), { }).awaitEnd()

        and: 'the agent asks the person to look at its desktop'
            var showing = lamp.prompt(LampPrompt.fresh('Show me the chart').acceptingFiles(), { }).awaitEnd()

        then: 'the conversation of the first run has `chart.svg`, and the conversation of the second run has no file'
            filesIn(sending.conversation().orElseThrow()) == ['chart.svg']
            filesIn(showing.conversation().orElseThrow()) == []

        and: 'the session reported one `LookAtDesktop`, with the words the agent gave `lamp show`'
            looks.poll(5, TimeUnit.SECONDS).what() == 'the chart'
            looks.empty

        and: '`AGENTS.md` says that `lamp show` puts nothing into the conversation, and that `send_file` does'
            var guide = Files.readString(Lamp.agentHome(host.lampPath()).orElseThrow().resolve('AGENTS.md'))
            guide.contains('it puts nothing into the conversation')
            guide.contains('use the tool `send_file`, if you have it')

        cleanup:
            lamp?.close()
    }

    def '`Lamp.openFile` opens no link the agent put in the place of a file, and no file that is in no conversation'() {
        reportInfo '''
            The files of conversations are in the agent's home, `~/.oillamp/files`, where the agent can
            write. An agent that was tricked could replace a file with a symbolic link to a file of
            the user's, such as a private key, and wait until a program opens it on the host. So
            `Lamp.openFile` follows no link, neither in the place of the file nor in the place of a
            directory on the way to it. It also opens only files that a conversation has, and not
            everything the agent puts into the directory.
        '''
        given: 'a lamp with the attached files `a.txt` and `b.txt` in a conversation'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var a = Files.writeString(tmp.resolve('a.txt'), 'first')
            var b = Files.writeString(tmp.resolve('b.txt'), 'second')
            lamp.prompt(LampPrompt.fresh('Keep these').withAttachments(LampAttachment.of(a), LampAttachment.of(b)), { }).awaitEnd()
            var files = (lamp.conversations().first().entries().first().message() as LampMessage.ToAgent).files().toList()
            var home = Lamp.agentHome(host.lampPath()).orElseThrow()

        and: 'a directory of the user\'s outside the agent\'s home, with a secret under both names'
            var secrets = Files.createDirectory(tmp.resolve('secrets'))
            Files.writeString(secrets.resolve('a.txt'), 'secret')
            Files.writeString(secrets.resolve('b.txt'), 'secret')

        expect: 'both files can be opened'
            files.every { lamp.openFile(it.id()).map { it.close(); true }.orElse(false) }

        when: 'the agent replaces `a.txt` with a link to a secret, and the directory of `b.txt` with a link to the secrets'
            var kept = files.collect { home.resolve(it.pathInAgentHome()) }
            Files.delete(kept[0])
            Files.createSymbolicLink(kept[0], secrets.resolve('a.txt'))
            Files.delete(kept[1])
            Files.delete(kept[1].parent)
            Files.createSymbolicLink(kept[1].parent, secrets)

        then: '`Lamp.openFile` opens neither'
            lamp.openFile(files[0].id()).empty
            lamp.openFile(files[1].id()).empty

        when: 'the agent puts a plain file there that no conversation has'
            var stray = LampFile.of('stray.txt', 'text/plain', 'stray'.bytes)
            Files.createDirectories(home.resolve(stray.pathInAgentHome()).parent)
            Files.writeString(home.resolve(stray.pathInAgentHome()), 'stray')

        then: '`Lamp.openFile` does not open it'
            lamp.openFile(stray.id()).empty

        cleanup:
            lamp?.close()
    }

    def 'A file attached to a question that still waits its turn can be opened already'() {
        reportInfo '''
            The agent works on one question at a time, so a second question waits. The program shows the
            waiting question with its file, which no conversation has yet. The events of the waiting
            run name the file, and `lamp.openFile` gives its content from then on.
        '''
        given: 'a running lamp whose agent holds its first answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var working = new CountDownLatch(1)
            var release = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                if (prompt == 'First') { working.countDown(); release.await(30, TimeUnit.SECONDS) }
                'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'the agent works on the question "First"'
            var first = lamp.prompt(LampPrompt.fresh('First'), { })
            assert working.await(10, TimeUnit.SECONDS)

        when: 'the program asks "Second" with the file `list.txt`'
            var queued = new LinkedBlockingQueue<LampEvent.RunQueued>()
            var second = lamp.prompt(LampPrompt.fresh('Second').withAttachments(LampAttachment.of(Files.writeString(tmp.resolve('list.txt'), 'milk'))),
                    { LampEvent event -> if (event instanceof LampEvent.RunQueued) queued << event })
            var file = queued.poll(10, TimeUnit.SECONDS).run().files().first()

        then: 'the `RunQueued` event has the file, and `lamp.openFile` gives its content while the question waits'
            file.name() == 'list.txt'
            lamp.openFile(file.id()).orElseThrow().withCloseable { new String(it.content().readAllBytes(), 'UTF-8') } == 'milk'
            release.count == 1

        cleanup:
            release.countDown()
            first?.awaitEnd()
            second?.awaitEnd()
            lamp?.close()
    }

    def 'Deleting a conversation deletes its files, except one that another conversation has too'() {
        reportInfo '''
            Let's consider a person who attached `map.txt` to a message in two conversations, and
            `tickets.txt` only in the first. The lamp keeps one copy of each, as the same content under the same
            name is the same file. When the person deletes the first conversation, nothing needs
            `tickets.txt` any more, but the second conversation still needs `map.txt`.
        '''
        given: 'a running lamp, and two conversations: one with `map.txt` and `tickets.txt`, one with `map.txt`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var map = LampAttachment.of(Files.writeString(tmp.resolve('map.txt'), 'north'))
            var tickets = LampAttachment.of(Files.writeString(tmp.resolve('tickets.txt'), 'seat 12'))
            var first = lamp.prompt(LampPrompt.fresh('For the trip').withAttachments(map, tickets), { }).awaitEnd().conversation().orElseThrow()
            lamp.prompt(LampPrompt.fresh('Where is north?').withAttachments(map), { }).awaitEnd()
            var files = (lamp.conversation(first).orElseThrow().entries().first().message() as LampMessage.ToAgent).files().toList()
            var home = Lamp.agentHome(host.lampPath()).orElseThrow()
            assert files.every { Files.exists(home.resolve(it.pathInAgentHome())) }

        when: 'the program deletes the first conversation'
            lamp.deleteConversation(first)

        then: '`map.txt` is still there and can be opened, and `tickets.txt` is gone from the agent\'s home'
            files*.name() == ['map.txt', 'tickets.txt']
            lamp.openFile(files[0].id()).orElseThrow().withCloseable { new String(it.content().readAllBytes(), 'UTF-8') } == 'north'
            !Files.exists(home.resolve(files[1].pathInAgentHome()))

        cleanup:
            lamp?.close()
    }
}
