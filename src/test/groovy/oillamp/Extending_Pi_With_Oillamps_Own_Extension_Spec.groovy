package oillamp

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path

@Title('Extending pi with oillamp\'s own extension')
@Narrative('''
Oillamp gives the harness pi an extension, `oillamp-conversations.js`. It names the messages pi saves, and
gives the agent the tool `send_file`, with which it puts a file into the conversation.

The scenarios about files elsewhere use a stand-in for pi that does what this extension does. Here the real
extension runs, with Node.js, as in the sandbox. What stands in is pi: a small script that keeps
the commands, tools and event handlers the extension registers, and calls them in the order pi does.
Without Node.js on this machine, these scenarios are skipped.
''')
@Requires({ Spike.run('node', '--version').ok })
class Extending_Pi_With_Oillamps_Own_Extension_Spec extends Specification {

    static final Path EXTENSION = Path.of('src/main/resources/agent/oillamp-conversations.js')

    @TempDir Path temp

    def 'A file the agent sends is copied, and saved with the messages of the run'() {
        reportInfo '''
            Let's consider a person who sends `plan.txt` with the question "Can you draw this?". Oillamp tells the
            extension about it with the command `/oillamp-begin`, right before the question. The agent draws
            `garden plan.png` in its workspace and calls `send_file`.

            The extension puts a copy under `~/.oillamp/files/<hash>/garden plan.png`, so that the
            file stays as it was sent when the agent changes its own. And it adds to the messages what
            oillamp reads from the conversation later: the question as the person wrote it, with its
            file, and the file the agent sent.
        '''
        given: 'the file `garden plan.png` in the agent\'s workspace'
            Files.writeString(workspace().resolve('garden plan.png'), 'a drawing')

        when: 'a run begins with the question, and the agent calls `send_file` with `garden plan.png`'
            var results = pi(
                    [begin: [prefix: 'run-1', questionId: 'user-1', acceptsFiles: true, questionText: 'Can you draw this?',
                             questionFiles: [[id: 'abc/plan.txt', mediaType: 'text/plain']]]],
                    [message: [role: 'user', content: 'Can you draw this?\n\n[The person attached: plan.txt]']],
                    [call: 'send_file', with: [path: 'garden plan.png', title: 'The garden']])
            var sent = results[2].details.oillampFile

        then: 'pi saves the question with its id, the person\'s own words and the attached file'
            results[1].oillampId == 'user-1'
            results[1].oillampText == 'Can you draw this?'
            results[1].oillampFiles == [[id: 'abc/plan.txt', mediaType: 'text/plain']]
            results[1].content == 'Can you draw this?\n\n[The person attached: plan.txt]'

        and: 'the copy is where the result of `send_file` says, as a picture that nobody may write to'
            sent.id ==~ '[0-9a-f]{32}/garden plan\\.png'
            sent.mediaType == 'image/png'
            var copy = home().resolve('.oillamp/files').resolve(sent.id as String)
            Files.readString(copy) == 'a drawing'
            Files.getPosixFilePermissions(copy)*.name().every { it.endsWith('_READ') }

        when: 'pi saves the result of the call as the run\'s second message'
            var saved = pi(
                    [begin: [prefix: 'run-1', acceptsFiles: true]],
                    [message: [role: 'user', content: 'Can you draw this?']],
                    [message: [role: 'toolResult', toolName: 'send_file', isError: false, details: [oillampFile: sent], content: []]])[2]

        then: 'that message has the file, too'
            saved.oillampId == 'run-1-2'
            saved.oillampFiles == [sent]
    }

    def 'The agent has `send_file` from the beginning of a run that accepts files until pi has settled'() {
        reportInfo '''
            A program that cannot receive files does not say `acceptsFiles`, and the agent must not be
            offered the tool then: it would tell the person about a file they never see. One conversation can
            have runs of both kinds, such as when a person goes on with another app.
        '''
        when: 'a run that accepts files begins and settles, and then a run begins that does not accept them'
            var tools = pi(
                    [begin: [prefix: 'run-1', acceptsFiles: true]], [activeTools: true],
                    [settled: true], [activeTools: true],
                    [begin: [prefix: 'run-2']], [activeTools: true])

        then: 'the agent has `send_file` beside pi\'s own tool `bash` only in the first run'
            tools[1] == ['bash', 'send_file']
            tools[3] == ['bash']
            tools[5] == ['bash']
    }

