package oillamp

import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.lamp.LampContext
import dev.lamp.LampEvent
import dev.cli.LampId
import dev.lamp.LampMessage
import dev.lamp.LampFailedException
import dev.lamp.LampPrompt
import dev.lamp.LampRunOutcome
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Submitting a run to a lamp')
@Narrative('''
A program that holds a lamp through the `Lamp` API, such as a chat window or a server that speaks a
chat protocol for a web page, hands the agent a question with `Lamp.prompt(prompt, observer)`.

- `Lamp.prompt` binds `observer` to the new run before the agent can start it. The observer
  receives the run's own `RunQueued`, `RunStarted`, `RunProgress` and `RunFinished` events, in that
  order, and no event of any other run. The program never has to guess which events are its own
  from the text of its question.
- `Lamp.prompt` returns a `LampRunHandle`. Its `run()` is the run, with the id the events carry. Its
  `completion()` completes with the run's `RunFinished` once the observer has received it, so a
  program that waited for it has every event of the run in hand. Its `cancel()` stops that run and
  no other.
- The `onEvent` listeners of every program that started or joined the session receive the same
  events as well, as they receive the events of every run.

The scenarios use a stand-in for the agent, which answers as the scenario tells it to. No model
service and no user interface are involved.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Submitting_A_Run_Spec extends Specification {

    @TempDir Path tmp

    def 'Two chat windows that submit the same question each receive only the events of their own run'() {
        reportInfo '''
            Let's consider two chat windows of one program that both ask the agent "Name a colour",
            each in a new conversation. The second window submits its question while the agent
            still works on the first one, so the second run waits in the queue. The agent answers
            "Blue." the first time and "Green." the second time.

            The text of the question cannot tell the two runs apart. Each window therefore passes
            its own observer to `Lamp.prompt`, and each observer must receive exactly the events
            that carry the run id of that window's `LampRunHandle`: for the waiting run a `RunQueued`
            first, then for both runs a `RunStarted`, `RunProgress` events with the answer's text,
            and last one `RunFinished`, the same one `completion()` completes with.
        '''
        given: 'a new lamp whose agent holds back its first answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var firstQuestionReachedAgent = new CountDownLatch(1)
            var releaseFirstAnswer = new CountDownLatch(1)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                if (questions.size() == 1) {
                    firstQuestionReachedAgent.countDown()
                    if (!releaseFirstAnswer.await(15, TimeUnit.SECONDS)) throw new IllegalStateException('the first answer was not released')
                    return 'Blue.'
                }
                'Green.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the first window submits "Name a colour" with an observer that records its events'
            var firstEvents = new CopyOnWriteArrayList<LampEvent>()
            var first = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> firstEvents << event })

        then: 'the question reaches the agent, which holds back its answer'
            firstQuestionReachedAgent.await(10, TimeUnit.SECONDS)

        when: 'the second window submits the same question with an observer of its own'
            var secondEvents = new CopyOnWriteArrayList<LampEvent>()
            var second = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> secondEvents << event })

        then: '`CliCommand.Status` lists the second run as waiting'
            lamp.client().run(new CliCommand.Status(lamp.directory())).waiting()*.id() == [second.run().id()]

        when: 'the first answer is released, and each window waits for the `completion()` of its handle'
            releaseFirstAnswer.countDown()
            var firstEnd = first.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var secondEnd = second.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the two runs have different ids, and each observer received only events with its own run id'
            first.run().id() != second.run().id()
            firstEvents.every { (it instanceof LampEvent.RunProgress ? it.run() : it.run().id()) == first.run().id() }
            secondEvents.every { (it instanceof LampEvent.RunProgress ? it.run() : it.run().id()) == second.run().id() }

        and: 'the first observer received a `RunStarted`, then `RunProgress`, then the `RunFinished` its completion holds'
            firstEvents.first() instanceof LampEvent.RunStarted
            firstEvents[1..-2].every { it instanceof LampEvent.RunProgress } && firstEvents.size() > 2
            firstEvents.last() == firstEnd

        and: 'the second observer received a `RunQueued` before the same sequence'
            secondEvents[0] instanceof LampEvent.RunQueued
            secondEvents[1] instanceof LampEvent.RunStarted
            secondEvents[2..-2].every { it instanceof LampEvent.RunProgress } && secondEvents.size() > 3
            secondEvents.last() == secondEnd

        and: 'the first run answered "Blue." and the second "Green.", each in a conversation of its own'
            firstEnd.outcome() == LampRunOutcome.FINISHED
            firstEnd.answer() == 'Blue.'
            secondEnd.outcome() == LampRunOutcome.FINISHED
            secondEnd.answer() == 'Green.'
            firstEnd.conversation().orElseThrow() != secondEnd.conversation().orElseThrow()

        cleanup:
            releaseFirstAnswer?.countDown()
            lamp?.close()
    }

    def '`LampRunHandle.cancel` on a waiting run removes only that run, and the agent never receives its question'() {
        reportInfo '''
            A person closes a chat window whose question "Name a tree" is still waiting in the
            queue, because the agent is answering "Name a colour" from another window. The window
            cancels its run through its `LampRunHandle`. The run ends as `CANCELLED` before it
            starts: its observer receives one `RunFinished` and no `RunStarted` or `RunProgress`.
            The run the agent is working on must not be affected, and the agent never sees the
            cancelled question.
        '''
        given: 'a new lamp whose agent holds back its answer to "Name a colour" until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var colourQuestionReachedAgent = new CountDownLatch(1)
            var releaseColourAnswer = new CountDownLatch(1)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                if (question == 'Name a colour') {
                    colourQuestionReachedAgent.countDown()
                    if (!releaseColourAnswer.await(15, TimeUnit.SECONDS)) throw new IllegalStateException('the colour answer was not released')
                    return 'Blue.'
                }
                'Oak.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'one window submits "Name a colour"'
            var colour = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> })

        then: 'the question reaches the agent, which holds back its answer'
            colourQuestionReachedAgent.await(10, TimeUnit.SECONDS)

        when: 'another window submits "Name a tree", which waits, and cancels it through its handle'
            var treeEvents = new CopyOnWriteArrayList<LampEvent>()
            var tree = lamp.prompt(LampPrompt.fresh('Name a tree'), { LampEvent event -> treeEvents << event })
            tree.cancel()
            var treeEnd = tree.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the tree run ended as `CANCELLED`, and its observer received that `RunFinished` and no `RunStarted` or `RunProgress`'
            treeEnd.outcome() == LampRunOutcome.CANCELLED
            treeEvents.findAll { it instanceof LampEvent.RunFinished } == [treeEnd]
            !treeEvents.any { it instanceof LampEvent.RunStarted || it instanceof LampEvent.RunProgress }

        when: 'the colour answer is released, and the first window submits "Name another tree"'
            releaseColourAnswer.countDown()
            var colourEnd = colour.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var anotherTree = lamp.prompt(LampPrompt.fresh('Name another tree'), { LampEvent event -> })
            var anotherTreeEnd = anotherTree.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the colour run and the new run finished, and the agent received only their two questions'
            colourEnd.outcome() == LampRunOutcome.FINISHED
            colourEnd.answer() == 'Blue.'
            anotherTreeEnd.outcome() == LampRunOutcome.FINISHED
            questions == ['Name a colour', 'Name another tree']

        cleanup:
            releaseColourAnswer?.countDown()
            lamp?.close()
    }

    def '`LampRunHandle.cancel` stops the run in progress, and cancelling it again after it ended changes nothing'() {
        reportInfo '''
            A chat window shows a stop button while the agent works on "Count to a million". The
            button calls `cancel()` on the run's `LampRunHandle`. The agent is stopped, and the run
            ends as `CANCELLED`. A protocol server may receive a second stop request for a run that
            has already ended, for example from a page that was slow to notice the end. Calling
            `cancel()` again then neither throws nor changes how the run ended, and the agent takes
            the next question as usual.
        '''
        given: 'a new lamp whose agent works on "Count to a million" until it is stopped'
            var host = new ScenarioHost(tmp)
            var countingStarted = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                if (question == 'Count to a million') {
                    countingStarted.countDown()
                    Thread.sleep(60_000)
                }
                'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the window submits "Count to a million" and calls `cancel()` once the agent has started'
            var counting = lamp.prompt(LampPrompt.fresh('Count to a million'), { LampEvent event -> })
            assert countingStarted.await(10, TimeUnit.SECONDS)
            counting.cancel()
            var countingEnd = counting.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run ended as `CANCELLED`'
            countingEnd.outcome() == LampRunOutcome.CANCELLED

        when: 'the window calls `cancel()` on the ended run a second time, then submits "Say hello"'
            counting.cancel()
            var hello = lamp.prompt(LampPrompt.fresh('Say hello'), { LampEvent event -> })
            var helloEnd = hello.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the second `cancel()` threw nothing, the first run still ended as `CANCELLED`, and the next run finished'
            noExceptionThrown()
            counting.completion().toCompletableFuture().get() == countingEnd
            helloEnd.outcome() == LampRunOutcome.FINISHED
            helloEnd.answer() == 'Done.'

        cleanup:
            lamp?.close()
    }

    def 'An observer that throws does not turn the agent’s answer into a failed run'() {
        reportInfo '''
            A chat window's observer throws an `IllegalStateException` while it draws the first
            `RunProgress` event of its run, because of a bug in the window. The observer is the
            window's code, not part of the agent's work. It loses that one event, but the run goes
            on: the observer still receives the `RunFinished`, the handle's `completion()` reports
            the run as `FINISHED` with the agent's answer "Oak.", and the conversation that
            `Lamp.conversation` reads ends with that answer.
        '''
        given: 'a new lamp whose agent answers "Oak."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question -> 'Oak.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'an observer that throws at the first `RunProgress` event and records every other event'
            var thrown = new CountDownLatch(1)
            var received = new CopyOnWriteArrayList<LampEvent>()
            var observer = { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && thrown.count > 0) {
                    thrown.countDown()
                    throw new IllegalStateException('the chat window could not draw progress')
                }
                received << event
            }

        when: 'the window submits "Name a tree" with that observer and waits for the `completion()` of the handle'
            var tree = lamp.prompt(LampPrompt.fresh('Name a tree'), observer)
            var treeEnd = tree.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the observer threw once, and still received the `RunFinished`'
            thrown.count == 0
            received.last() == treeEnd

        and: 'the run finished with "Oak.", and the conversation ends with that answer'
            treeEnd.outcome() == LampRunOutcome.FINISHED
            treeEnd.answer() == 'Oak.'
            lamp.conversation(treeEnd.conversation().orElseThrow()).orElseThrow().line().last().message().text() == 'Oak.'

        cleanup:
            lamp?.close()
    }

    def 'When the session ends during a run, the handle reports the run as `INTERRUPTED`, and `Lamp.prompt` refuses new questions'() {
        reportInfo '''
            A chat window waits for the answer to "Count to a million" when the program that
            started the lamp ends the session with `Lamp.stop()`. The agent cannot finish, so the
            run ends as `INTERRUPTED`: the window's observer receives that `RunFinished`, and the
            handle's `completion()` completes with it, rather than leaving the window waiting.

            Once the session has ended, `Lamp.prompt` throws a `LampFailedException` with
            `OIL-SESSION-001` for a new question, and its observer receives nothing.
        '''
        given: 'a new lamp whose agent works on "Count to a million" until it is stopped'
            var host = new ScenarioHost(tmp)
            var countingStarted = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                countingStarted.countDown()
                Thread.sleep(60_000)
                'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the window submits "Count to a million", and the session is stopped once the agent has started'
            var observed = new CopyOnWriteArrayList<LampEvent>()
            var counting = lamp.prompt(LampPrompt.fresh('Count to a million'), { LampEvent event -> observed << event })
            assert countingStarted.await(10, TimeUnit.SECONDS)
            lamp.stop()
            var countingEnd = counting.completion().toCompletableFuture().get(60, TimeUnit.SECONDS)

        then: 'the run ended as `INTERRUPTED`, and the observer received that `RunFinished` last'
            countingEnd.outcome() == LampRunOutcome.INTERRUPTED
            observed.last() == countingEnd

        when: 'the window submits "Say hello" after the session ended'
            var late = new CopyOnWriteArrayList<LampEvent>()
            lamp.prompt(LampPrompt.fresh('Say hello'), { LampEvent event -> late << event })

        then: 'Lamp refuses it with `OIL-SESSION-001`, and the observer received nothing'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-SESSION-001'
            late.isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'The `onEvent` listeners of every program in the session also receive a run submitted with `Lamp.prompt`'() {
        reportInfo '''
            A program starts a lamp with an `onEvent` listener that keeps the program's list of runs
            up to date. A second program joins the same session with `LampDirectory.join` and an
            `onEvent` listener of its own, and submits "Name a river" with an observer. Binding an
            observer to the run does not take the run's events away from anyone: both programs'
            `onEvent` listeners receive the `RunStarted` and the `RunFinished` of that run as well.
        '''
        given: 'a new lamp whose agent answers "Rhine."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question -> 'Rhine.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()

        and: 'a program that started the session, and a second program that joined it, each with an `onEvent` listener'
            var startedHeard = new CopyOnWriteArrayList<LampEvent>()
            var started = Lamp.at(host.lampPath()).launchedBy(host.launcher).onEvent { startedHeard << it }.start()
            assert started.awaitRunning(Duration.ofSeconds(30))
            var joinedHeard = new CopyOnWriteArrayList<LampEvent>()
            var joined = Lamp.at(host.lampPath()).launchedBy(host.launcher).onEvent { joinedHeard << it }.join()
            assert joined.awaitRunning(Duration.ofSeconds(10))

        when: 'the second program submits "Name a river" with an observer and waits for the run to end'
            var observed = new CopyOnWriteArrayList<LampEvent>()
            var river = joined.prompt(LampPrompt.fresh('Name a river'), { LampEvent event -> observed << event })
            var riverEnd = river.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the observer received the run from its `RunStarted` to its `RunFinished`'
            observed.first() instanceof LampEvent.RunStarted
            observed.last() == riverEnd
            riverEnd.answer() == 'Rhine.'

        and: 'the `onEvent` listeners of both programs received the same `RunStarted` and `RunFinished`'
            startedHeard.contains(observed.first())
            joinedHeard.contains(observed.first())
            startedHeard.contains(riverEnd)
            joinedHeard.contains(riverEnd)

        cleanup:
            joined?.close()
            started?.close()
    }

    def 'Context given with `LampPrompt.withContext` reaches the agent for one run, and the question keeps the text the client wrote'() {
        reportInfo '''
            A shop's web page lets a person ask the agent about what they are looking at. With the
            question "Is this in stock?", the page also tells the agent which page is open and in
            which country the person shops, with two calls of `withContext`:
            `withContext("the page the person is looking at", "/products/1042")` and
            `withContext("the country the person shops in", "Austria")`.

            The agent receives that context with the question, for that run only. The context is
            not part of the conversation: the question is stored with the text the person wrote,
            and the next question, asked without context, reaches the agent without it.
        '''
        given: 'a new lamp whose agent records the context it receives with each question'
            var host = new ScenarioHost(tmp)
            var contextPerQuestion = new CopyOnWriteArrayList<List<LampContext>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                contextPerQuestion << agent.context().toList()
                'Yes, three are left.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the page submits "Is this in stock?" with the open page and the country as context'
            var stock = lamp.prompt(LampPrompt.fresh('Is this in stock?')
                    .withContext('the page the person is looking at', '/products/1042')
                    .withContext('the country the person shops in', 'Austria'), { LampEvent event -> })
            var stockEnd = stock.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        and: 'the page asks "How fast is delivery?" in the same conversation, without context'
            var head = lamp.conversationHead(stockEnd.conversation().orElseThrow()).orElseThrow()
            var delivery = lamp.prompt(LampPrompt.continueFrom(head, 'How fast is delivery?'), { LampEvent event -> })
            delivery.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the agent received both values, in the order given, with the first question, and none with the second'
            contextPerQuestion == [[new LampContext('the page the person is looking at', '/products/1042'),
                                    new LampContext('the country the person shops in', 'Austria')], []]

        and: 'the conversation stores both questions with the text the page wrote, and no message for the context'
            var transcript = lamp.conversation(stockEnd.conversation().orElseThrow()).orElseThrow().transcript()
            transcript.messages().findAll { it instanceof LampMessage.ToAgent }*.text() == ['Is this in stock?', 'How fast is delivery?']
            !transcript.messages().any { it.text().contains('/products/1042') || it.text().contains('Austria') }

        cleanup:
            lamp?.close()
    }

    def 'A client finds the conversation it started by its own key, also in the next session, and Lamp refuses that key for a second conversation'() {
        reportInfo '''
            A chat protocol names each chat with an id that the client chooses before the agent has
            answered anything, such as `thread-7`. Lamp's conversation ids are chosen by the agent's
            harness when the conversation begins, so the client cannot use its own id in their
            place. Instead, it starts the conversation with `withConversationKey("thread-7")` and
            later finds it with `Lamp.conversationWithKey`.

            The conversation keeps the key itself, so the key still finds it after the lamp was
            stopped and started again. A key names one conversation: a second new conversation with
            `thread-7` is refused with `OIL-CONVERSATION-004` before it reaches the agent. Only a
            prompt that starts a conversation can give it a key, so `withConversationKey` on a
            prompt made with `continueFrom` throws an `IllegalArgumentException`.
        '''
        given: 'a new lamp whose agent records each question and answers "Hello."'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                'Hello.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = Lamp.at(host.lampPath()).launchedBy(host.launcher)
            var lamp = directory.start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the client starts a conversation with the key `thread-7`'
            var greeting = lamp.prompt(LampPrompt.fresh('Say hello').withConversationKey(new LampId.ConversationKey('thread-7')), { LampEvent event -> })
            var greetingEnd = greeting.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        and: 'the lamp is stopped and started again, and the client looks the key up'
            lamp.close()
            lamp = directory.start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var found = lamp.conversationWithKey(new LampId.ConversationKey('thread-7'))

        then: 'the key finds the conversation of that run'
            found.orElseThrow().id() == greetingEnd.conversation().orElseThrow()

        and: 'an unknown key finds nothing'
            lamp.conversationWithKey(new LampId.ConversationKey('thread-8')).isEmpty()

        when: 'the client submits another new conversation with the key `thread-7`'
            var observed = new CopyOnWriteArrayList<LampEvent>()
            lamp.prompt(LampPrompt.fresh('Say hello again').withConversationKey(new LampId.ConversationKey('thread-7')), { LampEvent event -> observed << event })

        then: 'Lamp refuses it with `OIL-CONVERSATION-004`, the observer received nothing, and the agent never saw the question'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-004'
            observed.isEmpty()
            questions == ['Say hello']

        when: 'the client gives the key `thread-9` to a prompt that continues the keyed conversation'
            var head = lamp.conversationHead(greetingEnd.conversation().orElseThrow()).orElseThrow()
            LampPrompt.continueFrom(head, 'Say goodbye').withConversationKey(new LampId.ConversationKey('thread-9'))

        then: 'an `IllegalArgumentException` is thrown'
            thrown(IllegalArgumentException)

        cleanup:
            lamp?.close()
    }
}
