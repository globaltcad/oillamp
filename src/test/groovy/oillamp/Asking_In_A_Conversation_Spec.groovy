package oillamp

import dev.lamp.LampClient
import dev.cli.CliCommand
import dev.lamp.LampExitStatus
import dev.lamp.Lamp
import dev.lamp.LampMessage
import dev.cli.LampId
import dev.lamp.LampPrompt
import dev.lamp.LampEvent
import dev.lamp.LampRunOutcome
import dev.lamp.LampConversation
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

@Title('Asking in a conversation')
@Narrative('''
A chat is more than a string of questions, each starting afresh. Someone continues a conversation,
goes back to an earlier answer and asks from there, or asks something else instead of an earlier
question. pi, the harness that runs the agent, keeps every conversation as a tree of *entries*,
the questions and the answers, so none of that loses anything: each is a new branch of the tree.
The session opens the conversation, moves to the right entry, and asks.

- `oillamp agent <lamp> prompt <question>` starts a new conversation.
- `--in <conversation>` continues one, after its last answer.
- `--after <answer>` asks from an earlier answer, and `--instead-of <question>` in place of an
  earlier question.
- An application built on oillamp's Java API does the same with `LampPrompt`.

The stand-in pi here keeps its conversations as pi does, in files in the agent's home, and
answers each question in a few words, such as "Blue." to "Name a colour". Each scenario reads the
conversations back with `Lamp.conversation`, as an application would.
''')
@Subject([OilLamp, Lamp])
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Asking_In_A_Conversation_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    Path lamp
    final List<LampEvent> reported = new java.util.concurrent.CopyOnWriteArrayList<>()
    final List<String> prompts = new java.util.concurrent.CopyOnWriteArrayList<>()
    Thread session

    /** An agent that answers each question with one word, so the tree is easy to read. */
    static final Map<String, String> ANSWERS = [
            'Name a colour'  : 'Blue.',
            'Name a fruit'   : 'An apple.',
            'Name an animal' : 'A fox.',
            'Name a tree'    : 'An oak.',
            'Name a river'   : 'The Danube.']

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
        lamp = host.lampPath()
        // With the schedule on, a job's prompt carries the agent's notes and recent runs. A
        // question wrapped in them as well would show in `prompts`.
        host.givenConfig(lamp, 'schema_version = 1\n[schedule]\nenabled = true\n')
        assert host.oillamp.run('at', lamp.toString()).succeeded()
        host.machine { it.agent { String prompt -> prompts << prompt; ANSWERS.find { prompt.contains(it.key) }?.value ?: 'Hm.' } }
        startASession()
    }

    def cleanup() {
        if (session?.alive) {
            host.oillamp.run('stop', lamp.toString())
            session.join(30_000)
        }
    }

    def '`oillamp agent <dir> prompt` without `--in` starts a new conversation, and its run says which'() {
        reportInfo """
            Let's consider `oillamp agent <dir> prompt` given only a question, with no `--in` naming a
            conversation. The session starts a new conversation for it, which takes the question as
            its title. The event that ends the run, `RunFinished`, carries the conversation's id, so
            that an application built on oillamp's Java API can find the conversation with
            `Lamp.conversation` and show it.
        """
        when: '`oillamp agent <lamp> prompt "Name a colour"` is run'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')

        then: 'the run finished, and the conversation its `RunFinished` event names has the question as its title, then the answer'
            colourAsked.succeeded()
            var asked = colourAsked.events().find { it instanceof LampEvent.RunFinished }
            asked.outcome() == LampRunOutcome.FINISHED
            var conversation = Lamp.conversation(lamp, asked.conversation().orElseThrow()).orElseThrow()
            conversation.title() == 'Name a colour'
            questionsAndAnswers(conversation.line()) == ['Name a colour', 'Blue.']
    }

    def '`oillamp agent <dir> prompt --in` adds the question after the conversation\'s last answer, exactly as written'() {
        reportInfo """
            The next question in a chat goes after the last answer. Here `oillamp agent <dir> prompt --in` names
            the conversation by only the first 13 characters of its id. What is asked reaches the
            agent exactly as written, never wrapped in anything, because the chat shows it as the
            asker's message. Only a scheduled job's run gets the agent's notes and recent runs put
            in front of its prompt. This lamp has its schedule on, so the scenario would see them
            if a question were wrapped.
        """
        given: 'a conversation started with "Name a colour"'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')
            assert colourAsked.succeeded()
            var colourRun = colourAsked.events().find { it instanceof LampEvent.RunFinished }
            var first = colourRun.conversation().orElseThrow()

        when: '`oillamp agent <dir> prompt --in <first 13 characters of its id> "Name a fruit"` is run'
            var second = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', first.value().take(13), 'Name a fruit')

        then: 'it prints the answer, and the agent received both questions exactly as written'
            second.succeeded()
            second.console().contains('An apple.')
            prompts == ['Name a colour', 'Name a fruit']

        and: 'it is the same conversation, one question longer'
            Lamp.conversations(lamp).size() == 1
            questionsAndAnswers(Lamp.conversation(lamp, first).orElseThrow().line()) ==
                    ['Name a colour', 'Blue.', 'Name a fruit', 'An apple.']
    }

    def '`LampPrompt.insteadOf` asks in place of an earlier question, and keeps the old one on a branch of its own'() {
        reportInfo """
            Let's consider someone who regrets a question and asks something else in its place, here
            through the Java API: `Agent.Prompt`, sent with `LampClient.run`, with `LampPrompt.insteadOf`, given the head
            at the question to replace, which `Lamp.conversationHead` reads. Nothing is lost. The old question and
            everything after it stay on a branch of their own, and the conversation's current line
            now runs through the new question.
        """
        given: 'a conversation of "Name a colour", then "Name a fruit"'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')
            assert colourAsked.succeeded()
            var colourRun = colourAsked.events().find { it instanceof LampEvent.RunFinished }
            var conversation = colourRun.conversation().orElseThrow()
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), 'Name a fruit').succeeded()
            var fruit = question(conversation, 'Name a fruit')

        when: '`Agent.Prompt`, sent with `LampClient.run`, asks "Name an animal" instead of "Name a fruit"'
            var atFruit = Lamp.conversationHead(lamp, conversation, fruit.id()).orElseThrow()
            var asked = prompt(LampPrompt.insteadOf(atFruit, 'Name an animal'))

        then: 'the run finished, and the conversation\'s current line runs through the new question'
            asked.outcome() == LampRunOutcome.FINISHED
            var tree = Lamp.conversation(lamp, conversation).orElseThrow()
            questionsAndAnswers(tree.line()) == ['Name a colour', 'Blue.', 'Name an animal', 'A fox.']

        and: 'the conversation forks where "Name a fruit" was: both questions follow "Blue."'
            tree.children(fruit.parent().orElseThrow())*.message()*.text() == ['Name a fruit', 'Name an animal']
    }

    def '`LampPrompt.in` takes the start of a conversation\'s id, and the run names the conversation by its whole id'() {
        reportInfo """
            Let's consider an application that lets its user type the start of a conversation's
            id, as `oillamp agent <dir> conversations` shows it shortened, and asks in it through
            the Java API: `LampPrompt.in` given a `LampId.Conversation.Partial`. The lamp names
            the conversation by its whole id when it takes the prompt, so the run reports the whole
            id. A start that no conversation's id has is refused there, with
            `OIL-CONVERSATION-001`, before the agent is woken.
        """
        given: 'a conversation started with "Name a colour"'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')
            assert colourAsked.succeeded()
            var conversation = colourAsked.events().find { it instanceof LampEvent.RunFinished }.conversation().orElseThrow()
            var asked = prompts.size()

        when: '`Agent.Prompt`, sent with `LampClient.run`, asks "Name a fruit" in the conversation named by the first 8 characters of its id'
            var fruit = prompt(LampPrompt.in(new LampId.Conversation.Partial(conversation.value().take(8)), 'Name a fruit'))

        then: 'the run finished in that conversation, which it names by its whole id'
            fruit.outcome() == LampRunOutcome.FINISHED
            fruit.conversation() == Optional.of(conversation)
            fruit.run().conversation() == Optional.of(conversation)
            questionsAndAnswers(Lamp.conversation(lamp, conversation).orElseThrow().line()) ==
                    ['Name a colour', 'Blue.', 'Name a fruit', 'An apple.']

        when: '`Agent.Prompt`, sent with `LampClient.run`, asks in a conversation named by `ffffffff`, which no id starts with'
            prompt(LampPrompt.in(new LampId.Conversation.Partial('ffffffff'), 'Name a tree'))

        then: 'it throws a `LampFailedException` with `OIL-CONVERSATION-001`, and the agent was not woken'
            var refused = thrown(dev.lamp.LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-001'
            prompts.size() == asked + 1
    }

    def '`oillamp agent <dir> prompt --after` an earlier answer starts a branch there'() {
        reportInfo """
            Going back to an earlier answer and asking from there is how someone explores another
            direction. Let's consider a conversation of "Name a colour", answered "Blue.", then
            "Name a fruit". `oillamp agent <dir> prompt --in <conversation> --after <answer>`, with the id of
            "Blue.", asks "Name a tree" from there. The conversation forks after "Blue.": its
            current line runs through the new question, and "Name a fruit" with its answer stays on
            a branch of its own.
        """
        given: 'a conversation of "Name a colour", then "Name a fruit"'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')
            assert colourAsked.succeeded()
            var colourRun = colourAsked.events().find { it instanceof LampEvent.RunFinished }
            var conversation = colourRun.conversation().orElseThrow()
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), 'Name a fruit').succeeded()
            var blue = answerTo(conversation, 'Name a colour')

        when: '`oillamp agent <dir> prompt --in <conversation> --after <id of "Blue."> "Name a tree"` is run'
            var asked = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), '--after', blue.id().value(), 'Name a tree')

        then: 'the current line runs through "Name a tree", and both questions follow "Blue."'
            asked.succeeded()
            var tree = Lamp.conversation(lamp, conversation).orElseThrow()
            questionsAndAnswers(tree.line()) == ['Name a colour', 'Blue.', 'Name a tree', 'An oak.']
            tree.children(blue.id())*.message()*.text() == ['Name a fruit', 'Name a tree']
    }

    def '`oillamp agent <dir> prompt` refuses a place in a conversation that does not exist, or where a question does not fit'() {
        reportInfo """
            `oillamp agent <dir> prompt` names where a question goes with `--in`, a conversation's id, and with
            `--after` or `--instead-of`, the id of an entry in it. Oillamp refuses five wrong
            places. A conversation that is not there, and an entry that is not in the
            conversation, are both refused with `OIL-CONVERSATION-001`. `--after` a question, where
            only an answer fits, and `--instead-of` an answer, where only a question fits, are
            refused with a problem that says which option to give instead. An entry without `--in`
            is a mistake on the command line, refused with `OIL-USAGE-001`: `--after` and
            `--instead-of` name an entry of the conversation that `--in` names.

            Oillamp refuses before it saves a snapshot to the lamp's history or wakes the agent, so
            the scenario sees no new prompt and no new snapshot.
        """
        given: 'a conversation of "Name a colour", answered "Blue."'
            var colourAsked = host.oillamp.run('agent', lamp.toString(), 'prompt', 'Name a colour')
            assert colourAsked.succeeded()
            var colourRun = colourAsked.events().find { it instanceof LampEvent.RunFinished }
            var conversation = colourRun.conversation().orElseThrow()
            var colour = question(conversation, 'Name a colour')
            var blue = answerTo(conversation, 'Name a colour')
            var snapshotsInTheHistory = {
                var listed = host.oillamp.run('history', lamp.toString())
                assert listed.succeeded()
                listed.events().find { it instanceof LampEvent.History }.snapshots().size()
            }
            var snapshots = snapshotsInTheHistory()
            var asked = prompts.size()

        when: 'each of the five wrong places is given to `oillamp agent <dir> prompt`'
            var noConversation = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', 'ffffffff', 'x')
            var noEntry = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), '--after', 'deadbeef', 'x')
            var afterAQuestion = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), '--after', colour.id().value(), 'x')
            var insteadOfAnAnswer = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', conversation.value(), '--instead-of', blue.id().value(), 'x')
            var entryWithoutConversation = host.oillamp.run('agent', lamp.toString(), 'prompt', '--after', blue.id().value(), 'x')

        then: 'each is refused: the two that do not fit name the option to give instead, and the message id without `--in` is a usage error'
            noConversation.reported('OIL-CONVERSATION-001')
            noEntry.reported('OIL-CONVERSATION-001')
            afterAQuestion.problems().first().whatHappened().contains('give --instead-of ' + colour.id())
            insteadOfAnAnswer.problems().first().whatHappened().contains('give --after ' + blue.id())
            entryWithoutConversation.status() == LampExitStatus.USAGE
            entryWithoutConversation.reported('OIL-USAGE-001')
            entryWithoutConversation.problems().first().whatHappened()
                    .contains('--after and --instead-of name a message of the conversation that --in names')

        and: 'the agent received no new prompt, and the history has no new snapshot'
            prompts.size() == asked
            snapshotsInTheHistory() == snapshots
    }

    def 'A `LampPrompt` that could never be sent cannot be made'() {
        reportInfo """
            An application built on oillamp's Java API builds its prompts in code, as `LampPrompt`
            values. Where a prompt goes is one of its `Placement`s, so a prompt cannot name a
            message without the conversation it is in. What is still left to check, such as a
            blank message, or a conversation key on a prompt that continues a conversation, throws
            `IllegalArgumentException` where the prompt is made, not later in the session.
        """
        when: '`LampPrompt.in` is given a key, which only a prompt that starts a conversation can give'
            LampPrompt.in(new LampId.Conversation.Full('01a0ec69-de1c-7234-914c-b970a862c13e'), 'x')
                    .withConversationKey(new LampId.ConversationKey('chat-1'))

        then:
            thrown(IllegalArgumentException)

        when: '`LampPrompt.fresh` is given a blank message'
            LampPrompt.fresh('  ')

        then:
            thrown(IllegalArgumentException)
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** The lamp, as an application sees it. The session holding it was started from the command line. */
    private LampEvent.RunFinished prompt(LampPrompt prompt) {
        host.client.run(new CliCommand.Agent.Prompt(lamp, new CliCommand.Agent.Prompt.Source.FromStandardInput(prompt)))
    }

    private LampConversation.Entry question(LampId.Conversation conversation, String text) {
        Lamp.conversation(lamp, conversation).orElseThrow().entries().find { it.message() instanceof LampMessage.ToAgent && it.message().text() == text }
    }

    private LampConversation.Entry answerTo(LampId.Conversation conversation, String text) {
        var tree = Lamp.conversation(lamp, conversation).orElseThrow()
        tree.children(question(conversation, text).id()).first()
    }

    private static List<String> questionsAndAnswers(Iterable<LampConversation.Entry> line) {
        line.findAll { !(it.message() instanceof LampMessage.ToolResult) }*.message()*.text()
    }

    private void startASession() {
        host.machine { it.windowsStayOpenFor(Duration.ofSeconds(110)) }
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        session = Thread.start { oillamp.run('at', lamp.toString()) }
        var deadline = System.currentTimeMillis() + 30_000
        while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
            assert System.currentTimeMillis() < deadline : 'the session never came up'
            Thread.sleep(50)
        }
    }
}
