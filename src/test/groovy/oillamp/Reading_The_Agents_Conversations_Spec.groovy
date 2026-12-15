package oillamp

import dev.cli.LampToolCall

import dev.lamp.LampClient
import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.cli.LampId
import dev.cli.LampMessage
import dev.oillamp.OilLamp
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

@Title('Reading the agent\'s conversations')
@Narrative('''
pi, the agent in the sandbox, keeps every conversation in a file of its own in the agent's home:
one JSON object per line, each entry naming the one before it. `Lamp.conversations` reads the
messages among those entries, each under the message before it. That makes a conversation a tree of
messages, which forks wherever someone sent something else instead of an earlier message. A program built
on oillamp shows these conversations with `Lamp.conversations`, and moves around in them, without
starting pi, and whether or not the lamp is running. On the command line, `oillamp agent <dir> conversations`
does the same.

The files here are written the way pi writes them, into the agent's home of a real lamp.
''')
@Subject([OilLamp, Lamp, LampClient])
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class Reading_The_Agents_Conversations_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    Path lamp

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
        lamp = host.lampPath()
        assert host.oillamp.run('at', lamp.toString()).succeeded()
    }

    def '`Lamp.conversations` reads the agent\'s conversations as values, the most recent first'() {
        reportInfo """
            A program built on oillamp that shows a lamp's conversations, such as a chat app, needs
            them as values it can list and draw, not as pi's files. `Lamp.conversations` reads them
            straight from the agent's home, so they are there while no session runs too, and the
            list is quick enough to read again whenever something may have changed. Oillamp names
            the conversation of a scheduled job's run after the run and the job, and the
            conversation says which job it was. Each conversation's `line()` is the path of
            messages from its start to where it stands now.
        """
        given: 'two conversations: one someone had, and a newer one of `run-3`, a run of `job-1`'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'How big is the repository?'
                answer 'a1', 'q1', 'About 12,000 lines.'
            }
            conversation('01a0ed10-aaaa-7234-914c-b970a862c13e', '2026-09-29T10:00:00Z') {
                name 'run-3 (job-1)'
                question 'q1', 'Check the build'
                answer 'a1', 'q1', 'It is green.'
            }

        when: '`Lamp.conversations` is called'
            var found = Lamp.conversations(lamp)

        then: 'the most recent comes first, named as it was named, or by its first question'
            found*.title() == ['run-3 (job-1)', 'How big is the repository?']
            found*.id()*.value() == ['01a0ed10-aaaa-7234-914c-b970a862c13e', '01a0ec69-de1c-7234-914c-b970a862c13e']

        and: 'each holds its line: the messages from its start to where it stands, the message to the agent and the agent\'s answer'
            var first = found[1]
            first.line()*.message()*.getClass() == [LampMessage.ToAgent, LampMessage.FromAgent]
            first.line()*.message()*.text() == ['How big is the repository?', 'About 12,000 lines.']
            first.started() == Instant.parse('2026-09-28T10:00:00Z')

        and: 'the one of the job\'s run names the job, so that a program can show it apart'
            found*.job() == [Optional.of(new LampId.Job('job-1')), Optional.empty()]

        and: '`Lamp.conversation` finds one by its whole id, a `Full` one, and none by only the start of it given as whole'
            Lamp.conversation(lamp, new LampId.Conversation.Full('01a0ec69-de1c-7234-914c-b970a862c13e')).map { it.title() } == Optional.of('How big is the repository?')
            Lamp.conversation(lamp, new LampId.Conversation.Full('01a0ec69-de1c')).isEmpty()

        and: 'it finds one by the start of its id given as a `Partial` one, as people type it, when no other id starts so'
            Lamp.conversation(lamp, new LampId.Conversation.Partial('01a0ec69')).map { it.title() } == Optional.of('How big is the repository?')
            Lamp.conversation(lamp, new LampId.Conversation.Partial('01a0')).isEmpty()
    }

    def 'A conversation that forks keeps both branches, and stands where it was written last'() {
        reportInfo """
            Sending something else instead of an earlier message does not throw the first answer
            away: pi starts a second branch from the same point, and the conversation forks there.
            The conversation stands at the message written last, its leaf, which is where the next
            message goes unless it says otherwise; its `line()` is the path from the first message
            to that one. Every other branch can still be read with `lineTo`. pi's entries that are
            not messages, such as the model the conversation started with, are not part of it.
        """
        given: 'a conversation that forks after "Blue.": "Name a fruit", then, instead, "Name an animal"'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Name a colour'
                answer 'a1', 'q1', 'Blue.'
                question 'q2', 'Name a fruit', 'a1'
                answer 'a2', 'q2', 'An apple.'
                question 'q2b', 'Name an animal', 'a1'
                answer 'a2b', 'q2b', 'A fox.'
            }

        when: '`Lamp.conversations` reads it'
            var found = Lamp.conversations(lamp).first()

        then: 'it stands on the branch written last'
            found.leaf() == Optional.of(new LampId.Message('a2b'))
            found.line()*.id()*.value() == ['q1', 'a1', 'q2b', 'a2b']

        and: 'it forks after the first answer'
            found.children(new LampId.Message('a1'))*.id()*.value() == ['q2', 'q2b']

        and: 'the other branch is still there to walk to'
            found.lineTo(new LampId.Message('a2'))*.message()*.text() == ['Name a colour', 'Blue.', 'Name a fruit', 'An apple.']
    }

    def 'An answer carries what the agent thought, the tools it called, and whether it failed or was stopped'() {
        reportInfo """
            A chat shows more than words: what the model thought before it answered, each tool it
            ran, with one line that says what the call did, the tool's result, and answers that
            failed, with the reason the model service gave as their `failure`, apart from their text.
            An answer that the person stopped half way keeps the text written until then, and has a
            `failure` too, so that a chat does not show it as complete.
        """
        given: 'an answer that thinks and runs `ls`, the tool\'s failed output, an answer the model service refused, and an answer stopped half way'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'List the files'
                entry id: 'a1', parentId: 'q1', message: [role: 'assistant', stopReason: 'toolUse', content: [
                        [type: 'thinking', thinking: 'I will use ls.'],
                        [type: 'toolCall', id: 'call-1', name: 'bash', arguments: [command: 'ls -la\n~/workspace']]]]
                entry id: 't1', parentId: 'a1', message: [role: 'toolResult', toolCallId: 'call-1', toolName: 'bash',
                        content: [[type: 'text', text: 'ls: cannot access']], isError: true]
                entry id: 'a2', parentId: 't1', message: [role: 'assistant', stopReason: 'error',
                        errorMessage: '403: model not allowed', content: []]
                question 'q2', 'Try another model', 'a2'
                entry id: 'a3', parentId: 'q2', message: [role: 'assistant', stopReason: 'aborted',
                        content: [[type: 'text', text: 'Here are the']]]
            }

        when: '`Lamp.conversations` reads the conversation\'s line'
            var line = Lamp.conversations(lamp).first().line()

        then: 'the answer carries its thinking, and its call of bash, summed up on one line'
            var call = line.find { it.id() == new LampId.Message('a1') }.message()
            call.reasoning() == 'I will use ls.'
            call.toolCalls()*.name() == ['bash']
            call.toolCalls().first().summary() == 'ls -la ⏎ ~/workspace'

        and: 'the tool\'s result answers that call, and failed'
            var result = line.find { it.id() == new LampId.Message('t1') }.message()
            result instanceof LampMessage.ToolResult
            result.toolCallId() == new LampId.ToolCall('call-1')
            result.failed()

        and: 'the refused answer failed, with the service\'s reason as its failure and no text'
            var failed = line.find { it.id() == new LampId.Message('a2') }.message()
            failed.failure() == Optional.of('403: model not allowed')
            failed.text() == ''

        and: 'the stopped answer keeps the text written until then, and has a failure'
            var stopped = line.find { it.id() == new LampId.Message('a3') }.message()
            stopped.text() == 'Here are the'
            stopped.failure().isPresent()
    }

    def 'A tool call in a conversation carries its command whole as its `input`, and shortened as its `summary`'() {
        reportInfo """
            Let's consider a chat app that shows a conversation the agent had earlier, with each
            tool it ran, and a user who wants to read a long `bash` command in it. The answer's
            `LampToolCall`, read with `Lamp.conversations`, carries the command as the agent wrote
            it, line breaks and all, as its `input`. Its `summary` is worked out from the
            input: one line, the line breaks shown as " ⏎ ", of at most 160 characters, cut
            short with "…".
        """
        given: 'an answer that runs a `bash` command of two lines, 209 characters in all'
            var first = 'find ~/workspace -name "*.java" -not -path "*/build/*" -print0 | xargs -0 grep -n -E "TODO|FIXME"'
            var second = 'sort -t: -k1,1 -k2,2n | uniq -c | sort -rn | head -n 40 > ~/outbox/open-todos.txt && echo "the list is ready"'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13f', '2026-09-28T10:00:00Z') {
                question 'q1', 'Which TODOs are left?'
                entry id: 'a1', parentId: 'q1', message: [role: 'assistant', stopReason: 'toolUse', content: [
                        [type: 'toolCall', id: 'call-1', name: 'bash', arguments: [command: first + ' |\n' + second]]]]
            }

        when: '`Lamp.conversations` reads the conversation\'s line'
            var line = Lamp.conversations(lamp).first().line()

        then: 'the `input` of the call is the whole command, on its two lines'
            (first + ' |\n' + second).length() == 209
            var call = line.find { it.id() == new LampId.Message('a1') }.message().toolCalls().first()
            call.input() == first + ' |\n' + second

        and: 'its `summary` is the command on one line, cut short after 159 characters'
            call.summary() == (first + ' | ⏎ ' + second).substring(0, 159) + '…'
    }

    def 'A tool call whose arguments look like a picture is read with its arguments as the agent wrote them'() {
        reportInfo """
            pi keeps the pictures of a message in its session file, each as a content block such as
            `{"type":"image","data":"<base64>","mimeType":"image/png"}`. `Lamp.conversations` leaves out that
            data when it reads a message to the agent or a tool's result, because it can be megabytes and no
            `LampMessage` has it. A tool the agent calls may take an argument of the very same shape. That
            argument is part of what the agent said, so the `LampToolCall` has it whole.
        """
        given: 'a message to the agent with a picture, and an answer that gives a picture to the tool `draw`'
            var picture = [type: 'image', data: 'iVBORw0KGgo=', mimeType: 'image/png']
            conversation('01a0ec69-de1c-7234-914c-b970a862c13f', '2026-09-28T10:00:00Z') {
                entry id: 'q1', parentId: 's0', message: [role: 'user', content: [[type: 'text', text: 'Draw this again'], picture]]
                entry id: 'a1', parentId: 'q1', message: [role: 'assistant', stopReason: 'toolUse', content: [
                        [type: 'toolCall', id: 'call-1', name: 'draw', arguments: [source: picture]]]]
            }

        when: '`Lamp.conversations` reads the two messages'
            var messages = Lamp.conversations(lamp).first().line()*.message()

        then: 'the message to the agent has its text, and the call has the whole picture among its arguments'
            messages[0].text() == 'Draw this again'
            new JsonSlurper().parseText(messages[1].toolCalls().first().argumentsJson()) == [source: picture]
    }

    def '`Lamp.conversations` does not follow links or trust files that the agent left among its conversations'() {
        reportInfo """
            The agent writes these files and can write anything there: a link to a file of the
            user's elsewhere, a directory that is a link, lines that are not JSON, a file that is
            not a conversation at all. `Lamp.conversations` follows no link and skips what is not
            a conversation. It still reads the conversations that are real, without their lines
            that are not JSON.
        """
        given: 'a real conversation, with a line of rubbish in it'
            var file = conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Hello'
            }
            Files.writeString(file, Files.readString(file) + 'this is not JSON\n')

        and: 'a link to a conversation outside the agent\'s home, and a directory that is a link'
            var outside = Files.createDirectories(tmp.resolve('outside'))
            var secret = outside.resolve('secret.jsonl')
            Files.writeString(secret, JsonOutput.toJson([type: 'session', id: 'secret-session', timestamp: '2026-09-29T10:00:00Z']) + '\n')
            Files.createSymbolicLink(file.parent.resolve('linked.jsonl'), secret)
            Files.createSymbolicLink(file.parent.parent.resolve('--elsewhere--'), outside)

        and: 'a file with no header'
            Files.writeString(file.parent.resolve('headless.jsonl'), '{"type":"message","id":"x"}\n')

        when: '`Lamp.conversations` is called'
            var found = Lamp.conversations(lamp)

        then: 'it finds only the real conversation, and reads it'
            found*.id()*.value() == ['01a0ec69-de1c-7234-914c-b970a862c13e']
            found.first().line()*.message()*.text().contains('Hello')
    }

    def '`Lamp.conversations` does not read an unchanged file again, and shows a change even when the file\'s size and modification time stay the same'() {
        reportInfo """
            Let's consider a program that asks for the list of conversations every few seconds. Files
            with pictures have many megabytes, so `Lamp.conversations` keeps what it has read of a
            file, and gives the same `LampConversation` again as long as the file has not changed.

            The agent can write into these files with any program, and can give a file its old
            modification time back. Nothing but the file system can set the time at which a file was last
            changed in any way, its change time, so `Lamp.conversations` compares that too.
        """
        given: 'a conversation with the question "Is it red?", whose file was last written more than three seconds ago'
            var file = conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Is it red?'
            }
            Thread.sleep(3_500)

        when: '`Lamp.conversations` is called twice'
            var first = Lamp.conversations(lamp).first()
            var second = Lamp.conversations(lamp).first()

        then: 'both calls return the very same `LampConversation`'
            first.title() == 'Is it red?'
            second.is(first)

        when: 'the agent writes "tan" in place of "red" into the file, and sets the modification time back'
            var modified = Files.getLastModifiedTime(file)
            var size = Files.size(file)
            Files.writeString(file, Files.readString(file).replace('Is it red?', 'Is it tan?'))
            Files.setLastModifiedTime(file, modified)

        then: 'the size and the modification time are as before, and `Lamp.conversations` shows the new text'
            Files.size(file) == size
            Files.getLastModifiedTime(file) == modified
            Lamp.conversations(lamp)*.title() == ['Is it tan?']
    }

    def '`Lamp.conversations` shows each of many changes that follow each other at once and keep the file\'s size'() {
        reportInfo """
            The clock of a file system moves in steps, often of some milliseconds. Two changes
            within one step leave the same times, and when the size stays the same as well, nothing
            tells the two states of the file apart. So `Lamp.conversations` reads a file again each time
            until its last change is a few seconds old.
        """
        given: 'a conversation with the question "Number 1000"'
            var file = conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Number 1000'
            }
            var text = Files.readString(file)

        when: 'the question is changed 300 times, and `Lamp.conversations` is called after each change'
            var numbers = (1001..1300)
            var shown = numbers.collect { number ->
                Files.writeString(file, text.replace('Number 1000', 'Number ' + number))
                Lamp.conversations(lamp).first().title()
            }

        then: 'each call shows the change before it'
            shown == numbers.collect { 'Number ' + it }
    }

    def '`Lamp.conversations` forgets a conversation it has read when the agent puts a link in the place of its file'() {
        reportInfo """
            `Lamp.conversations` keeps what it has read of a file. When the agent replaces the file with
            a link to a file outside its home, the conversation is gone: neither the old text
            nor the file the link leads to is shown.
        """
        given: 'a conversation that `Lamp.conversations` has read, and keeps'
            var file = conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Hello'
            }
            Thread.sleep(3_500)
            assert Lamp.conversations(lamp).first().is(Lamp.conversations(lamp).first())

        when: 'the agent moves the file out of the way, and puts a link to it in its place'
            var moved = Files.move(file, tmp.resolve('moved.jsonl'))
            Files.createSymbolicLink(file, moved)

        then: '`Lamp.conversations` shows no conversation'
            Lamp.conversations(lamp).empty

        when: 'the agent puts the file itself back'
            Files.delete(file)
            Files.move(moved, file)

        then: '`Lamp.conversations` shows the conversation again'
            Lamp.conversations(lamp)*.title() == ['Hello']
    }

    def '`oillamp agent <dir> conversations` lists the conversations, and shows one with the ids that `oillamp agent <dir> prompt` takes'() {
        reportInfo """
            From a terminal, someone lists the agent's conversations with
            `oillamp agent <lamp> conversations`, and looks into one by giving the start of its id. The
            ids next to each question and answer are what `oillamp agent <dir> prompt` takes, with `--after` to
            continue after an answer or `--instead-of` to ask something instead of a question. A
            fork is marked where it happens. A terminal escape sequence in an answer is not
            printed, and an id that matches no conversation is reported as
            `OIL-CONVERSATION-001`.
        """
        given: 'a conversation that forks, whose last answer holds a terminal escape sequence'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') {
                question 'q1', 'Name a colour'
                answer 'a1', 'q1', 'Blue.'
                question 'q2', 'Name a fruit', 'a1'
                answer 'a2', 'q2', 'An apple.'
                question 'q2b', 'Name an animal', 'a1'
                answer 'a2b', 'q2b', 'A fox.\u001B[2J'
            }

        when: '`oillamp agent <dir> conversations` lists the conversations, shows one by the start of its id, and is given an id that matches none'
            var listed = host.oillamp.run('agent', lamp.toString(), 'conversations')
            var shown = host.oillamp.run('agent', lamp.toString(), 'conversations', '01a0ec69-de1c')
            var missing = host.oillamp.run('agent', lamp.toString(), 'conversations', 'ffff')

        then: 'the list shows the conversation\'s id and first question'
            listed.succeeded()
            listed.console().contains('01a0ec69-de1c-7234')
            listed.console().contains('Name a colour')

        and: 'the line it stands on, with its ids and its fork'
            shown.succeeded()
            shown.console().contains('q2b  you:   Name an animal')
            shown.console().contains('a2b  agent: A fox.')
            shown.console().contains('1 other question was asked here instead')
            !shown.console().contains('\u001B[2J')

        and: 'the id that matches none is reported as `OIL-CONVERSATION-001`'
            missing.reported('OIL-CONVERSATION-001')
    }

    def '`Lamp.deleteConversation` deletes a conversation for good'() {
        reportInfo """
            Someone tidying up deletes the conversations they no longer want. A program built on
            oillamp does it with `Lamp.deleteConversation`, given the conversation's id.
            The other conversations stay. An id that matches no conversation throws
            `IOException`.
        """
        given: 'two conversations, "One" and "Two"'
            conversation('01a0ec69-de1c-7234-914c-b970a862c13e', '2026-09-28T10:00:00Z') { question 'q1', 'One' }
            conversation('01a0ed10-aaaa-7234-914c-b970a862c13e', '2026-09-29T10:00:00Z') { question 'q1', 'Two' }

        when: '`deleteConversation` is given the first one\'s id'
            Lamp.deleteConversation(lamp, new LampId.Conversation.Full('01a0ec69-de1c-7234-914c-b970a862c13e'))

        then: 'only "Two" is left'
            Lamp.conversations(lamp)*.title() == ['Two']

        when: '`deleteConversation` is given an id that matches no conversation'
            Lamp.deleteConversation(lamp, new LampId.Conversation.Full('ffffffff'))

        then: 'it throws `IOException`'
            thrown(IOException)
    }

    // ─── writing conversations the way pi does ─────────────────────────────────────────────

    /** Writes a session file, as pi does, and returns it. The first entry is pi's instructions. */
    private Path conversation(String id, String started, @DelegatesTo(PiFile) Closure lines) {
        var directory = Files.createDirectories(Lamp.agentHome(lamp).orElseThrow().resolve('.pi/agent/sessions/--home-agent-workspace--'))
        var file = directory.resolve(started.replace(':', '-') + '_' + id + '.jsonl')
        var pi = new PiFile(Instant.parse(started))
        pi.line([type: 'session', version: 3, id: id, timestamp: started, cwd: '/home/agent/workspace'])
        pi.entry(id: 's0', parentId: null, message: [role: 'system', content: ''])
        lines.delegate = pi
        lines.resolveStrategy = Closure.DELEGATE_FIRST
        lines()
        Files.writeString(file, pi.text.toString())
        file
    }

    static class PiFile {
        final StringBuilder text = new StringBuilder()
        Instant clock
        String last = 's0'

        PiFile(Instant start) { clock = start }

        void line(Map record) { text.append(JsonOutput.toJson(record)).append('\n') }

        void entry(Map fields) {
            clock = clock.plusSeconds(10)
            line([type: 'message', timestamp: clock.toString()] + fields)
            last = fields.id
        }

        void name(String name) {
            clock = clock.plusSeconds(1)
            line([type: 'session_info', id: 'n-' + name.hashCode(), parentId: last, timestamp: clock.toString(), name: name])
        }

        void question(String id, String text, String parent = last) {
            entry(id: id, parentId: parent, message: [role: 'user', content: text])
        }

        void answer(String id, String parent, String text) {
            entry(id: id, parentId: parent, message: [role: 'assistant', stopReason: 'stop',
                                                      content: [[type: 'text', text: text]]])
        }
    }
}
