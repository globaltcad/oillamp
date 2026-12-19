package oillamp

import dev.cli.LampConversationHead

import com.fasterxml.jackson.databind.ObjectMapper
import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.lamp.LampClient
import dev.cli.LampAgentProgress
import dev.cli.LampEvent
import dev.lamp.LampFailedException
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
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

@Title('Sharing state in a conversation')
@Narrative('''
A conversation can carry a JSON document that the clients and the agent share, such as a plan both
edit. A chat window shows that document without asking the agent to repeat it in a message.

- `Lamp.conversationHead(conversationId)` returns a `LampConversationHead`: the message the
  conversation stands at, its shared `state` there, and a `revision` that changes when the lamp is
  restored, reset or switched to another branch of its history, so that a client can tell that a
  head it holds is out of date. Each change of the state is stored on the branch where it
  happened, so each branch of a conversation has its own state.
- `LampPrompt.continueFrom(head, question)` asks in that conversation after the head's message.
  It never overwrites: when a message was added after the head's message, or the lamp was
  restored since the head was read, `Lamp.prompt` throws a `LampFailedException` with
  `OIL-CONVERSATION-002`, or, when that happened while the run waited for its turn, the run ends
  as `CONFLICT` without starting. `LampPrompt.forkFrom(head, question)` instead starts a new branch
  after the head's message, whatever came after it.
- `withState(json)` gives the agent a replacement state to start from. Without it, the agent starts
  with the state at the head.
- The agent changes the state while it works; each change is reported to the run's observer as a
  `StateChanged` event and stored in the conversation at once.

The scenarios use a stand-in for the agent's state operations. They compare parsed JSON values,
not the whitespace in their serialization.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Sharing_Conversation_State_Spec extends Specification {

    private static final ObjectMapper JSON = new ObjectMapper()

    @TempDir Path tmp

    def 'A second chat window continues with the plan the agent edited in the first window'() {
        reportInfo '''
            A person gives the agent a room-booking plan with one task, "Book a room", not yet
            done, and asks it to mark the room booked. The agent edits the shared state rather
            than writing the plan into its answer. Later the person opens the conversation in a
            second chat window, a second program that joined the session. That window reads the
            conversation head, which holds the edited plan, and continues from it. The agent then
            starts with the edited plan, without either window holding a copy of its own.
        '''
        given: 'a new lamp whose agent records the plan it starts with, and marks the room as booked when asked'
            var host = new ScenarioHost(tmp)
            var planReadByAgent = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                planReadByAgent << agent.sharedState().orElseThrow()
                if (question == 'Mark the room booked') agent.replaceSharedState('{"tasks":[{"name":"Book a room","done":true}]}')
                'I have the plan.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var firstWindow = host.client.at(directory)
            assert firstWindow.awaitRunning(Duration.ofSeconds(30))

        when: 'the first window submits the plan with the room not booked, and asks the agent to mark it booked'
            var markingEnd = firstWindow.prompt(LampPrompt.fresh('Mark the room booked')
                    .withState('{"tasks":[{"name":"Book a room","done":false}]}'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var conversationId = markingEnd.conversation().orElseThrow()

        and: 'a second window joins the session, reads the conversation head, and asks "Review the plan" from there'
            var secondWindow = host.client.join(directory.lamp())
            assert secondWindow.awaitRunning(Duration.ofSeconds(10))
            var head = secondWindow.conversationHead(conversationId).orElseThrow()
            var reviewEnd = secondWindow.prompt(LampPrompt.continueFrom(head, 'Review the plan'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the head the second window read holds the room as booked'
            sameJson(head.state().orElseThrow(), '{"tasks":[{"name":"Book a room","done":true}]}')

        and: 'the agent started the first run with the room not booked, and the second with the room booked'
            planReadByAgent.size() == 2
            sameJson(planReadByAgent[0], '{"tasks":[{"name":"Book a room","done":false}]}')
            sameJson(planReadByAgent[1], '{"tasks":[{"name":"Book a room","done":true}]}')

        and: 'the review happened in the same conversation'
            reviewEnd.outcome() == LampRunOutcome.FINISHED
            reviewEnd.conversation().orElseThrow() == conversationId

        cleanup:
            secondWindow?.close()
            firstWindow?.close()
    }

    def 'A queued edit based on an old conversation head does not overwrite a newer delivery address'() {
        reportInfo '''
            A shop assistant and a customer both see the delivery address 12 Oak Street, in the
            same conversation head. While the agent is busy with another conversation, the
            assistant asks it to correct the address to 8 Pine Street, and the customer submits
            5 Birch Lane from the same head. Both requests wait in the queue, and both are valid
            when they are submitted.

            The correction runs first and adds entries after the head. When the customer's request
            gets its turn, Lamp compares its head with the conversation again, finds that the
            conversation went on, and ends the run as `CONFLICT` without starting it. 8 Pine
            Street stays, and the customer's window can read the new head and decide again.
        '''
        given: 'a new lamp whose agent corrects the delivery address when asked, and can be kept busy with another question'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            var agentIsBusy = new CountDownLatch(1)
            var releaseOtherAnswer = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                questions << question
                if (question == 'Correct the delivery address') agent.replaceSharedState('{"deliveryAddress":"8 Pine Street"}')
                if (question == 'Answer another customer') {
                    agentIsBusy.countDown()
                    if (!releaseOtherAnswer.await(15, TimeUnit.SECONDS)) throw new IllegalStateException('the other answer was not released')
                }
                'I have the order.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var assistantWindow = host.client.at(directory)
            assert assistantWindow.awaitRunning(Duration.ofSeconds(30))

        when: 'the assistant opens the order, addressed to 12 Oak Street'
            var openingEnd = assistantWindow.prompt(LampPrompt.fresh('Open the order')
                    .withState('{"deliveryAddress":"12 Oak Street"}'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var base = assistantWindow.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()

        then: 'the head holds 12 Oak Street'
            sameJson(base.state().orElseThrow(), '{"deliveryAddress":"12 Oak Street"}')

        when: 'the agent is kept busy with another conversation, and the customer’s window joins and reads the same head'
            var other = assistantWindow.prompt(LampPrompt.fresh('Answer another customer'), { LampEvent event -> })
            assert agentIsBusy.await(10, TimeUnit.SECONDS)
            var customerWindow = host.client.join(directory.lamp())
            assert customerWindow.awaitRunning(Duration.ofSeconds(10))
            var customerHead = customerWindow.conversationHead(base.conversationId()).orElseThrow()

        and: 'the assistant submits the correction to 8 Pine Street, and the customer submits 5 Birch Lane from that head'
            var correction = assistantWindow.prompt(LampPrompt.continueFrom(base, 'Correct the delivery address'), { LampEvent event -> })
            var customerEvents = new CopyOnWriteArrayList<LampEvent>()
            var birch = customerWindow.prompt(LampPrompt.continueFrom(customerHead, 'Use 5 Birch Lane')
                    .withState('{"deliveryAddress":"5 Birch Lane"}'), { LampEvent event -> customerEvents << event })

        then: 'both windows read the same revision, and both requests were accepted and wait'
            customerHead.revision() == base.revision()
            customerWindow.client().run(new CliCommand.Status(customerWindow.directory())).waiting()*.id() == [correction.run().id(), birch.run().id()]

        when: 'the other answer is released, so that the waiting requests get their turns'
            releaseOtherAnswer.countDown()
            var correctionEnd = correction.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var birchEnd = birch.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = assistantWindow.conversationHead(base.conversationId()).orElseThrow()

        then: 'the correction finished, and the request for 5 Birch Lane ended as `CONFLICT` without starting'
            correctionEnd.outcome() == LampRunOutcome.FINISHED
            birchEnd.outcome() == LampRunOutcome.CONFLICT
            customerEvents.findAll { it instanceof LampEvent.RunFinished } == [birchEnd]
            !customerEvents.any { it instanceof LampEvent.RunStarted || it instanceof LampEvent.RunProgress }

        and: '8 Pine Street is the delivery address at a newer message, and the request for 5 Birch Lane reached neither the agent nor the conversation'
            sameJson(head.state().orElseThrow(), '{"deliveryAddress":"8 Pine Street"}')
            head.messageId() != base.messageId()
            questions == ['Open the order', 'Answer another customer', 'Correct the delivery address']
            !assistantWindow.conversation(base.conversationId()).orElseThrow().transcript().messages().any { it.text() == 'Use 5 Birch Lane' }

        cleanup:
            releaseOtherAnswer?.countDown()
            customerWindow?.close()
            assistantWindow?.close()
    }

    def 'A question continued from an old head is refused even without a new state, and `forkFrom` keeps both answers instead'() {
        reportInfo '''
            A person asks for a name for a cat in a conversation, and opens the same conversation
            in a second window. In the first window they ask "Make it shorter". The second window
            still shows the conversation before that question, and the person asks "Make it
            longer" there, without changing the shared state.

            `continueFrom` with the second window's head is refused with `OIL-CONVERSATION-002`,
            although it supplies no new state: a question after an entry that already has a
            successor would otherwise make a branch the person never asked for. The second window
            can ask for exactly that with `LampPrompt.forkFrom` and the same head. Then both
            answers stay, each on a branch of its own.
        '''
        given: 'a new lamp whose agent records each question, and answers it with "Answered: " and the question'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                'Answered: ' + question
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Name a cat", and both windows read the conversation head'
            var nameEnd = lamp.prompt(LampPrompt.fresh('Name a cat'), { LampEvent event -> })
                              .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var conversationId = nameEnd.conversation().orElseThrow()
            var firstWindowHead = lamp.conversationHead(conversationId).orElseThrow()
            var secondWindowHead = lamp.conversationHead(conversationId).orElseThrow()

        and: 'the first window asks "Make it shorter" from its head'
            var shorterEnd = lamp.prompt(LampPrompt.continueFrom(firstWindowHead, 'Make it shorter'), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var afterShorter = lamp.conversationHead(conversationId).orElseThrow()

        then: '"Make it shorter" finished'
            shorterEnd.outcome() == LampRunOutcome.FINISHED

        when: 'the second window asks "Make it longer" with `continueFrom` and its older head, without a new state'
            lamp.prompt(LampPrompt.continueFrom(secondWindowHead, 'Make it longer'), { LampEvent event -> })

        then: 'Lamp refuses it with `OIL-CONVERSATION-002`, and the agent never received it'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-002'
            questions == ['Name a cat', 'Make it shorter']

        when: 'the second window asks "Make it longer" with `forkFrom` and the same head'
            var longerEnd = lamp.prompt(LampPrompt.forkFrom(secondWindowHead, 'Make it longer'), { LampEvent event -> })
                                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished in the same conversation, on a branch that follows "Name a cat" with "Make it longer"'
            longerEnd.outcome() == LampRunOutcome.FINISHED
            longerEnd.conversation().orElseThrow() == conversationId
            lamp.conversation(conversationId).orElseThrow().transcript().messages()*.text() ==
                    ['Name a cat', 'Answered: Name a cat', 'Make it longer', 'Answered: Make it longer']

        and: 'the branch that follows "Name a cat" with "Make it shorter" is still there'
            lamp.conversation(afterShorter.conversationId()).orElseThrow().transcriptTo(afterShorter.messageId()).messages()*.text() ==
                    ['Name a cat', 'Answered: Name a cat', 'Make it shorter', 'Answered: Make it shorter']

        cleanup:
            lamp?.close()
    }

    def 'A state edit already shown to a client survives a later agent failure and a lamp restart'() {
        reportInfo '''
            An operator asks the agent to record a station's temperature of 18.5 degrees and then
            fetch its forecast. The dashboard shows the reading as soon as the run reports the
            `StateChanged` event. Fetching the forecast then fails, and keeps failing on the retries, so the run ends as `FAILED`.
            That failure must not take back the reading the dashboard already shows.

            The lamp is set up never to take a snapshot by itself, so a restart cannot bring the
            reading back from a snapshot. The conversation stored the change when it happened, so
            the next session reads 18.5 degrees in the conversation head.
        '''
        given: 'a new lamp with every automatic snapshot switched off in its `oillamp.toml`'
            var host = new ScenarioHost(tmp)
            host.givenConfig(host.lampPath(), '''
                schema_version = 1
                [autosave]
                startup = false
                shutdown = false
                before_run = false
                after_run = false
                chat_quiet_minutes = 0
            '''.stripIndent())

        and: 'an agent that records the temperature, waits until the scenario lets it go on, then fails to fetch the forecast'
            var temperatureRecorded = new CountDownLatch(1)
            var fetchForecast = new CountDownLatch(1)
            var forecastFails = new java.util.concurrent.atomic.AtomicBoolean(false)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                if (question == 'Record 18.5 degrees, then fetch the forecast') {
                    forecastFails.set(true)
                    agent.replaceSharedState('{"station":"North","readingCelsius":18.5}')
                    temperatureRecorded.countDown()
                    if (!fetchForecast.await(15, TimeUnit.SECONDS)) throw new IllegalStateException('the forecast request was not released')
                }
                if (forecastFails.get()) throw new IllegalStateException('The forecast service is unavailable.')
                'I have the station.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the dashboard opens the North station, which has no reading yet'
            var openingEnd = lamp.prompt(LampPrompt.fresh('Open the North station')
                    .withState('{"station":"North","readingCelsius":null}'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var base = lamp.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()

        and: 'the dashboard asks for the reading and the forecast, recording each `StateChanged` event'
            var changes = new CopyOnWriteArrayList<LampAgentProgress.StateChanged>()
            var dashboardSawChange = new CountDownLatch(1)
            var reading = lamp.prompt(LampPrompt.continueFrom(base, 'Record 18.5 degrees, then fetch the forecast'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.StateChanged) {
                    changes << event.progress()
                    dashboardSawChange.countDown()
                }
            })

        then: 'while the agent still waits, the dashboard has one `StateChanged` with 18.5 degrees, and the head holds 18.5 degrees'
            temperatureRecorded.await(10, TimeUnit.SECONDS)
            dashboardSawChange.await(10, TimeUnit.SECONDS)
            changes.size() == 1
            sameJson(changes[0].stateJson(), '{"station":"North","readingCelsius":18.5}')
            sameJson(lamp.conversationHead(base.conversationId()).orElseThrow().state().orElseThrow(), '{"station":"North","readingCelsius":18.5}')

        when: 'the agent goes on and fails to fetch the forecast, and the lamp is stopped and started again'
            fetchForecast.countDown()
            var readingEnd = reading.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            lamp.close()
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var reopened = lamp.conversationHead(base.conversationId()).orElseThrow()

        then: 'the run failed with the forecast error and took no snapshot'
            readingEnd.outcome() == LampRunOutcome.FAILED
            readingEnd.answer().contains('The forecast service is unavailable.')
            readingEnd.snapshot().isEmpty()

        and: 'the next session reads 18.5 degrees in the conversation head'
            sameJson(reopened.state().orElseThrow(), '{"station":"North","readingCelsius":18.5}')

        cleanup:
            fetchForecast?.countDown()
            lamp?.close()
    }

    def 'A conversation fork starts with the recipe at the chosen head, and each branch keeps its own recipe'() {
        reportInfo '''
            A cook scales a soup recipe from two servings to six, then wants to try four servings
            without losing the six-serving recipe. With `LampPrompt.forkFrom`, the cook chooses the
            earlier conversation head, where the recipe was still for two. The new branch starts
            with that recipe, and the cook changes it to four servings there.

            Each branch keeps its own recipe. The six-serving branch still ends at its last message,
            so the cook can go on with it later with `continueFrom` and the head at that message,
            although the four-serving branch was written after it.
        '''
        given: 'a new lamp whose agent scales the soup to six servings when asked, and records the recipe it starts each run with'
            var host = new ScenarioHost(tmp)
            var recipeReadByAgent = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                recipeReadByAgent << agent.sharedState().orElseThrow()
                if (question == 'Scale the soup to six servings') agent.replaceSharedState('{"servings":6}')
                'I have the recipe.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the cook opens a two-serving recipe and keeps that conversation head'
            var openingEnd = lamp.prompt(LampPrompt.fresh('Open the soup recipe').withState('{"servings":2}'), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var forTwo = lamp.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()

        and: 'the cook asks the agent to scale the soup to six servings'
            lamp.prompt(LampPrompt.continueFrom(forTwo, 'Scale the soup to six servings'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var forSix = lamp.conversationHead(forTwo.conversationId()).orElseThrow()

        then: 'the head holds six servings'
            sameJson(forSix.state().orElseThrow(), '{"servings":6}')

        when: 'the cook forks from the two-serving head with "Try a different serving size"'
            var forkEnd = lamp.prompt(LampPrompt.forkFrom(forTwo, 'Try a different serving size'), { LampEvent event -> })
                              .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var forkHead = lamp.conversationHead(forTwo.conversationId()).orElseThrow()

        then: 'the fork is in the same conversation, and the agent started it with two servings'
            forkEnd.outcome() == LampRunOutcome.FINISHED
            forkEnd.conversation().orElseThrow() == forTwo.conversationId()
            sameJson(recipeReadByAgent.last(), '{"servings":2}')
            sameJson(forkHead.state().orElseThrow(), '{"servings":2}')

        and: 'the fork’s messages are the opening and its answer, then the new question and its answer, without the scaling'
            lamp.conversation(forkHead.conversationId()).orElseThrow().transcriptTo(forkHead.messageId()).messages()*.text() ==
                    ['Open the soup recipe', 'I have the recipe.', 'Try a different serving size', 'I have the recipe.']

        when: 'the cook submits four servings on the fork, and reads the head of each branch'
            lamp.prompt(LampPrompt.continueFrom(forkHead, 'Review the four-serving recipe').withState('{"servings":4}'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var fourServingBranch = lamp.conversationHead(forTwo.conversationId()).orElseThrow()
            var sixServingBranch = lamp.conversationHead(forSix.conversationId(), forSix.messageId()).orElseThrow()

        then: 'the fork holds four servings, and the six-serving branch still holds six, with the revision it had'
            sameJson(fourServingBranch.state().orElseThrow(), '{"servings":4}')
            sixServingBranch == forSix

        when: 'the cook goes on with the six-serving branch from its head'
            var sixEnd = lamp.prompt(LampPrompt.continueFrom(forSix, 'Add salt to the six-serving recipe'), { LampEvent event -> })
                             .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished, and the agent started it with six servings'
            sixEnd.outcome() == LampRunOutcome.FINISHED
            sameJson(recipeReadByAgent.last(), '{"servings":6}')

        cleanup:
            lamp?.close()
    }

    def 'A lamp restart keeps a conversation head’s revision, while restoring a snapshot gives it a new one'() {
        reportInfo '''
            A curator saves an exhibit layout with the painting on the east wall in a lamp
            snapshot, stops and starts the lamp, then has the agent move the painting to the west
            wall.

            Stopping and starting the lamp changes nothing in the conversation, so a client's head
            keeps its revision and stays usable. Restoring the snapshot brings back the
            conversation and the layout as they were when the snapshot was taken. The head then
            stands at the same message with the same state as before the move, but has a new
            revision: a client that held the old revision has not seen the restore, and must read
            the head again before its edit is accepted. Until it does, `Lamp.prompt` refuses both
            `continueFrom` and `forkFrom` with that old head with `OIL-CONVERSATION-002`.
        '''
        given: 'a new lamp whose agent records each question, and moves the painting to the west wall when asked'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                questions << question
                if (question == 'Move the painting to the west wall') agent.replaceSharedState('{"paintingWall":"west"}')
                'I have the layout.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the curator opens the layout with the painting on the east wall, and saves a lamp snapshot'
            var openingEnd = lamp.prompt(LampPrompt.fresh('Open the exhibit layout').withState('{"paintingWall":"east"}'), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var eastHead = lamp.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()
            var snapshot = lamp.client().run(new CliCommand.History.Save(lamp.directory(), 'Before moving the painting')).orElseThrow()

        and: 'the lamp is stopped and started again, and the curator reads the head once more'
            lamp.close()
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var afterRestart = lamp.conversationHead(eastHead.conversationId()).orElseThrow()

        then: 'the head is unchanged, revision included'
            afterRestart == eastHead

        when: 'the agent moves the painting to the west wall'
            lamp.prompt(LampPrompt.continueFrom(eastHead, 'Move the painting to the west wall'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the head holds the painting on the west wall'
            sameJson(lamp.conversationHead(eastHead.conversationId()).orElseThrow().state().orElseThrow(), '{"paintingWall":"west"}')

        when: 'the curator stops the lamp, restores the snapshot, and starts the lamp again'
            lamp.close()
            LampClient.launchedBy(host.launcher).run(new CliCommand.History.Restore(host.lampPath(), snapshot.id()))
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var restored = lamp.conversationHead(eastHead.conversationId()).orElseThrow()

        then: 'the head is at the message it was at before the move, with the painting on the east wall, but has a new revision'
            restored.messageId() == eastHead.messageId()
            sameJson(restored.state().orElseThrow(), '{"paintingWall":"east"}')
            restored.revision() != eastHead.revision()

        when: 'a window that still holds the head from before the restore asks to move the painting to the south wall'
            lamp.prompt(LampPrompt.continueFrom(eastHead, 'Move the painting to the south wall')
                    .withState('{"paintingWall":"south"}'), { LampEvent event -> })

        then: 'Lamp refuses it with `OIL-CONVERSATION-002`, the agent never received it, and the painting stays on the east wall'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-002'
            !questions.contains('Move the painting to the south wall')
            sameJson(lamp.conversationHead(eastHead.conversationId()).orElseThrow().state().orElseThrow(), '{"paintingWall":"east"}')

        when: 'the window tries the same with `forkFrom` and the head from before the restore'
            lamp.prompt(LampPrompt.forkFrom(eastHead, 'Move the painting to the south wall')
                    .withState('{"paintingWall":"south"}'), { LampEvent event -> })

        then: 'Lamp refuses that with `OIL-CONVERSATION-002` too'
            var refusedFork = thrown(LampFailedException)
            refusedFork.problem().code().value() == 'OIL-CONVERSATION-002'
            !questions.contains('Move the painting to the south wall')

        when: 'the window reads the head again and asks once more'
            var southEnd = lamp.prompt(LampPrompt.continueFrom(restored, 'Move the painting to the south wall')
                    .withState('{"paintingWall":"south"}'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished, and the head holds the painting on the south wall'
            southEnd.outcome() == LampRunOutcome.FINISHED
            sameJson(lamp.conversationHead(eastHead.conversationId()).orElseThrow().state().orElseThrow(), '{"paintingWall":"south"}')

        cleanup:
            lamp?.close()
    }

    def 'A conversation without state, a state of JSON `null`, and an omitted replacement are three different things'() {
        reportInfo '''
            A colour picker starts a conversation without any shared state: its head has an empty
            `state`, and the agent is given no state at all. The picker then selects blue with
            `withState('"blue"')`, a JSON string.

            To clear the selection, the picker supplies the JSON value `null` with
            `withState('null')`. That is a state, not the lack of one, and also different from
            leaving `withState` out: leaving it out keeps the state the conversation has at the
            head. So after the clearing question, a question without a replacement must still
            start the agent with `null`, not with blue and not with no state.
        '''
        given: 'a new lamp whose agent records the state it starts each run with, without changing it'
            var host = new ScenarioHost(tmp)
            var stateReadByAgent = new CopyOnWriteArrayList<Optional<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                stateReadByAgent << agent.sharedState()
                'I read the state.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the picker starts a conversation without state'
            var openingEnd = lamp.prompt(LampPrompt.fresh('Open the picker'), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var noState = lamp.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()

        then: 'the head has no state, and the agent was given none'
            noState.state().isEmpty()
            stateReadByAgent == [Optional.empty()]

        when: 'the picker selects blue'
            lamp.prompt(LampPrompt.continueFrom(noState, 'Select blue').withState('"blue"'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var blue = lamp.conversationHead(noState.conversationId()).orElseThrow()

        and: 'the picker clears the selection with the JSON value `null`, then asks a question without a replacement'
            lamp.prompt(LampPrompt.continueFrom(blue, 'Clear the selection').withState('null'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var cleared = lamp.conversationHead(noState.conversationId()).orElseThrow()
            lamp.prompt(LampPrompt.continueFrom(cleared, 'Read the selection again'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the agent started with blue, then twice with JSON `null`'
            stateReadByAgent.size() == 4
            sameJson(stateReadByAgent[1].orElseThrow(), '"blue"')
            sameJson(stateReadByAgent[2].orElseThrow(), 'null')
            sameJson(stateReadByAgent[3].orElseThrow(), 'null')

        and: 'the head holds JSON `null` as its state'
            sameJson(lamp.conversationHead(noState.conversationId()).orElseThrow().state().orElseThrow(), 'null')

        cleanup:
            lamp?.close()
    }

    def '`LampPrompt.withState` refuses #what, and the conversation keeps its preferences'() {
        reportInfo '''
            A settings editor keeps a person's preferences as the conversation's shared state, and
            tries to change the language from English to German with a document that Lamp cannot
            accept: #what. Lamp must not treat such a document as an omitted replacement, cut it
            short, or give it to the agent. `withState` throws an `IllegalArgumentException` before
            any run exists, and the editor can correct the document and try again from the same
            conversation head.
        '''
        given: 'a new lamp whose agent records each question without changing the shared state'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                'I have the preferences.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'a conversation whose preferences say English'
            var openingEnd = lamp.prompt(LampPrompt.fresh('Open the preferences').withState('{"language":"en"}'), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var english = lamp.conversationHead(openingEnd.conversation().orElseThrow()).orElseThrow()

        when: 'the editor gives the German preferences as #what'
            LampPrompt.continueFrom(english, 'Set the language to German').withState(document)

        then: 'an `IllegalArgumentException` is thrown, the agent received only the first question, and the head is unchanged'
            thrown(IllegalArgumentException)
            questions == ['Open the preferences']
            lamp.conversationHead(english.conversationId()).orElseThrow() == english

        cleanup:
            lamp?.close()

        where:
            what                                                        | document
            'JSON that lacks its closing brace'                         | '{"language":"de"'
            'two JSON values one after the other'                       | '{"language":"de"} {"language":"fr"}'
            'an empty text'                                             | ''
            'a JSON document of more than 1 MiB in UTF-8'               | '{"language":"de","notes":"' + ('x' * (1024 * 1024)) + '"}'
    }

    private static boolean sameJson(String actual, String expected) {
        JSON.readTree(actual) == JSON.readTree(expected)
    }
}
