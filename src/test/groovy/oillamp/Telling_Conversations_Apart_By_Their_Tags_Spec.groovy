package oillamp

import dev.cli.CliCommand
import dev.cli.LampConversationTags
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

import static dev.cli.LampConversationTags.CHANNEL
import static dev.cli.LampConversationTags.CLIENT
import static dev.cli.LampConversationTags.SOURCE
import static dev.cli.LampConversationTags.SOURCE_GATEWAY

@Title('Telling conversations apart by their tags')
@Narrative('''
An agent has conversations of more than one kind. A person chats with it in a chat app. A job of
the lamp's schedule wakes it at a set time, and each such run is a conversation too. A gateway, a
program that connects the agent to another messaging service such as Signal or WhatsApp, starts a
conversation for each person who writes there. A chat app that lists all of them as the person's
chats soon buries the few the person started among runs and messages they never wrote.

So a conversation has *tags*: pairs of a key and a value, both text, which whoever starts the
conversation gives it, and which it keeps for its life. A conversation has at most 16 tags. A key is
1 to 64 characters of `a`–`z`, `0`–`9`, `.`, `_` and `-`, and begins with a letter. A value is 1 to
256 characters, none of them a control character such as a line break.

Three keys are known to every client, and the values of `source` are the categories a chat app sorts
the conversations into:

| Key | What it says | Values |
|---|---|---|
| `source` | what kind of conversation it is | `chat`: a person writes with the agent in a chat app; `gateway`: a gateway brings it in from another messaging service; `schedule`: the agent began it by itself, at a set time, as a job of the lamp's schedule does |
| `client` | the program that started it, by a short name of its own | such as `natter`, `genies` or `signal-gateway` |
| `channel` | for `source` `gateway`: the service it comes from | such as `signal`, `whatsapp` or `email` |

Any other key, such as `project`, is the client's own. A client takes a `source` it does not know
for "something else", never for an error, and shows a thread without a `source`, such as one from
before tags existed, as a chat.

- A program that holds a lamp gives a new conversation its tags with
  `LampPrompt.withConversationTags`, and reads them with `LampConversation.tags()`.
- An AG-UI client gives a new thread its tags in the `forwardedProps` of the run that starts it, as
  `{"oillamp": {"tags": {…}}}`. A later run in the thread cannot change them. `GET /threads` lists
  each thread with its `tags`, and `GET /threads?tag.<key>=<value>` lists only the threads that
  have that tag.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent. Those about AG-UI
talk to the lamp's AG-UI server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject([LampConversationTags, Lamp])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Telling_Conversations_Apart_By_Their_Tags_Spec extends Specification {

    @TempDir Path tmp

    // ─── the Lamp API ──────────────────────────────────────────────────────────────────────

    def 'A conversation keeps the tags it was started with as it goes on, after a new name, and in the next session'() {
        reportInfo '''
            Let's consider a gateway that brings the agent the messages people write to it on
            Signal. When Anna writes for the first time, the gateway starts a conversation for her,
            with the key `signal-anna` and three tags: `source` `gateway`, `client`
            `signal-gateway` and `channel` `signal`. `LampConversationTags` names the well-known
            keys and values as constants, such as `SOURCE` and `SOURCE_GATEWAY`.

            Tags are given once, when the conversation starts. Anna's next message continues the
            conversation without them, the gateway renames it after her, and the lamp is stopped
            and started again. The conversation keeps its tags as it keeps its key, so it still has
            the same three.
        '''
        given: 'a lamp whose agent answers "Noted."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Noted.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the gateway starts a conversation with Anna\'s first message, the key `signal-anna`, and its three tags'
            var tags = LampConversationTags.of([(SOURCE): SOURCE_GATEWAY, (CLIENT): 'signal-gateway', (CHANNEL): 'signal'])
            var conversation = lamp.prompt(LampPrompt.fresh('Is the shop open on Sunday?')
                    .withConversationKey(new LampId.ConversationKey('signal-anna'))
                    .withConversationTags(tags), { LampEvent event -> }).awaitEnd().conversation().orElseThrow()

        then: 'the conversation has the three tags'
            lamp.conversation(conversation).orElseThrow().tags().asMap() == [source: 'gateway', client: 'signal-gateway', channel: 'signal']

        when: 'Anna\'s next message continues the conversation, and the gateway renames it to "Anna on Signal"'
            lamp.prompt(LampPrompt.in(conversation, 'And on Monday?'), { LampEvent event -> }).awaitEnd()
            lamp.renameConversation(conversation, 'Anna on Signal')

        and: 'the lamp is stopped and started again'
            lamp.close()
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        then: 'the key `signal-anna` finds the conversation with both messages and the new name'
            var found = lamp.conversationWithKey(new LampId.ConversationKey('signal-anna')).orElseThrow()
            found.transcript().messages()*.text() == ['Is the shop open on Sunday?', 'Noted.', 'And on Monday?', 'Noted.']
            found.title() == 'Anna on Signal'

        and: 'it has the tags it was started with, and `get(CHANNEL)` reads one of them'
            found.tags() == tags
            found.tags().get(CHANNEL) == Optional.of('signal')

        cleanup:
            lamp?.close()
    }

    def '`LampConversationTags.of` refuses tags that #how, with an `IllegalArgumentException` that names #named'() {
        reportInfo '''
            Tags are shown in chat apps and sent in URLs, such as `?tag.source=chat`, so their
            rules are strict: at most 16 tags, a key of 1 to 64 characters of `a`–`z`, `0`–`9`,
            `.`, `_` and `-` that begins with a letter, and a value of 1 to 256 characters without
            control characters. A program that breaks them learns it where it makes the tags, from
            the exception's message, before it sends any prompt with them.
        '''
        when: 'tags that #how are made with `LampConversationTags.of`'
            LampConversationTags.of(tags)

        then: 'an `IllegalArgumentException` is thrown, whose message names #named'
            var refused = thrown(IllegalArgumentException)
            refused.message.contains(fragment)

        where:
            how                                          | tags                                                || named                       | fragment
            'are 17'                                     | (1..17).collectEntries { [('tag-' + it): 'x'] }     || 'the limit of 16'             | '16'
            'have an empty key'                          | ['': 'x']                                           || 'the empty key'               | '""'
            'have a key that begins with a digit'        | ['2fa': 'on']                                       || 'the key `2fa`'               | '"2fa"'
            'have a key with a capital letter'           | ['Source': 'chat']                                  || 'the key `Source`'            | '"Source"'
            'have a key with a space'                    | ['my project': 'garden']                            || 'the key `my project`'        | '"my project"'
            'have a key of 65 characters'                | [('k' * 65): 'x']                                   || 'the key'                     | 'k' * 65
            'have an empty value'                        | [source: '']                                        || 'the key `source`'            | '"source"'
            'have a value of 257 characters'             | [project: 'g' * 257]                                || 'the key `project`'           | '"project"'
            'have a value with a line break'             | [project: 'garden\nshed']                           || 'the key `project`'           | '"project"'
    }

    def '`LampConversationTags.of` takes tags at the limits of the rules, and orders them by key'() {
        reportInfo '''
            The rules allow 16 tags, a key of 64 characters that has digits, `.`, `_` and `-` after
            its first letter, and a value of 256 characters with spaces and letters such as `ü`.
            Tags at those limits are taken as they are.

            `asMap()` lists the tags ordered by key, whatever the order they were given in, so that
            the same tags always read the same. `get` reads the value of one key, and is empty for a
            key the tags do not have.
        '''
        given: 'a key of 64 characters, and a value of 256'
            var longKey = 'x' + 'y.z_0-9' * 9
            var longValue = 'ü ' * 128
            assert longKey.length() == 64 && longValue.length() == 256

        when: 'sixteen tags are made: `source`, `channel`, the long key with the long value, and `t1` to `t13`'
            var tags = LampConversationTags.of([source: 'gateway', channel: 'signal', (longKey): longValue]
                    + (1..13).collectEntries { [('t' + it): 'x'] })

        then: 'all sixteen are there, `channel` first and the long key last'
            tags.asMap().size() == 16
            tags.asMap().keySet().first() == 'channel'
            tags.asMap().keySet().last() == longKey

        and: '`get` reads the long value, and nothing for `client`, a key the tags do not have'
            tags.get(longKey) == Optional.of(longValue)
            tags.get('client').isEmpty()
    }

    def '`withConversationTags` is refused on a prompt that continues a conversation, and goes with a conversation key in either order'() {
        reportInfo '''
            A conversation's tags are given once, by the prompt that starts it, as its key is. So
            `LampPrompt.withConversationTags`, like `withConversationKey`, throws an
            `IllegalArgumentException` on a prompt that goes into a conversation that exists, here
            one made with `LampPrompt.in`.

            A prompt that starts a conversation can have both a key and tags. It is the same prompt
            whichever of the two is given first.
        '''
        given: 'the tags `source` `chat` and `client` `natter`'
            var tags = LampConversationTags.of([source: 'chat', client: 'natter'])

        when: '`withConversationTags` is called on a prompt made with `LampPrompt.in`'
            LampPrompt.in(new LampId.Conversation.Full('01a0ec69-de1c-7234-914c-b970a862c13e'), 'x').withConversationTags(tags)

        then: 'an `IllegalArgumentException` is thrown'
            thrown(IllegalArgumentException)

        when: 'a prompt that starts a conversation is given the key `chat-1` and the tags, once in each order'
            var key = new LampId.ConversationKey('chat-1')
            var keyFirst = LampPrompt.fresh('Hello').withConversationKey(key).withConversationTags(tags)
            var tagsFirst = LampPrompt.fresh('Hello').withConversationTags(tags).withConversationKey(key)

        then: 'the two prompts are equal'
            keyFirst == tagsFirst
    }

    // ─── the AG-UI server ──────────────────────────────────────────────────────────────────

    def 'A thread is listed with the tags its first run brought, which are its conversation\'s tags, or with an empty object when it has none'() {
        reportInfo '''
            Let's consider the chat app Natter, which starts a thread with the tags `source` `chat`
            and `client` `natter`. It sends them with the thread's first run, in
            `forwardedProps: {"oillamp": {"tags": {"source": "chat", "client": "natter"}}}`, the
            field AG-UI leaves to an application's own data.

            Every client that lists the threads with `GET /threads` reads them in the thread's
            `tags`. They are the conversation's tags, so a program that holds the lamp reads the
            same in `LampConversation.tags()`.

            Another AG-UI client, which knows nothing of tags, starts a second thread without
            them. A third client sends `"tags": {}`, an empty object, which is no tags either. Both
            threads are listed with an empty object as their `tags`, so a client can read the field
            without first checking that it is there.
        '''
        given: 'a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var natter = new AgUiClient(port, 'first-client-token')
            var other = new AgUiClient(port, 'first-client-token')
            var third = new AgUiClient(port, 'first-client-token')

        when: 'Natter starts `natter-1` with its tags, the other client starts `plain-1` without any, and the third starts `empty-1` with an empty object'
            natter.run([threadId: 'natter-1', runId: 'run-1', forwardedProps: [oillamp: [tags: [source: 'chat', client: 'natter']]],
                        messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])
            other.run([threadId: 'plain-1', runId: 'run-2', messages: [[id: 'user-2', role: 'user', content: 'Sort my photos']]])
            third.run([threadId: 'empty-1', runId: 'run-3', forwardedProps: [oillamp: [tags: [:]]],
                       messages: [[id: 'user-3', role: 'user', content: 'Feed the cat']]])

        then: 'the other client\'s list has Natter\'s tags on `natter-1`, and an empty object on `plain-1` and on `empty-1`'
            other.threads().collectEntries { [it.threadId, it.tags] } ==
                    ['natter-1': [source: 'chat', client: 'natter'], 'plain-1': [:], 'empty-1': [:]]

        and: 'the conversation of `natter-1` has the same tags, and those of `plain-1` and `empty-1` have none'
            lamp.conversationWithKey(new LampId.ConversationKey('natter-1')).orElseThrow().tags().asMap() == [source: 'chat', client: 'natter']
            lamp.conversationWithKey(new LampId.ConversationKey('plain-1')).orElseThrow().tags() == LampConversationTags.none()
            lamp.conversationWithKey(new LampId.ConversationKey('empty-1')).orElseThrow().tags() == LampConversationTags.none()

        cleanup:
            lamp?.close()
    }

    def 'A client lists only the threads that have each tag it names in `?tag.<key>=<value>`'() {
        reportInfo '''
            Let's consider a person's agent with four threads. Two are the person's chats: one they
            started in Natter, and one in the desktop app Genies, which holds the lamp and gives its
            conversation the key `genies-1` and its tags with `LampPrompt.withConversationTags`. Two
            more came in through gateways, one from Signal and one from WhatsApp.

            A chat app that shows the person their chats asks for `GET /threads?tag.source=chat`,
            and gets both chats, whichever program started them. It can show the rest by category,
            such as `?tag.source=gateway`. Each `tag.` parameter narrows the list further:
            `?tag.source=gateway&tag.channel=signal` lists only the threads that have both tags. A
            tag that no thread has, here `project` `garden`, lists no thread at all. So does a tag
            that no thread can have, such as one with the key `Source`, which breaks the rules for
            keys: the server answers it with an empty list, not with an error.
        '''
        given: 'a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        and: 'the person\'s chat `natter-1`, started in Natter'
            client.run([threadId: 'natter-1', runId: 'run-1', forwardedProps: [oillamp: [tags: [source: 'chat', client: 'natter']]],
                        messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])

        and: 'the person\'s chat `genies-1`, started in Genies through the Lamp API'
            lamp.prompt(LampPrompt.fresh('Sort my photos')
                    .withConversationKey(new LampId.ConversationKey('genies-1'))
                    .withConversationTags(LampConversationTags.of([source: 'chat', client: 'genies'])), { LampEvent event -> }).awaitEnd()

        and: 'the threads `signal-anna` and `whatsapp-ben`, started by a Signal gateway and a WhatsApp gateway'
            client.run([threadId: 'signal-anna', runId: 'run-2', forwardedProps: [oillamp: [tags: [source: 'gateway', client: 'signal-gateway', channel: 'signal']]],
                        messages: [[id: 'user-2', role: 'user', content: 'Is the shop open on Sunday?']]])
            client.run([threadId: 'whatsapp-ben', runId: 'run-3', forwardedProps: [oillamp: [tags: [source: 'gateway', client: 'whatsapp-gateway', channel: 'whatsapp']]],
                        messages: [[id: 'user-3', role: 'user', content: 'Can I order a cake?']]])

        expect: 'without a tag, the list has all four threads'
            client.threads()*.threadId as Set == ['natter-1', 'genies-1', 'signal-anna', 'whatsapp-ben'] as Set

        and: '`?tag.source=chat` lists the two chats, from Natter and from Genies'
            client.threadsTagged([source: 'chat'])*.threadId as Set == ['natter-1', 'genies-1'] as Set

        and: '`?tag.source=gateway` lists the two threads from the gateways'
            client.threadsTagged([source: 'gateway'])*.threadId as Set == ['signal-anna', 'whatsapp-ben'] as Set

        and: '`?tag.source=gateway&tag.channel=signal` lists only the thread from Signal, with its tags'
            client.threadsTagged([source: 'gateway', channel: 'signal']).collect { [it.threadId, it.tags] } ==
                    [['signal-anna', [source: 'gateway', client: 'signal-gateway', channel: 'signal']]]

        and: '`?tag.project=garden`, a tag no thread has, lists no thread'
            client.threadsTagged([project: 'garden']).isEmpty()

        and: '`?tag.Source=chat`, with a key that breaks the rules, lists no thread either'
            client.threadsTagged([Source: 'chat']).isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'A job\'s conversation has the tag `source` `schedule`, so that `?tag.source=chat` leaves it out of the person\'s chats'() {
        reportInfo '''
            A *job* wakes the agent at a set time, and each of its runs is a conversation, which
            `GET /threads` lists like any other. No client starts it, so oillamp gives it the tag
            `source` `schedule` itself: `LampConversation.tags()` has it, and so does the thread in
            the list. A chat app that lists only `?tag.source=chat` shows the person their own
            chats, and none of the job's runs.

            In this scenario the job is added at 9:00 for 9:05. The session starts at 9:10, and so
            runs it at once. Then the person starts the chat `natter-1` in Natter.
        '''
        given: 'a lamp that serves AG-UI on this machine, with its schedule on, to which `job-1` was added at 9:00, for 9:05'
            var host = new ScenarioHost(tmp)
            var nine = Instant.parse('2026-09-21T09:00:00Z')
            host.machine { it.reallyRuns('ssh-keygen').clockAt(nine).agent { String prompt -> 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [schedule]
                enabled = true

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            assert host.oillamp.run('agent', host.lampPath().toString(), 'schedule', 'add', '--at', 'in 5m', 'Write the report').succeeded()

        and: 'a session that started at 9:10, in which the agent has run the job'
            host.machine { it.clockAt(nine + Duration.ofMinutes(10)) }
            var ends = new LinkedBlockingQueue<LampEvent.RunFinished>()
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunFinished) ends << event }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var ofTheJob = ends.poll(30, TimeUnit.SECONDS).conversation().orElseThrow()

        and: 'the person\'s chat `natter-1`, started in Natter'
            var client = new AgUiClient(port, 'first-client-token')
            client.run([threadId: 'natter-1', runId: 'run-1', forwardedProps: [oillamp: [tags: [source: 'chat', client: 'natter']]],
                        messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])

        expect: 'the job\'s conversation has the one tag `source` `schedule`'
            lamp.conversation(ofTheJob).orElseThrow().tags().asMap() == [source: 'schedule']

        and: 'the list has the job\'s thread, under its conversation id, with that tag'
            client.threads().find { it.threadId == ofTheJob.value() }.tags == [source: 'schedule']

        and: '`?tag.source=chat` lists only `natter-1`, and `?tag.source=schedule` only the job\'s thread'
            client.threadsTagged([source: 'chat'])*.threadId == ['natter-1']
            client.threadsTagged([source: 'schedule'])*.threadId == [ofTheJob.value()]

        cleanup:
            lamp?.close()
    }

    def 'A later run that brings other tags leaves a thread started with #started as it was'() {
        reportInfo '''
            Tags say how a thread began and who began it, so the run that starts a thread sets its
            tags once. Tags that keep the rules but come with a later run in the same thread are
            passed over, and the server answers that run as any other.

            Let's consider a person who starts `thread-1` on their phone, and goes on with it on
            their laptop in a web chat that sends `source` `chat` and `client` `web-chat` with every
            run. The thread keeps the tags the phone's chat app gave it. A thread the phone started
            without tags, as a client that knows nothing of tags does, has none afterwards either.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers "Done."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var phone = new AgUiClient(port, 'first-client-token')
            var laptop = new AgUiClient(port, 'first-client-token')

        and: 'the thread `thread-1`, which the phone started with #started'
            var first = phone.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: forwardedProps,
                                   messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])

        when: 'the laptop sends the next message in `thread-1`, with the tags `source` `chat` and `client` `web-chat`'
            var next = laptop.run([threadId: 'thread-1', runId: 'run-2', forwardedProps: [oillamp: [tags: [source: 'chat', client: 'web-chat']]],
                                   messages: [[id: 'user-1', role: 'user', content: 'Water the garden'],
                                              [id: first.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: first.text()],
                                              [id: 'user-2', role: 'user', content: 'And the roses?']]])

        then: 'the server answers the run with the agent\'s answer'
            next.status == 200
            next.text() == 'Done.'

        and: 'the list has `thread-1` with #listed'
            laptop.threads().collect { [it.threadId, it.tags] } == [['thread-1', tags]]

        cleanup:
            lamp?.close()

        where:
            started                    | forwardedProps                                        || listed                                       | tags
            'Natter\'s tags'           | [oillamp: [tags: [source: 'chat', client: 'natter']]] || 'Natter\'s tags, `source` `chat` and `client` `natter`' | [source: 'chat', client: 'natter']
            'no tags'                  | [:]                                                   || 'an empty object'                            | [:]
    }

    def 'The server refuses a run whose tags #how with `400`, and starts no thread'() {
        reportInfo '''
            The tags of a run that starts a thread follow the same rules as in the Lamp API: an
            object of at most 16 tags, each key 1 to 64 characters of `a`–`z`, `0`–`9`, `.`, `_` and
            `-` that begins with a letter, and each value text of 1 to 256 characters without control
            characters. A run that would start a thread with tags that break them is refused with
            `400` and a line of text that names what is wrong, before the agent sees the message. No
            thread is started, so the client can send the run again with tags that are right.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes each prompt it receives'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends the first run of `thread-1`, with tags that #how'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [tags: tags]],
                                     messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])

        then: 'the server answers `400` with a reason that names #named, and streams no event'
            answer.status == 400
            answer.text.contains(fragment)
            answer.events.isEmpty()

        and: 'the agent received no prompt, and the list has no thread'
            prompts.isEmpty()
            client.threads().isEmpty()

        cleanup:
            lamp?.close()

        where:
            how                                  | tags                                             || named                | fragment
            'are text, not an object'            | 'chat'                                           || '`tags`'             | 'tags'
            'have a number as a value'           | [source: 5]                                      || 'the key `source`'   | '"source"'
            'have a key with a capital letter'   | [Source: 'chat']                                 || 'the key `Source`'   | '"Source"'
            'have an empty value'                | [source: '']                                     || 'the key `source`'   | '"source"'
            'are 17'                             | (1..17).collectEntries { [('tag-' + it): 'x'] } || 'the limit of 16'    | '16'
    }

    def 'A later run in a tagged thread whose tags break the rules is refused with `400`, and the thread keeps its tags'() {
        reportInfo '''
            The server checks the tags of every run, not only of the run that starts a thread. A
            later run cannot change a thread's tags, but tags that break the rules still show a
            mistake in the client, so the server refuses the run with `400` rather than pass over
            them.

            Let's consider Natter, which started `natter-1` with `source` `chat` and `client`
            `natter`, and then sends the next message with the tag `Client`, whose capital letter
            breaks the rules for keys. The server refuses the run before the agent sees the
            message, and the thread is listed with the tags it was started with.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes each prompt it receives'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var natter = new AgUiClient(port, 'first-client-token')

        and: 'the thread `natter-1`, which Natter started with `source` `chat` and `client` `natter`'
            var first = natter.run([threadId: 'natter-1', runId: 'run-1', forwardedProps: [oillamp: [tags: [source: 'chat', client: 'natter']]],
                                    messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])
            assert prompts.poll(5, TimeUnit.SECONDS) == 'Water the garden'

        when: 'Natter sends the next message in `natter-1`, with the tag `Client` `natter`'
            var answer = natter.run([threadId: 'natter-1', runId: 'run-2', forwardedProps: [oillamp: [tags: [Client: 'natter']]],
                                     messages: [[id: 'user-1', role: 'user', content: 'Water the garden'],
                                                [id: first.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: first.text()],
                                                [id: 'user-2', role: 'user', content: 'And the roses?']]])

        then: 'the server answers `400` with a reason that names the key `Client`, and streams no event'
            answer.status == 400
            answer.text.contains('"Client"')
            answer.events.isEmpty()

        and: 'the agent received no prompt, and the list has `natter-1` with the tags it was started with'
            prompts.isEmpty()
            natter.threads().collect { [it.threadId, it.tags] } == [['natter-1', [source: 'chat', client: 'natter']]]

        cleanup:
            lamp?.close()
    }
}
