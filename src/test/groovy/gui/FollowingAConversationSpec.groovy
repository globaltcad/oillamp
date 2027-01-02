package gui

import dev.gui.genie.LampApiConversionUtil
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.Handout
import dev.gui.model.Lang
import dev.gui.model.Schedule
import dev.gui.pi.PiEvent
import dev.cli.LampConversation
import dev.cli.LampId
import dev.cli.LampMessage
import dev.cli.LampToolCall
import dev.cli.LampAgentProgress
import dev.cli.LampSubagent
import spock.lang.Specification
import sprouts.Tuple

import java.time.Instant

/**
 *  How a conversation with a genie turns into what the chat shows.
 *
 *  <p>A genie's harness reports what it does as a stream of events: pieces of an answer, tools
 *  started and finished, answers complete. {@link Genie#hear} folds each one into the genie, as a
 *  pure function, so the whole conversation can be followed here without a window or a sandbox.
 */
class FollowingAConversationSpec extends Specification {

    Genie genie = Genie.named('Aladdin').waking().awake()

    def 'Sending a message shows it, empties the draft, and sets the genie to work'() {
        reportInfo """
            The user types, presses return, and sees their message in the chat at once, with the
            genie marked as thinking. What is sent is trimmed; an empty draft sends nothing.
        """
        when:
            var sent = genie.withDraft('  Paint me a sunset  ').send()

        then:
            sent.transcript().entries()*.text() == ['Paint me a sunset']
            sent.transcript().entries().first().kind() == Entry.Kind.YOU
            sent.draft() == ''
            sent.phase() == Genie.Phase.WORKING

        and: 'a blank draft, or a genie that is not awake, sends nothing'
            genie.withDraft('   ').send() == genie.withDraft('   ')
            Genie.named('Asleep').withDraft('hi').send().transcript().isEmpty()
    }

    def 'An answer grows in one entry while it is written, and is replaced by the final text'() {
        reportInfo """
            The pieces of an answer arrive many times a second. They all go into one entry,
            which the chat shows growing. When the answer is complete, the text pi recorded
            replaces the pieces, so what stays in the chat is exactly what the genie said.
        """
        when:
            var heard = genie.withDraft('hi').send()
                    .hear(new PiEvent.Thinking(''))
                    .hear(new PiEvent.Said('Hel'))
                    .hear(new PiEvent.Said('lo'))

        then: 'one answer, still being written'
            heard.transcript().entries().size() == 2
            with(heard.transcript().entries().last()) {
                kind() == Entry.Kind.GENIE
                text() == 'Hello'
                isWriting()
            }

        when:
            var done = heard.hear(new PiEvent.Answered('Hello!', '', 42, '')).hear(new PiEvent.Settled())

        then: 'the final text, done, and the genie waits again'
            done.transcript().entries().last().text() == 'Hello!'
            !done.transcript().entries().last().isWriting()
            done.phase() == Genie.Phase.READY
            done.tokens() == 42
    }

    def 'Each tool the genie uses is shown, with its result filed under it'() {
        reportInfo """
            Between thinking and answering, a genie uses tools. Each shows as its own entry
            saying what it does, which the chat marks as running until the result arrives. The
            result is filed with the call it belongs to by pi's call id, even when several run.
            Thinking that shared no thoughts leaves nothing behind when the genie turns to a
            tool: there is nothing in it to show.
        """
        when:
            var working = genie.withDraft('what is in my outbox?').send()
                    .hear(new PiEvent.Thinking(''))
                    .hear(new PiEvent.ToolStarted('call_1', 'bash', 'ls ~/outbox', 'ls ~/outbox'))
                    .hear(new PiEvent.ToolStarted('call_2', 'read', '~/outbox/notes.md', '~/outbox/notes.md'))
                    .hear(new PiEvent.ToolFinished('call_1', false, 'notes.md'))
                    .hear(new PiEvent.ToolFinished('call_2', true, 'permission denied'))

        then:
            var entries = working.transcript().entries()
            entries*.kind() == [Entry.Kind.YOU, Entry.Kind.TOOL, Entry.Kind.TOOL]
            entries[1].title() == 'bash'
            entries[1].text() == 'ls ~/outbox'
            entries[1].detail() == 'notes.md'
            entries[1].state() == Entry.State.DONE
            entries[2].state() == Entry.State.FAILED
            working.activity() == new Genie.Activity.Using('read')
    }

