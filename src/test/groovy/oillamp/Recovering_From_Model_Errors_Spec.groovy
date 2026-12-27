package oillamp

import dev.cli.CliCommand
import dev.cli.LampAgentProgress
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Title('Recovering from a failed model request')
@Narrative('''
A run can fail when the model service refuses a request, for example because the conversation
carries more images than the service accepts, or because the request is longer than its context
window. Ending the run at once would leave a long task unfinished for a reason the agent could
work around on its next request.

Oillamp therefore lets at most three model requests in a row fail before it ends the run. After
the first and second consecutive failures, the run reports `Retrying` and sends the agent an
internal message that carries the service's error and asks it to continue. A successful answer
resets the count. After the third consecutive failure, the run ends as `FAILED` with the last
error, as before.

The recovery message is for the agent, not the person: the conversation shows the person's
question once, and keeps its message id and the shared state the run started with. When the error
says the request exceeded the context window, Oillamp first asks pi to compact the conversation,
so that the retry starts with a smaller context. Other errors, such as too many images, do not
compact it.

The scenarios use a stand-in for the agent, which fails or answers as the scenario tells it to,
and a stand-in pi that reports those failures as pi does.
''')
@Subject(Lamp)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Recovering_From_Model_Errors_Spec extends Specification {

    @TempDir Path tmp

    def 'A failed model request is retried with the error as an internal prompt, and the run finishes'() {
        reportInfo '''
            Let's consider a person asking the agent to finish a Blender render. On its first request
            to the model service, the conversation carries 20 images, and the service refuses it with
            "request has 20 images, which exceeds the maximum of 16.". Ending the run here would stop
            a task the agent can finish by looking at fewer images on its next request.

            Oillamp reports `Retrying` with the service's error, and sends the agent an internal
            prompt carrying that error so it can adjust its next step. The agent answers on its
            second attempt, and the run finishes. The person still sees their question once, as the
            only `MessageToAgent` in the run and in the conversation.
        '''
        given: 'a new lamp whose agent fails its first request with the image limit error and answers on its second'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                if (attempts.incrementAndGet() == 1)
                    throw new IllegalStateException('deepseek-v4.1-flash-1214 refused the request (400): ' +
                            'OpenAIException - request has 20 images, which exceeds the maximum of 16.')
                'The render is done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Render the Blender scene", recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Render the Blender scene'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s answer on its second attempt'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'The render is done.'
            prompts.size() == 2
            prompts[0] == 'Render the Blender scene'

        and: 'the run reported one `Retrying` with the service\'s error'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries.size() == 1
            retries[0].attempt() == 1
            retries[0].most() == 3
            retries[0].why().contains('request has 20 images')
            retries[0].why().contains('maximum of 16')

        and: 'the agent\'s second prompt carried the error, so the agent could change its approach'
            prompts[1].contains('request has 20 images')
            prompts[1].contains('maximum of 16')

        and: 'the person\'s question appears once, and the recovery prompt is not a `MessageToAgent` in the run or the conversation'
            progress.findAll { it instanceof LampAgentProgress.MessageToAgent }*.text() == ['Render the Blender scene']
            var conversationId = ended.conversation().orElseThrow()
            lamp.conversation(conversationId).orElseThrow().transcript().messages()
                    .findAll { it instanceof LampMessage.ToAgent }*.text() == ['Render the Blender scene']

        cleanup:
            lamp?.close()
    }

    def 'Two failures in a row are both recovered, and the run finishes on its third attempt'() {
        reportInfo '''
            A model service can refuse two requests in a row, for example while it is overloaded. The
            agent still gets a third attempt: after each of the first two failures, Oillamp reports
            `Retrying` and sends the agent an internal prompt with that failure. The third attempt
            succeeds, so the run finishes and the person never has to ask again.
        '''
        given: 'a new lamp whose agent fails its first two requests and answers on its third'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                int attempt = attempts.incrementAndGet()
                if (attempt == 1) throw new IllegalStateException('The model service is overloaded.')
                if (attempt == 2) throw new IllegalStateException('The model service is still overloaded.')
                'Finished on the third attempt.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Finish the task", recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Finish the task'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s third answer'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'Finished on the third attempt.'
            prompts.size() == 3

        and: 'the run reported the first retry and the second retry, each with its failure'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries*.attempt() == [1, 2]
            retries*.most() == [3, 3]
            retries[0].why().contains('The model service is overloaded.')
            retries[1].why().contains('The model service is still overloaded.')

        and: 'each recovery prompt carried the failure that preceded it'
            prompts[1].contains('The model service is overloaded.')
            prompts[2].contains('The model service is still overloaded.')

        cleanup:
            lamp?.close()
    }

    def 'A third failure in a row ends the run as FAILED after exactly three attempts'() {
        reportInfo '''
            When the model service keeps refusing every request, retrying forever would leave the
            person waiting without an answer. After three consecutive failures, Oillamp stops: it
            reports `Retrying` after the first and second failures, then ends the run as `FAILED`
            with the third failure as its answer, and sends no fourth request.
        '''
        given: 'a new lamp whose agent fails every request'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                throw new IllegalStateException('The model service failed on attempt ' + attempts.incrementAndGet() + '.')
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Finish the task", recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Finish the task'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run failed with the third failure, after exactly three requests to the agent'
            ended.outcome() == LampRunOutcome.FAILED
            ended.answer().contains('The model service failed on attempt 3.')
            prompts.size() == 3

        and: 'the run reported a retry after the first and the second failure, and none after the third'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries*.attempt() == [1, 2]
            retries*.most() == [3, 3]
            retries[0].why().contains('The model service failed on attempt 1.')
            retries[1].why().contains('The model service failed on attempt 2.')

        cleanup:
            lamp?.close()
    }

    def 'When oillamp cannot reach a model service on this machine, the run ends at once, without a recovery prompt'() {
        reportInfo '''
            A recovery prompt helps the agent to ask differently. That is no use when no request
            reaches a model, for example because Ollama has ended: Oillamp's model relay then answers
            each request with "oillamp: cannot reach the model service at", the host, and why. pi has
            by then repeated the request several times by itself. So the run ends as `FAILED` with
            that answer, and the agent gets no second prompt.
        '''
        given: 'a new lamp that uses Ollama on this machine, and whose agent fails with the answer of the model relay for a service that is not there'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                throw new IllegalStateException('502 oillamp: cannot reach the model service at 127.0.0.1 — Connection refused')
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()).withModel('qwen3:8b').withModelService(URI.create('http://127.0.0.1:11434/v1')))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Finish the task", recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Finish the task'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run failed with the relay\'s answer, after the person\'s prompt alone'
            ended.outcome() == LampRunOutcome.FAILED
            ended.answer().contains('cannot reach the model service at 127.0.0.1')
            prompts == ['Finish the task']

        and: 'it reported no `Retrying`'
            !progress.any { it instanceof LampAgentProgress.Retrying }

        cleanup:
            lamp?.close()
    }

    def 'When a model service on the web cannot be reached for a moment, the agent is asked again, and the run goes on'() {
        reportInfo '''
            A computer that changes its network, or wakes from sleep, has no connection for some
            seconds. That can be longer than pi goes on repeating a request, but a long task should
            not end over it. So for a service that is not on this machine, a failure to reach it
            counts like any other failed request: the run reports `Retrying`, and the agent is asked
            to continue.
        '''
        given: 'a new lamp that uses Eden AI, which cannot be reached at the first attempt'
            var host = new ScenarioHost(tmp)
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                if (attempts.incrementAndGet() == 1)
                    throw new IllegalStateException('502 oillamp: cannot reach the model service at api.eu.edenai.run — Network is unreachable')
                'The task is done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Finish the task"'
            var ended = lamp.prompt(LampPrompt.fresh('Finish the task'), { }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the answer to the second attempt'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'The task is done.'
            attempts.get() == 2

        cleanup:
            lamp?.close()
    }

    def 'A successful model response between failures resets the count of consecutive failures'() {
        reportInfo '''
            A run can have more than one model request, such as after a tool call. Suppose the first
            request fails, the recovery request succeeds and calls a tool, and the next request fails
            too. The two failures are not consecutive, because a successful model response happened
            between them. Oillamp therefore treats the later failure as the first failure of a new
            streak and reports `Retrying` with attempt 1 again, so the run still gets its full
            recovery budget and finishes.
        '''
        given: 'a new lamp whose agent fails once, then calls a tool and fails again, then answers'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                int attempt = attempts.incrementAndGet()
                if (attempt == 1) throw new IllegalStateException('The first request failed.')
                if (attempt == 2) {
                    agent.callTool('bash', '{"command":"ls"}', 'done')
                    throw new IllegalStateException('The request after the tool call failed.')
                }
                'Recovered after the tool call.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Inspect the folder and finish", recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Inspect the folder and finish'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s final answer'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'Recovered after the tool call.'
            prompts.size() == 3

        and: 'both failures were reported as the first retry of a new streak'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries*.attempt() == [1, 1]
            retries*.most() == [3, 3]
            retries[0].why().contains('The first request failed.')
            retries[1].why().contains('The request after the tool call failed.')

        cleanup:
            lamp?.close()
    }

    def 'A context-length failure compacts the conversation before the recovery prompt'() {
        reportInfo '''
            A conversation that has grown long can exceed the model service's context window. Telling
            the agent to continue would not help, because the next request would carry the same
            oversized history. When the failure says the request exceeded the context length,
            Oillamp first asks pi to compact the conversation, and then sends the recovery prompt.
            The agent therefore starts its retry with a smaller context: the earlier messages are
            no longer in the context, and the run can finish.
        '''
        given: 'a new lamp whose agent answered "Blue." in an earlier conversation, and fails the next question once with a context-length error'
            var host = new ScenarioHost(tmp)
            var priorOnRecovery = new CopyOnWriteArrayList<LampMessage>()
            var failedOnce = new AtomicBoolean()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Name a colour') return 'Blue.'
                if (prompt == 'Name a fruit' && failedOnce.compareAndSet(false, true))
                    throw new IllegalStateException('400: context_length_exceeded: maximum context length is 8192 tokens')
                priorOnRecovery.addAll(agent.priorMessages())
                return 'An apple.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var first = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = lamp.conversationHead(first.conversation().orElseThrow()).orElseThrow()

        when: 'the person asks "Name a fruit" in the same conversation, recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.continueFrom(head, 'Name a fruit'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s answer after the retry'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'An apple.'

        and: 'the run reported a retry naming the context-length failure'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries.size() == 1
            retries[0].attempt() == 1
            retries[0].most() == 3
            retries[0].why().contains('context_length_exceeded')

        and: 'the agent started the recovery with the earlier messages compacted away'
            !priorOnRecovery*.text().contains('Name a colour')
            !priorOnRecovery*.text().contains('Blue.')

        cleanup:
            lamp?.close()
    }

    def 'Other provider wordings for an oversized context also compact before recovery'() {
        reportInfo '''
            A model service need not use the words "context length". Some say the input is too long
            for the requested model, or name a maximum prompt length. Oillamp recognizes these as
            context-length failures too, so the retry starts after compaction rather than with the
            same oversized history.
        '''
        given: 'a new lamp whose agent answered "Blue." in an earlier conversation, and fails the next question once with an oversized-context error'
            var host = new ScenarioHost(tmp)
            var priorOnRecovery = new CopyOnWriteArrayList<LampMessage>()
            var failedOnce = new AtomicBoolean()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Name a colour') return 'Blue.'
                if (prompt == 'Name a fruit' && failedOnce.compareAndSet(false, true))
                    throw new IllegalStateException(error)
                priorOnRecovery.addAll(agent.priorMessages())
                return 'An apple.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var first = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = lamp.conversationHead(first.conversation().orElseThrow()).orElseThrow()

        when: 'the person asks "Name a fruit" in the same conversation, recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.continueFrom(head, 'Name a fruit'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished after the retry'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'An apple.'

        and: 'the run reported a retry naming the oversized-context failure'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries.size() == 1
            retries[0].attempt() == 1
            retries[0].most() == 3
            retries[0].why().contains(error)

        and: 'the agent started the recovery with the earlier messages compacted away'
            !priorOnRecovery*.text().contains('Name a colour')
            !priorOnRecovery*.text().contains('Blue.')

        cleanup:
            lamp?.close()

        where:
            problem                    | error
            'an input that is too long' | '400: Input is too long for requested model'
            'a maximum prompt length'  | '400: maximum prompt length is 8192 but the request contains 10000 tokens'
    }

    def 'An image-limit failure does not compact the conversation before the recovery prompt'() {
        reportInfo '''
            Compaction loses detail, so Oillamp compacts only when the failure says the request
            exceeded the context length. A failure with too many images is about the request's
            images, not its length: the conversation's earlier messages are still useful to the
            agent. When the service refuses 20 images, Oillamp sends the recovery prompt without
            compacting, and the agent still sees the earlier messages on its retry.
        '''
        given: 'a new lamp whose agent answered "Blue." in an earlier conversation, and fails the next question once with an image-limit error'
            var host = new ScenarioHost(tmp)
            var priorOnRecovery = new CopyOnWriteArrayList<LampMessage>()
            var failedOnce = new AtomicBoolean()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Name a colour') return 'Blue.'
                if (prompt == 'Name a fruit' && failedOnce.compareAndSet(false, true))
                    throw new IllegalStateException('400: request has 20 images, which exceeds the maximum of 16.')
                priorOnRecovery.addAll(agent.priorMessages())
                return 'An apple.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var first = lamp.prompt(LampPrompt.fresh('Name a colour'), { LampEvent event -> })
                    .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = lamp.conversationHead(first.conversation().orElseThrow()).orElseThrow()

        when: 'the person asks "Name a fruit" in the same conversation, recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.continueFrom(head, 'Name a fruit'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s answer after the retry'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'An apple.'

        and: 'the run reported a retry naming the image-limit failure'
            var retries = progress.findAll { it instanceof LampAgentProgress.Retrying }
            retries.size() == 1
            retries[0].attempt() == 1
            retries[0].most() == 3
            retries[0].why().contains('request has 20 images')

        and: 'the agent still sees the earlier question and answer when it recovers'
            priorOnRecovery*.text().contains('Name a colour')
            priorOnRecovery*.text().contains('Blue.')

        cleanup:
            lamp?.close()
    }

    def 'Recovery keeps the question\'s message id and the shared state, and adds no visible message to the agent'() {
        reportInfo '''
            A chat window identifies the person's question by the message id it supplied, and the
            agent works with the shared state the question carried. When a model request fails and
            Oillamp recovers, neither may change: the conversation must keep the question under the
            same id and still hold the same state, and the recovery prompt must not appear to the
            person as a second question. The agent sees the shared state unchanged on its recovery
            attempt.
        '''
        given: 'a new lamp whose agent fails its first request and answers on its second'
            var host = new ScenarioHost(tmp)
            var stateOnRecovery = new CopyOnWriteArrayList<String>()
            var attempts = new AtomicInteger()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (attempts.incrementAndGet() == 1) throw new IllegalStateException('The model service is overloaded.')
                agent.sharedState().ifPresent(stateOnRecovery::add)
                return 'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person submits "Render the Blender scene" with message id `question-1` and shared state `{"task":"render"}`, recording the run\'s `RunProgress` events'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var ended = lamp.prompt(LampPrompt.fresh('Render the Blender scene')
                    .withMessageId(new LampId.Message('question-1'))
                    .withState('{"task":"render"}'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run finished with the agent\'s answer'
            ended.outcome() == LampRunOutcome.FINISHED
            ended.answer() == 'Done.'

        and: 'the run reported the question once, under `question-1`'
            progress.findAll { it instanceof LampAgentProgress.MessageToAgent }*.messageId() == [new LampId.Message('question-1')]
            progress.findAll { it instanceof LampAgentProgress.MessageToAgent }*.text() == ['Render the Blender scene']

        and: 'the conversation\'s transcript holds one `ToAgent`, the person\'s question under `question-1`, and no recovery prompt'
            var conversationId = ended.conversation().orElseThrow()
            var questions = lamp.conversation(conversationId).orElseThrow().transcript().messages()
                    .findAll { it instanceof LampMessage.ToAgent }
            questions.size() == 1
            questions[0].id() == new LampId.Message('question-1')
            questions[0].text() == 'Render the Blender scene'

        and: 'the agent saw the same shared state on its recovery attempt, and the conversation head still holds it'
            stateOnRecovery == ['{"task":"render"}']
            lamp.conversationHead(conversationId).orElseThrow().state().orElseThrow() == '{"task":"render"}'

        cleanup:
            lamp?.close()
    }

    def 'Each run gets its own count of three consecutive failures'() {
        reportInfo '''
            A person asks two questions in a row, and the model service fails twice on each question
            before answering on the third attempt. The first run's failures must not count against
            the second run: otherwise the second run would reach three consecutive failures on its
            first failed request and end as `FAILED`. Each run recovers twice, reports its own two
            `Retrying` events, and finishes.
        '''
        given: 'a new lamp whose agent fails twice for each of two questions and answers on the third attempt'
            var host = new ScenarioHost(tmp)
            var prompts = new CopyOnWriteArrayList<String>()
            var failuresLeft = new AtomicInteger(0)
            var currentQuestion = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                if (prompt == 'First task' || prompt == 'Second task') {
                    currentQuestion.clear()
                    currentQuestion << prompt
                    failuresLeft.set(2)
                }
                if (failuresLeft.getAndDecrement() > 0)
                    throw new IllegalStateException('The model service failed for ' + currentQuestion[0] + '.')
                'Finished ' + currentQuestion[0] + '.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "First task", then asks "Second task" in a new conversation, recording each run\'s `RunProgress` events'
            var firstProgress = new CopyOnWriteArrayList<LampAgentProgress>()
            var first = lamp.prompt(LampPrompt.fresh('First task'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) firstProgress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var secondProgress = new CopyOnWriteArrayList<LampAgentProgress>()
            var second = lamp.prompt(LampPrompt.fresh('Second task'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) secondProgress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'both runs finished with their answers'
            first.outcome() == LampRunOutcome.FINISHED
            first.answer() == 'Finished First task.'
            second.outcome() == LampRunOutcome.FINISHED
            second.answer() == 'Finished Second task.'
            prompts.size() == 6

        and: 'each run reported its own two retries'
            firstProgress.findAll { it instanceof LampAgentProgress.Retrying }*.attempt() == [1, 2]
            secondProgress.findAll { it instanceof LampAgentProgress.Retrying }*.attempt() == [1, 2]

        cleanup:
            lamp?.close()
    }
}