    def '`send_file` fails for #what, says why, and copies nothing'() {
        reportInfo '''
            What `send_file` throws is the agent's answer, so that the agent can do something about it, such
            as pack a directory into an archive. A file may have 64 MiB, because whoever opens it may be on a
            phone. A named pipe has no end, and reading one would keep the run waiting.
        '''
        given: 'the workspace with a directory `photos`, a named pipe `pipe` and a file `film.mp4` of 64 MiB and one byte'
            Files.createDirectory(workspace().resolve('photos'))
            assert Spike.run('mkfifo', workspace().resolve('pipe').toString()).ok
            new RandomAccessFile(workspace().resolve('film.mp4').toFile(), 'rw').withCloseable { it.length = 64L * 1024 * 1024 + 1 }

        when: 'the agent calls `send_file` with the path'
            var result = pi([begin: [prefix: 'run-1', acceptsFiles: true]], [call: 'send_file', with: [path: path]])[1]

        then: 'the call fails with the reason'
            result == [error: reason]

        and: 'the agent\'s home has no copy'
            !Files.exists(home().resolve('.oillamp/files'))

        where:
            what                       | path       | reason
            'a file that is not there' | 'nope.txt' | 'There is no file nope.txt.'
            'a directory'              | 'photos'   | 'photos is a directory. Send a file, such as a zip archive of it.'
            'a named pipe'             | 'pipe'     | 'pipe is not a plain file.'
            'a file over 64 MiB'       | 'film.mp4' | 'film.mp4 is too large to send: it has 67108865 bytes, and 64 MiB is the most.'
    }

    def 'A file of exactly 64 MiB can be sent'() {
        given: 'the file `film.mp4` of 64 MiB in the agent\'s workspace'
            new RandomAccessFile(workspace().resolve('film.mp4').toFile(), 'rw').withCloseable { it.length = 64L * 1024 * 1024 }

        when: 'the agent calls `send_file` with it'
            var sent = pi([begin: [prefix: 'run-1', acceptsFiles: true]], [call: 'send_file', with: [path: 'film.mp4']])[1].details.oillampFile

        then: 'the copy has the same size'
            sent.mediaType == 'video/mp4'
            Files.size(home().resolve('.oillamp/files').resolve(sent.id as String)) == 64L * 1024 * 1024
    }

    def 'The extension continues a failed run with a hidden message that starts a turn'() {
        reportInfo '''
            When a request to the model failed, oillamp asks the extension to continue the run with the
            error. The extension says `oillamp: recovering`, then sends a custom message that is not
            displayed, and that starts a turn, so the person sees no message of theirs.
        '''
        when: 'oillamp sends `/oillamp-recover` with the text'
            var result = pi([recover: [text: 'The last request failed: too many images.']])

        then: 'the extension says it is recovering, and starts a hidden turn with the text'
            result[0].notes.contains('oillamp: recovering')
            result[0].sent.size() == 1
            result[0].sent[0].message.customType == 'oillamp-recovery'
            result[0].sent[0].message.display == false
            result[0].sent[0].message.content == 'The last request failed: too many images.'
            result[0].sent[0].options.triggerTurn == true
    }