    def 'While a genie\'s subagents work, its `spawn_agents` entry counts them on its line and lists them as what it prints'() {
        reportInfo """
            A genie can hand parts of a task to subagents with its tool `spawn_agents`, which runs
            them in parallel. oillamp reports each change of them as `SubagentsChanged`, which the
            app hears as `PiEvent.Subagents`. While the call runs, its entry's line says how many
            are done of how many, how many failed, and who runs with which tool, and what it
            prints is one line per subagent, with marks rather than words, so it reads the same
            in every language: ○ waiting, ◐ running, ✓ done, ✗ failed, ■ stopped. Once the call
            is done, it prints the call's result, with each subagent's report, and a late change
            changes nothing.
        """
        given: 'a genie that started `spawn_agents` for "tests", "docs" and "lint"'
            var working = genie.withDraft('check everything').send()
                    .hear(new PiEvent.ToolStarted('call_1', 'spawn_agents', '{"tasks":[…]}', '{"tasks":[…]}'))

        when: 'oillamp reports that "tests" runs `bash`, "docs" runs and "lint" waits'
            var change = new LampAgentProgress.SubagentsChanged(new LampId.ToolCall('call_1'), Tuple.of(LampSubagent,
                    new LampSubagent('tests', LampSubagent.State.RUNNING, 'bash', 1, 100, Optional.empty()),
                    new LampSubagent('docs', LampSubagent.State.RUNNING, '', 0, 0, Optional.empty()),
                    new LampSubagent('lint', LampSubagent.State.WAITING, '', 0, 0, Optional.empty())))
            var event = LampApiConversionUtil.chatEventFor(change, LampApiConversionUtil.NOTHING_SAID).orElseThrow()
            var heard = working.hear(event)

        then: 'the app hears it as `PiEvent.Subagents` for the call'
            event == new PiEvent.Subagents('call_1', Tuple.of(PiEvent.Subagents.Subagent,
                    new PiEvent.Subagents.Subagent('tests', PiEvent.Subagents.State.RUNNING, 'bash', ''),
                    new PiEvent.Subagents.Subagent('docs', PiEvent.Subagents.State.RUNNING, '', ''),
                    new PiEvent.Subagents.Subagent('lint', PiEvent.Subagents.State.WAITING, '', '')))

        and: 'the entry, still running, counts none of three done, and names who runs; what it prints lists all three'
            with(heard.transcript().entries().last()) {
                title() == 'spawn_agents'
                text() == '✓ 0/3 · ◐ tests (bash), docs'
                detail() == '◐ tests · bash\n◐ docs\n○ lint'
                isWriting()
            }

        when: '"tests" is done, "docs" failed, and "lint" was stopped'
            var later = heard.hear(new PiEvent.Subagents('call_1', Tuple.of(PiEvent.Subagents.Subagent,
                    new PiEvent.Subagents.Subagent('tests', PiEvent.Subagents.State.DONE, 'bash', ''),
                    new PiEvent.Subagents.Subagent('docs', PiEvent.Subagents.State.FAILED, 'read', '429 rate limited\ntry later'),
                    new PiEvent.Subagents.Subagent('lint', PiEvent.Subagents.State.STOPPED, '', ''))))

        then: 'the line counts one done and one failed, and the list says why "docs" failed, on its one line'
            later.transcript().entries().last().text() == '✓ 1/3 · ✗ 1'
            later.transcript().entries().last().detail() == '✓ tests\n✗ docs · 429 rate limited try later\n■ lint'

        when: 'the call finishes with its report, and a late change comes after it'
            var done = later
                    .hear(new PiEvent.ToolFinished('call_1', false, '1 of 3 subagents finished; 2 did not.'))
                    .hear(new PiEvent.Subagents('call_1', Tuple.of(PiEvent.Subagents.Subagent,
                            new PiEvent.Subagents.Subagent('tests', PiEvent.Subagents.State.RUNNING, '', ''))))

        then: 'the entry prints the report, keeps its last count, and the late change changed nothing'
            with(done.transcript().entries().last()) {
                text() == '✓ 1/3 · ✗ 1'
                detail() == '1 of 3 subagents finished; 2 did not.'
                state() == Entry.State.DONE
            }
    }

    def 'A tool\'s entry keeps its short summary to show on one line, and all of what it does to show when asked'() {
        reportInfo """
            Let's consider a genie that runs a long `bash` command of two lines. oillamp reports
            the tool with its `summary`, one shortened line, and its `input`, the command as the
            genie wrote it. The chat shows the summary on the tool's row, and all of the command
            when the user asks to read it, so the conversation entry of the tool keeps both: the
            summary as its `text`, and the whole command, line breaks and all, as its `input`.
        """
        given: 'a command of two lines, and the shortened summary oillamp gives it'
            var command = 'find ~/workspace -name "*.java" -print0 |\nxargs -0 grep -n -E "TODO|FIXME" > ~/outbox/todos.txt'
            var summary = 'find ~/workspace -name "*.java" -print0 | ⏎ xargs -0 grep -n -E "TODO|FIXME" > ~/outb…'

        when: 'the genie starts running the command with `bash`'
            var working = genie.withDraft('which TODOs are left?').send()
                    .hear(new PiEvent.ToolStarted('call_1', 'bash', summary, command))

        then: 'the tool\'s entry holds the summary as its `text`, and the whole command as its `input`'
            var tool = working.transcript().entries().last()
            tool.kind() == Entry.Kind.TOOL
            tool.text() == summary
            tool.input() == command
    }

    def 'A genie whose model shares its thoughts can be watched thinking'() {
        reportInfo """
            Some models think before they answer, and share what they think. The thoughts go
            into an entry of their own, which grows as they come and is marked as thinking
            while it lasts; the user can open it and watch. It is done the moment the genie
            starts to answer or to use a tool, and its thoughts stay to be read later.
        """
        when:
            var thinking = genie.withDraft('why is the sky blue?').send()
                    .hear(new PiEvent.Thinking(''))
                    .hear(new PiEvent.Thinking('Rayleigh '))
                    .hear(new PiEvent.Thinking('scattering.'))

        then:
            with(thinking.transcript().entries().last()) {
                kind() == Entry.Kind.THINKING
                text() == 'Rayleigh scattering.'
                isWriting()
            }
            thinking.activity() == new Genie.Activity.Thinking()

        when:
            var answering = thinking.hear(new PiEvent.Said('Because'))

        then:
            answering.transcript().entries()*.kind() == [Entry.Kind.YOU, Entry.Kind.THINKING, Entry.Kind.GENIE]
            !answering.transcript().entries()[1].isWriting()
            answering.transcript().entries()[1].text() == 'Rayleigh scattering.'
    }

    def 'When a model on this computer takes long to begin its answer, the chat says so and for how long the genie has worked'() {
        reportInfo """
            Let's consider Aladdin, whose model runs on this computer's processor. Before it can
            answer "How is it going?", the model reads all of Aladdin's instructions, which can take
            minutes, and until then nothing arrives. A user who only reads "Aladdin is thinking" for
            that long takes him for stuck. So after 15 seconds the chat says that an answer can take
            several minutes to begin, and counts the time. A model that runs elsewhere answers
            within seconds, and nothing is explained.
        """
        given: 'Aladdin, who has been working on the message since 19:48:55'
            var english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)
            var start = Instant.parse('2026-12-27T19:48:55Z')
            var sent = genie.withDraft('How is it going?').send()

        expect: 'at first, he simply thinks'
            sent.waitingOn(start.plusSeconds(5), Optional.of(start), english) == new Genie.Waiting('Aladdin is thinking', '', false)

        and: 'after 80 seconds, the chat explains the wait and says how long it has been'
            sent.waitingOn(start.plusSeconds(80), Optional.of(start), english) == new Genie.Waiting(
                    'Aladdin is thinking. On this computer, an answer can take several minutes to begin', '1:20', false)