    def 'After a model refuses 20 images with a maximum of 16, the next request keeps the newest 16'() {
        reportInfo '''
            Let's consider an agent working on a Blender scene. It has looked at 20 renders, so the
            conversation holds 20 images, and the model service refuses the request: "request has 20
            images, which exceeds the maximum of 16.". Sending the same request again would fail the
            same way.

            The extension hears the failed assistant message and learns that this model accepts at
            most 16 images. Before the next request, its `context` hook replaces the oldest four
            images with a short text note and keeps the newest 16, so the agent still sees the latest
            renders and the request can go through.
        '''
        given: '20 images in the conversation, two in the question and one in each of 18 tool results'
            var messages = [
                    [role: 'user', content: [[type: 'text', text: 'Draw the scene'], picture('render-1'), picture('render-2')]],
                    [role: 'assistant', content: [[type: 'text', text: 'I will look at the renders.']]],
            ]
            for (int n = 3; n <= 20; n++)
                messages << [role: 'toolResult', toolName: 'read', toolCallId: "call-$n", isError: false,
                             content: [[type: 'text', text: "render-${n}.png"], picture("render-$n")]]

        when: 'the extension hears the model refuse 20 images, then prepares the context of the next request'
            var result = pi(
                    [model: [provider: 'edenai', id: 'deepseek-v4.1-flash-1214']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'deepseek-v4.1-flash-1214',
                               errorMessage: 'deepseek-v4.1-flash-1214 refused the request (400): OpenAIException - request has 20 images, which exceeds the maximum of 16.',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'the next request carries 16 images, the newest ones'
            var kept = prepared.collectMany { it.content.findAll { block -> block.type == 'image' } }
            kept.size() == 16
            kept*.data == (5..20).collect { "render-$it" }

        and: 'the four oldest images were replaced with a text note that names the limit, and the surrounding text stayed'
            prepared[0].content[0] == [type: 'text', text: 'Draw the scene']
            prepared[0].content[1].type == 'text'
            prepared[0].content[1].text.contains('16')
            prepared[0].content[1].text.toLowerCase().contains('image')
            var third = prepared.find { it.role == 'toolResult' && it.content[0].text == 'render-3.png' }
            third.content*.type == ['text', 'text']
            third.content[1].text.toLowerCase().contains('image')
            var newest = prepared.find { it.role == 'toolResult' && it.content[0].text == 'render-20.png' }
            newest.content*.type == ['text', 'image']
            newest.content[1].data == 'render-20'
    }

    def 'A model that has never refused an image keeps all 20 images, with no fixed limit'() {
        reportInfo '''
            The image limit must come from the model service, not from a fixed number in Oillamp.
            If a service accepts 200 images, 20 images are fine. No failed request has told the
            extension a limit for this model, so its `context` hook leaves all 20 images in place.
        '''
        when: 'the extension prepares a context of 20 images for a model that has never refused an image'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..20).collect { picture("image-$it") }]]
            var result = pi(
                    [model: [provider: 'edenai', id: 'a-model-that-accepts-200-images']],
                    [context: messages])
            var prepared = result[1] as List

        then: 'all 20 images are still there, and no image was replaced by a note'
            var kept = prepared[0].content.findAll { it.type == 'image' }
            kept.size() == 20
            kept*.data == (1..20).collect { "image-$it" }
            prepared[0].content*.type == ['text'] + (1..20).collect { 'image' }
    }

    def 'The learned limit is the one the service states, not a fixed 16'() {
        reportInfo '''
            The limit in the error is the model's own. When a service refuses 40 images and says the
            maximum is 32, the extension keeps the newest 32 images for that model on the next
            request, rather than assuming the 16 from another model's error.
        '''
        given: 'a context of 40 images'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..40).collect { picture("image-$it") }]]

        when: 'the extension hears a model refuse the request with a maximum of 32 images, then prepares the next context'
            var result = pi(
                    [model: [provider: 'edenai', id: 'model-with-32-images']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'model-with-32-images',
                               errorMessage: 'model-with-32-images refused the request (400): request has 40 images, which exceeds the maximum of 32.',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'the next request keeps the newest 32 images'
            var kept = prepared[0].content.findAll { it.type == 'image' }
            kept.size() == 32
            kept*.data == (9..40).collect { "image-$it" }
    }

    def 'The learned limit belongs to the model that refused the request'() {
        reportInfo '''
            A session can switch models, and another model may accept more images. When model A
            refuses 20 images with a maximum of 16, the extension remembers 16 for model A only. A
            request for model B still carries all 20 images, and a later request for model A keeps
            the newest 16.
        '''
        given: 'a context of 20 images, and a failed request from model A that says the maximum is 16'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..20).collect { picture("image-$it") }]]
            var steps = [
                    [model: [provider: 'edenai', id: 'model-a']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'model-a',
                               errorMessage: 'model-a refused the request (400): request has 20 images, which exceeds the maximum of 16.',
                               content: []]],
                    [model: [provider: 'edenai', id: 'model-b']],
                    [context: messages],
                    [model: [provider: 'edenai', id: 'model-a']],
                    [context: messages],
            ]

        when: 'the extension prepares the next context first for model B and then for model A'
            var result = pi(steps as Map[])

        then: 'model B still receives all 20 images'
            var forB = result[3] as List
            forB[0].content.findAll { it.type == 'image' }*.data == (1..20).collect { "image-$it" }

        and: 'model A receives the newest 16 images'
            var forA = result[5] as List
            forA[0].content.findAll { it.type == 'image' }*.data == (5..20).collect { "image-$it" }
    }

    def 'An error that is not about image count teaches no image limit'() {
        reportInfo '''
            Only an error that says the request has too many images tells the extension an image
            limit. When the model fails with a context-length error instead, the next request still
            carries all 20 images: compaction, not image pruning, is the remedy for that failure.
        '''
        given: 'a context of 20 images'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..20).collect { picture("image-$it") }]]

        when: 'the extension hears a context-length failure, then prepares the next context'
            var result = pi(
                    [model: [provider: 'edenai', id: 'deepseek-v4.1-flash-1214']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'deepseek-v4.1-flash-1214',
                               errorMessage: '400: context_length_exceeded: maximum context length is 8192 tokens',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'all 20 images are still there'
            prepared[0].content.findAll { it.type == 'image' }*.data == (1..20).collect { "image-$it" }
    }

    def 'A known image limit larger than the images at hand leaves the request unchanged'() {
        reportInfo '''
            Once the extension knows a model accepts at most 16 images, a request with only five
            images is already within the limit. The extension leaves those five images and their
            surrounding text as they are, with no omission note.
        '''
        given: 'a context of five images'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..5).collect { picture("image-$it") }]]

        when: 'the extension hears the 16-image limit of the model, then prepares a context of five images'
            var result = pi(
                    [model: [provider: 'edenai', id: 'deepseek-v4.1-flash-1214']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'deepseek-v4.1-flash-1214',
                               errorMessage: 'deepseek-v4.1-flash-1214 refused the request (400): request has 20 images, which exceeds the maximum of 16.',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'all five images stay, and no text note is added'
            prepared[0].content[0] == [type: 'text', text: 'Look at these']
            prepared[0].content*.type == ['text'] + (1..5).collect { 'image' }
            prepared[0].content.findAll { it.type == 'image' }*.data == (1..5).collect { "image-$it" }
    }

    def 'Another way of stating an image limit is learned from the error'() {
        reportInfo '''
            Model services phrase their image limit in different ways. One says the request has 40
            images and that the maximum number of images is 32. The extension learns the stated 32
            and keeps the newest 32 images on the next request, as it does for "maximum of 32".
        '''
        given: 'a context of 40 images'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..40).collect { picture("image-$it") }]]

        when: 'the extension hears an error saying the maximum number of images is 32, then prepares the next context'
            var result = pi(
                    [model: [provider: 'edenai', id: 'model-with-32-images']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'model-with-32-images',
                               errorMessage: 'model-with-32-images refused the request (400): request has 40 images; maximum number of images is 32.',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'the next request keeps the newest 32 images'
            prepared[0].content.findAll { it.type == 'image' }*.data == (9..40).collect { "image-$it" }
    }

    def 'A model name containing "image" does not make a token limit an image limit'() {
        reportInfo '''
            A model can be called `gpt-image-1`. When such a model refuses a request because it
            exceeds a token maximum, that number is a token limit, not an image limit. The
            extension must not prune the conversation's 20 images for that failure.
        '''
        given: 'a context of 20 images'
            var messages = [[role: 'user', content: [[type: 'text', text: 'Look at these']] + (1..20).collect { picture("image-$it") }]]

        when: 'the extension hears gpt-image-1 refuse a request for exceeding a maximum of 8 tokens, then prepares the next context'
            var result = pi(
                    [model: [provider: 'edenai', id: 'gpt-image-1']],
                    [message: [role: 'assistant', stopReason: 'error', provider: 'edenai', model: 'gpt-image-1',
                               errorMessage: 'gpt-image-1 refused the request (400): input exceeds the maximum of 8 tokens.',
                               content: []]],
                    [context: messages])
            var prepared = result[2] as List

        then: 'all 20 images are still there'
            prepared[0].content.findAll { it.type == 'image' }*.data == (1..20).collect { "image-$it" }
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private static Map picture(String data) { [type: 'image', data: data, mimeType: 'image/png'] }

    private Path home() { Files.createDirectories(temp.resolve('home')) }

    private Path workspace() { Files.createDirectories(home().resolve('workspace')) }

    /**
     * Runs the extension in a stand-in for pi that takes `steps` one after another, and returns what each
     * gave: `begin` sends `/oillamp-begin`, `message` starts and ends a message and gives it as pi would save
     * it, `call` calls a tool, `activeTools` lists the tools the agent has, `model` changes the current model,
     * `context` runs the `context` hook for the given messages, `recover` sends `/oillamp-recover`, and
     * `settled` ends the run.
     */
    private List pi(Map... steps) {
        var program = Files.createDirectories(temp.resolve('program'))
        Files.writeString(program.resolve('package.json'), '{"type": "module"}')
        Files.copy(EXTENSION, program.resolve('oillamp-conversations.js'), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        var typebox = Files.createDirectories(program.resolve('node_modules/typebox'))
        Files.writeString(typebox.resolve('package.json'), '{"type": "module", "main": "index.js"}')
        Files.writeString(typebox.resolve('index.js'), 'export const Type = new Proxy({}, { get: () => (schema) => schema ?? {} });')
        Files.writeString(program.resolve('stand-in-pi.js'), STAND_IN)
        var run = Spike.run('env', "HOME=${home()}".toString(), 'node', program.resolve('stand-in-pi.js').toString(),
                workspace().toString(), JsonOutput.toJson(steps))
        assert run.ok, run.describe()
        new JsonSlurper().parseText(run.out) as List
    }

    private static final String STAND_IN = '''
        import extension from "./oillamp-conversations.js";

        const [cwd, steps] = [process.argv[2], JSON.parse(process.argv[3])];
        const commands = {}, tools = {}, handlers = {}, notes = [], sent = [];
        let active = ["bash"];
        await extension({
            registerCommand: (name, command) => { commands[name] = command; },
            registerTool: (tool) => { tools[tool.name] = tool; },
            on: (event, handler) => { (handlers[event] ??= []).push(handler); },
            getAllTools: () => ["bash", ...Object.keys(tools)].map((name) => ({ name })),
            getActiveTools: () => active,
            setActiveTools: (names) => { active = names; },
            appendEntry: () => {},
            sendMessage: (message, options) => { sent.push({ message, options }); },
        });
        const ctx = {
            cwd, model: { provider: "edenai", id: "deepseek-v4.1-flash-1214" },
            waitForIdle: async () => {}, ui: { notify: (note) => notes.push(note) },
            sessionManager: { getEntries: () => [], getBranch: () => [] },
        };
        const fire = async (name, event) => {
            let result;
            for (const handler of handlers[name] ?? []) result = (await handler(event, ctx)) ?? result;
            return result;
        };
        const take = async (step) => {
            if (step.begin) {
                await commands["oillamp-begin"].handler(JSON.stringify(step.begin), ctx);
                if (notes.at(-1) !== "oillamp: began") throw new Error(notes.at(-1));
                return null;
            }
            if (step.message) {
                await fire("message_start", { message: step.message });
                return (await fire("message_end", { message: step.message }))?.message ?? step.message;
            }
            if (step.call) {
                try { return await tools[step.call].execute("call-1", step.with, undefined, undefined, ctx); }
                catch (failed) { return { error: failed.message }; }
            }
            if (step.activeTools) return [...active];
            if (step.model) { ctx.model = step.model; return null; }
            if (step.context) {
                const result = await fire("context", { type: "context", messages: step.context });
                return result?.messages ?? step.context;
            }
            if (step.recover) {
                await commands["oillamp-recover"].handler(JSON.stringify(step.recover), ctx);
                return { notes: [...notes], sent: [...sent] };
            }
            if (step.settled) { await fire("agent_settled", {}); return null; }
            throw new Error("no such step: " + JSON.stringify(step));
        };
        const results = [];
        for (const step of steps) results.push(await take(step));
        console.log(JSON.stringify(results));
    '''.stripIndent()
}