        and: 'with a model elsewhere, it does not'
            sent.waitingOn(start.plusSeconds(80), Optional.empty(), english) == new Genie.Waiting('Aladdin is thinking', '', false)
    }

    def 'Once a genie with a model on this computer has begun its answer, the chat no longer explains the wait for it'() {
        reportInfo """
            Let's consider Aladdin, whose model runs on this computer, and who was asked to tidy the
            user's notes. He says what he will do, and then runs one command after another. Between
            two commands, the chat says that he is thinking. By then the answer has begun, so the
            chat must not say that an answer can take several minutes to begin, however long Aladdin
            has worked. The answer has begun with the first piece of whatever comes first: a
            thought, a text or a command. A failed request to the model is not an answer.
        """
        given: 'Aladdin, who has been working on the message since 19:48:55'
            var english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)
            var start = Instant.parse('2026-12-27T19:48:55Z')
            var sent = genie.withDraft('Tidy my notes').send()

        when: 'the model has given Aladdin what this row lists, and three minutes have passed'
            var working = heard.inject(sent) { Genie it, PiEvent event -> it.hear(event) }
            var waiting = working.waitingOn(start.plusSeconds(180), Optional.of(start), english)

        then: 'he still works, and the chat explains the wait only if his answer has not begun'
            working.phase() == Genie.Phase.WORKING
            waiting.what() == says

        where:
            heard                                                                                            || says
            [new PiEvent.Said('I will look at the notes first.')]                                            || 'Aladdin is thinking'
            [new PiEvent.Thinking('The notes are in ~/notes.')]                                              || 'Aladdin is thinking'
            [new PiEvent.ToolStarted('call-1', 'bash', 'ls', 'ls'), new PiEvent.ToolFinished('call-1', false, 'a.md')] || 'Aladdin is thinking'
            [new PiEvent.Answered('', 'Connection error.', 0, ''), new PiEvent.Retrying(1, 3, 'Connection error.')]    || 'Aladdin is thinking. On this computer, an answer can take several minutes to begin'
    }

    def 'While the genie does a scheduled job, the user is told that their message waits for it'() {
        reportInfo """
            A genie does one thing at a time. A message sent while it does a job of its schedule,
            such as one it missed while asleep and catches up on as it wakes, waits until the job
            is done. Until then the chat does not claim the genie thinks: it names the job and how
            long it has run, and the line under the genie's name says it does a scheduled job.
            Once the job is over, the genie works on the message, and thinks.
        """
        given:
            var start = Instant.parse('2026-10-04T19:48:55Z')
            var job = new Schedule.Running('run-7', 'job-3', 'Do something creative\nwith your desktop', start)
            var sent = genie.withDraft('How is it going?').send()

        when:
            var waiting = sent.withSchedule(sent.schedule().withRunning(Optional.of(job)))

        then:
            waiting.waitingOn(start.plusSeconds(72), Optional.empty(), new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == new Genie.Waiting(
                    'Aladdin is doing a scheduled job first: Do something creative', '1:12', true)
            waiting.status(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'doing a scheduled job'

        when:
            var answering = waiting.withSchedule(waiting.schedule().withRunning(Optional.empty()))

        then:
            answering.waitingOn(start.plusSeconds(100), Optional.empty(), new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == new Genie.Waiting('Aladdin is thinking', '', false)
            answering.status(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'thinking'
    }

    def 'A thought that starts in the middle of an answer does not break the answer in two'() {
        reportInfo """
            Some models, Mistral's among them, announce a thought in the middle of their text,
            often with nothing in it. The answer goes on in the same entry regardless, and a
            thought with nothing in it leaves no row behind. Seen with a real genie: its heading
            stood alone as one answer, and the rest followed as another.
        """
        when:
            var answered = genie.withDraft('find big files').send()
                    .hear(new PiEvent.Said('## Finding'))
                    .hear(new PiEvent.Thinking(''))
                    .hear(new PiEvent.Said(' big files'))
                    .hear(new PiEvent.Answered('## Finding big files', '', 10, ''))
                    .hear(new PiEvent.Settled())

        then:
            answered.transcript().entries()*.kind() == [Entry.Kind.YOU, Entry.Kind.GENIE]
            answered.transcript().entries().last().text() == '## Finding big files'
    }

    def 'When the model fails, the chat says why, in the conversation'() {
        reportInfo """
            A refused key or an unreachable service ends the answer with an error. The user reads
            the reason where they are looking, in the chat, and the genie is ready for the next
            message. A retry the harness makes by itself is mentioned, so a slow answer is not a
            mystery. When the failed answer before it said why already, the retry does not say
            it again.
        """
        when:
            var failed = genie.withDraft('hi').send()
                    .hear(new PiEvent.Retrying(1, 3, '529 overloaded'))
                    .hear(new PiEvent.Answered('', '503 unavailable', 0, ''))
                    .hear(new PiEvent.Retrying(2, 3, '503 unavailable'))
                    .hear(new PiEvent.Answered('', '401 there is no model key', 0, ''))
                    .hear(new PiEvent.Settled())

        then:
            var entries = failed.transcript().entries()
            entries[1].isFailed()
            entries[1].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The model service had trouble of its own (529): overloaded. Trying again, 1 of 3.'
            entries[2].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The model service had trouble of its own (503): unavailable.'
            !entries[3].isFailed()
            entries[3].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Trying again, 2 of 3.'
            entries.last().isFailed()
            entries.last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The model service refused the key (401): there is no model key.'
            failed.phase() == Genie.Phase.READY
    }

    def 'A model that fails for the same reason at every retry is reported once, with one line that counts the retries'() {
        reportInfo """
            pi asks a model that failed again, up to three times, and each time reports the failure
            and the next retry. When Ollama has ended, every failure is the same: nothing answers at
            its address. The chat says so once, and below it, one line counts the retries. When the
            last retry failed too, that line goes, so that the chat ends with what went wrong.
        """
        given: 'the failure of a request while Ollama does not run'
            var lang = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)
            var unreachable = new PiEvent.Answered('', '502 oillamp: cannot reach the model service at 127.0.0.1 — Connection refused', 0, '')

        when: 'the first request, and the first two retries, fail with it'
            var retrying = genie.withDraft('hi').send()
                    .hear(unreachable).hear(new PiEvent.Retrying(1, 3, 'Connection refused'))
                    .hear(unreachable).hear(new PiEvent.Retrying(2, 3, 'Connection refused'))
                    .hear(unreachable).hear(new PiEvent.Retrying(3, 3, 'Connection refused'))

        then: 'the chat shows the question, the failure, and the last retry'
            var entries = retrying.transcript().entries()
            entries.size() == 3
            entries[1].isFailed()
            entries[2].words(lang) == 'Trying again, 3 of 3.'

        when: 'the last retry fails too, and the genie is done'
            var ended = retrying.hear(unreachable).hear(new PiEvent.Settled())

        then: 'the failure is the last thing the chat says'
            ended.transcript().entries().size() == 2
            ended.transcript().entries().last().isFailed()
    }

    def 'An error from the model is said in plain words'() {
        reportInfo """
            pi passes on what it got: oillamp's answer when it could not reach the model service,
            the word of the library pi uses for a connection that broke, or the service's status
            and its message in JSON. The chat says what happened in words, keeps the service's
            own message, and says who could not do what. These errors are real ones from a
            genie's conversations.
        """
        when:
            var failed = genie.withDraft('hi').send().hear(new PiEvent.Answered('', error, 0, ''))

        then:
            failed.transcript().entries().last().isFailed()
            failed.transcript().entries().last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).startsWith(said)

        where:
            error                                                                                  | said
            '502 oillamp: cannot reach the model service at api.eu.edenai.run — Connect timed out\n' |
                    'oillamp could not reach the model service at api.eu.edenai.run (Connect timed out), so the genie got no answer.'
            'Connection error.'                                                                    |
                    'The connection to the model service broke off before an answer came'
            '451: {"message":"Model x is not available on the EU endpoint.","type":"request_forbidden"}' |
                    'The model service refused the request (451): Model x is not available on the EU endpoint.'
            '429 {"error":{"message":"Rate limit \\"tier 1\\" reached"}}'                             |
                    'The model service takes no more requests for now, or the key\'s credit ran out (429): Rate limit "tier 1" reached'
            '401 oillamp: there is no model key for this session.'                                 |
                    'oillamp: there is no model key for this session.'
            'something odd'                                                                        |
                    'The model could not answer: something odd'
    }

    def 'A genie that was stopped is no problem'() {
        reportInfo """
            When the user stops the genie, the model's answer ends with an error too: pi says the
            request was aborted, with or without a full stop, and oillamp says "the answer was
            stopped" when pi said nothing. The user did that themselves, so the chat says so in
            grey, as a notice, not as a problem in red beside a dizzy genie.
        """
        when: 'the genie stops after the first half of its answer, with the error in the row below'
            var stopped = genie.withDraft('hi').send()
                    .hear(new PiEvent.Said('Half'))
                    .hear(new PiEvent.Answered('Half', error, 0, ''))

        then: 'the chat keeps the half answer, and says in a notice that the genie stopped'
            stopped.transcript().entries()*.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ['hi', 'Half', 'Stopped before the answer was done.']
            !stopped.transcript().entries().last().isFailed()

        where:
            error << ['Request was aborted', 'Request was aborted.', 'The answer was stopped']
    }

    def 'An answer the genie used tools after said what it was doing'() {
        reportInfo """
            Between tool calls, a genie often says what it is about to do. Such an answer is
            marked, so the genie beside it in the chat keeps working there, while the answer it
            ends with stays an answer.
        """
        when:
            var worked = genie.withDraft('tidy up').send()
                    .hear(new PiEvent.Said('Let me look.'))
                    .hear(new PiEvent.Answered('Let me look.', '', 0, ''))
                    .hear(new PiEvent.ToolStarted('c1', 'bash', 'ls', 'ls'))
                    .hear(new PiEvent.ToolFinished('c1', false, 'notes.md'))
                    .hear(new PiEvent.ToolStarted('c2', 'bash', 'rm -r tmp', 'rm -r tmp'))
                    .hear(new PiEvent.ToolFinished('c2', false, ''))
                    .hear(new PiEvent.Said('Done.'))
                    .hear(new PiEvent.Answered('Done.', '', 0, ''))
                    .hear(new PiEvent.Settled())

        then:
            var answers = worked.transcript().entries().findAll { it.kind() == Entry.Kind.GENIE }
            answers*.text() == ['Let me look.', 'Done.']
            answers*.beforeTools() == [true, false]
    }

    def 'A conversation opened again shows what the genie did then'() {
        reportInfo """
            A job's conversation is shown from pi's session file. Its answers say whether tools
            were used after them, and whether the model failed, so the chat shows the same as
            while the genie worked: what it said before using tools as such, and a failure as a
            problem in plain words rather than as something the genie said. A failed answer keeps
            what the genie said before it failed apart from the error, and the chat shows both.
        """
        given:
            var at = Instant.parse('2026-10-05T20:09:48Z')
            var said = { String id, String parent, String text, String failure, LampToolCall... calls ->
                new LampConversation.Entry(new LampMessage.FromAgent(new LampId.Message(id), text, '', Tuple.of(LampToolCall, calls),
                        Optional.empty(), Optional.ofNullable(failure)), Optional.of(new LampId.Message(parent)), at, Optional.empty())
            }
            var conversation = new LampConversation(new LampId.Conversation.Full('c'), 'run-44 (job-3)', 'x.jsonl', at, at, Optional.empty(),
                    Tuple.of(LampConversation.Entry,
                    new LampConversation.Entry(new LampMessage.ToAgent(new LampId.Message('q1'), 'Make something'),
                            Optional.empty(), at, Optional.empty()),
                    said('a1', 'q1', "I'll make a game.", null,
                            new LampToolCall(new LampId.ToolCall('t1'), 'write', '{"path":"game.html"}')),
                    new LampConversation.Entry(new LampMessage.ToolResult(new LampId.Message('o1'), new LampId.ToolCall('t1'), 'Wrote it', false),
                            Optional.of(new LampId.Message('a1')), at, Optional.empty()),
                    said('a2', 'o1', '', '502 oillamp: cannot reach the model service at api.eu.edenai.run — Connect timed out\n'),
                    said('a3', 'a2', '', 'Connection error.'),
                    said('a4', 'a3', 'It is half done.', 'Request was aborted')))

        when:
            var opened = genie.hear(LampApiConversionUtil.history(conversation, 'a4'))

        then:
            var entries = opened.transcript().entries()
            entries*.kind() == [Entry.Kind.YOU, Entry.Kind.GENIE, Entry.Kind.NOTICE, Entry.Kind.NOTICE,
                                Entry.Kind.GENIE, Entry.Kind.NOTICE]
            entries*.beforeTools() == [false, true, false, false, false, false]
            entries*.isFailed() == [false, false, true, true, false, false]
            entries[2].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).startsWith('oillamp could not reach the model service at api.eu.edenai.run')
            entries[3].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).startsWith('The connection to the model service broke off')
            entries[4].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'It is half done.'
            entries[5].words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Stopped before the answer was done.'
    }

    def 'A genie that wakes again shows the conversation its harness kept'() {
        reportInfo """
            The conversation is kept by pi, in the genie's home in the sandbox. When the genie
            wakes, the chat asks for it and shows it, replacing whatever it showed before. The
            user's questions carry pi's ids, so each can be asked differently later, and the
            genie learns which entry it continues from.
        """
        when:
            var restored = genie.hear(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    new PiEvent.History.Line(true, 'hello', 'q1', false, false, ''),
                    new PiEvent.History.Line(false, 'hi there', 'a1', false, false, '')), 'a1'))

        then:
            restored.transcript().entries()*.kind() == [Entry.Kind.YOU, Entry.Kind.GENIE]
            restored.transcript().entries()*.text() == ['hello', 'hi there']
            restored.transcript().entries()*.ref() == ['q1', 'a1']
            restored.conversations().here().leaf() == 'a1'
    }

    def 'After an answer the chat learns the ids of the questions, and keeps all it shows'() {
        reportInfo """
            A question the user just sent has no id of pi's yet, so it cannot be asked
            differently. After every answer the chat asks pi for the conversation again. When pi
            has the same questions the chat shows, the chat learns the ids. Either way it keeps
            its rows, with the tools the genie used and the files it handed over, which pi's
            conversation leaves out.
        """
        given:
            var answered = genie.withDraft('draw me a map').send()
                    .hear(new PiEvent.ToolStarted('c1', 'bash', 'draw-map', 'draw-map'))
                    .hear(new PiEvent.Answered('Here it is.', '', 10, ''))
                    .hear(new PiEvent.Settled())

        when:
            var learned = answered.learn(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    new PiEvent.History.Line(true, 'draw me a map', 'q1', false, false, ''),
                    new PiEvent.History.Line(false, 'Here it is.', 'a1', false, false, '')), 'a1'))

        then:
            learned.transcript().entries()*.kind() == [Entry.Kind.YOU, Entry.Kind.TOOL, Entry.Kind.GENIE]
            learned.transcript().entries().first().ref() == 'q1'
            learned.canAskInstead(learned.transcript().entries().first())

        and: 'questions pi has differently, as when it expanded a template, leave the chat as it is'
            answered.learn(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    new PiEvent.History.Line(true, 'Draw a map of: ...', 'q1', false, false, '')), 'a1')).transcript() == answered.transcript()
    }

    def 'Asking a question differently leaves out what followed it, and the genie works on the new one'() {
        reportInfo """
            As in other chat apps, the user may change a question they asked earlier. pi keeps
            the old question, and what followed it, as a branch of its own, which the tree of
            conversations shows. The chat shows the branch the genie is on: everything up to the
            old question, and then the new one.
        """
        given:
            var talked = genie.hear(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    new PiEvent.History.Line(true, 'Plan a trip', 'q1', false, false, ''),
                    new PiEvent.History.Line(false, 'Where to?', 'a1', false, false, ''),
                    new PiEvent.History.Line(true, 'By train', 'q2', false, false, ''),
                    new PiEvent.History.Line(false, 'Nice.', 'a2', false, false, '')), 'a2'))

        when:
            var changed = talked.askInstead('q2', '  By bike  ')

        then:
            changed.transcript().entries()*.text() == ['Plan a trip', 'Where to?', 'By bike']
            changed.phase() == Genie.Phase.WORKING

        and: 'only while the genie waits, and only for a question pi has an id for'
            !changed.canAskInstead(changed.transcript().entries().first())
            !talked.canAskInstead(talked.transcript().entries()[1])
    }

    def 'Switching conversation versions reuses the entries above the edited message'() {
        reportInfo """
            The user edited their second message and switches from the "By train" version to
            the "By bike" version. The three entries above it, including the tool row, are the
            same entries with the same ids, so SwingTree does not rebuild their rows and they
            do not move on screen. "By bike" and its reply are new entries. A conversation that
            shares no user message with the chat is built anew from the first entry.
        """
        given:
            var line = { boolean fromUser, String text, String id -> new PiEvent.History.Line(fromUser, text, id, false, false, '') }
            var talked = genie.withDraft('Plan a trip').send()
                    .hear(new PiEvent.ToolStarted('c1', 'bash', 'look up trains', 'look up trains'))
                    .hear(new PiEvent.Answered('Where to?', '', 10, ''))
                    .hear(new PiEvent.Settled())
                    .learn(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                            line(true, 'Plan a trip', 'q1'), line(false, 'Where to?', 'a1')), 'a1'))
                    .withDraft('By train').send()
                    .hear(new PiEvent.Answered('Nice.', '', 10, ''))
                    .hear(new PiEvent.Settled())
                    .learn(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                            line(true, 'Plan a trip', 'q1'), line(false, 'Where to?', 'a1'),
                            line(true, 'By train', 'q2'), line(false, 'Nice.', 'a2')), 'a2'))
            var before = talked.transcript().entries()

        when:
            var switched = talked.hear(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    line(true, 'Plan a trip', 'q1'), line(false, 'Where to?', 'a1'),
                    line(true, 'By bike', 'q2b'), line(false, 'Hilly.', 'a2b')), 'a2b'))

        then:
            var after = switched.transcript().entries()
            after*.text() == ['Plan a trip', 'look up trains', 'Where to?', 'By bike', 'Hilly.']
            after.toList().subList(0, 3)*.id() == before.toList().subList(0, 3)*.id()
            after[3].ref() == 'q2b'

        and: 'a conversation that shares nothing is shown anew'
            switched.hear(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    line(true, 'Hello', 'x1')), 'x1')).transcript().entries()*.text() == ['Hello']
    }

    def 'A question pi could not take leaves the genie waiting, and says why'() {
        reportInfo """
            pi may refuse a question: a plain one it cannot accept, or one asked differently
            that it could not send on to the model, such as when there is no key. Nothing more
            comes from pi then, so the genie would look busy for good. It waits for the user
            again instead, and the chat says why.
        """
        given:
            var working = genie.withDraft('hi').send()

        when:
            var refused = working.hear(new PiEvent.Refused('send_user_message', 'No API key found for the selected model.'))

        then:
            refused.phase() == Genie.Phase.READY
            refused.transcript().entries().last().isFailed()
            refused.transcript().entries().last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).contains('No API key found')
    }

    def 'A new file in the outbox is announced once, and the files already there when it woke are not'() {
        reportInfo """
            A genie hands the user a file by putting it in ~/outbox. The app looks there after
            every answer. A file that was not there before is announced in the chat, so the user
            notices it; the list of files is kept for the user to save any of them. Files that
            were already there when the genie woke were announced before and are not again.
        """
        given:
            var awake = genie.withHandouts(Tuple.of(Handout, new Handout('old.txt', 12)))

        when:
            var told = awake.outbox(Tuple.of(Handout, new Handout('old.txt', 12), new Handout('sunset.png', 204_800)))
                            .outbox(Tuple.of(Handout, new Handout('old.txt', 12), new Handout('sunset.png', 204_800)))

        then:
            told.transcript().entries().size() == 1
            with(told.transcript().entries().first()) {
                kind() == Entry.Kind.FILE
                title() == 'sunset.png'
                words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'handed you a file, 200.0 KB'
            }
            told.handouts().size() == 2
    }

    def 'When the genie goes to sleep, nothing is left half written'() {
        reportInfo """
            The user may put a genie to sleep while it answers, or its sandbox may fail. The
            answer then stays as far as it got, and nothing in the chat is shown as still
            running. A failure is said in the chat as well as in the genie's status.
        """
        given:
            var interrupted = genie.withDraft('hi').send().hear(new PiEvent.Said('Once upon'))
                    .hear(new PiEvent.ToolStarted('c', 'bash', 'sleep 100', 'sleep 100'))

        expect:
            interrupted.asleep().transcript().entries().every { !it.isWriting() }
            with(interrupted.broken(new Genie.Broke.Failed('the sandbox stopped'))) {
                phase() == Genie.Phase.BROKEN
                activity() == new Genie.Activity.Broken(new Genie.Broke.Failed('the sandbox stopped'))
                transcript().entries().last().isFailed()
            }
    }

    def 'While a genie falls asleep, its status says how the lamp goes out, whatever its run still reports'() {
        reportInfo """
            Let's consider a genie put to sleep in the middle of an answer. Putting its lamp out
            takes a while: oillamp stops the run and saves it, stops the sandbox, and may save
            the genie's home. Meanwhile the genie is falling asleep, neither awake nor asleep,
            and its status says what the lamp reports, in oillamp's words. The last pieces its
            run sends still land in the chat, but they neither wake it again nor take over its
            status: no one should read "thinking" about a genie that is going to sleep.
        """
        given: 'a genie answering a question'
            var working = genie.withDraft('hi').send().hear(new PiEvent.Said('Once upon'))

        when: 'the user puts it to sleep'
            var falling = working.fallingAsleep()

        then: 'it is falling asleep, between awake and asleep, and its desktop is gone'
            falling.phase() == Genie.Phase.FALLING_ASLEEP
            falling.phase().isBetween()
            !falling.phase().isAwake()
            !falling.desktopShown()
            falling.status(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'putting out the lamp'

        when: 'oillamp reports how the session ends, and the run sends its last words'
            var stopping = falling.lampSays(new Genie.Activity.LampSays('stopping the sandbox'))
                    .hear(new PiEvent.Thinking('hmm')).hear(new PiEvent.Settled())

        then: 'the status follows oillamp, and the genie stays falling asleep'
            stopping.phase() == Genie.Phase.FALLING_ASLEEP
            stopping.status(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'stopping the sandbox'

        and: 'once the lamp is out, it is asleep'
            stopping.asleep().phase() == Genie.Phase.ASLEEP
    }
}
