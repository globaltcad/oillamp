package gui

import dev.cli.LampId
import dev.gui.Genies
import dev.gui.model.ChatAttachment
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.Notice
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.lamp.LampLauncher
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import spock.util.concurrent.PollingConditions
import sprouts.Association
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Sending and reopening chat attachments in Genies')
@Narrative('''
Genies keeps clipboard images and local files in the chat draft until the user sends them.
For each sent attachment, Genies stores a copy in the message folder under `~/inbox/conversations/`
and passes the sandbox file path to the agent in the prompt context. Genies uses the saved
message ID to find the attachments when the user revisits a branch or reopens the conversation.

These scenarios call `Genies.attachImage` and `Genies.attachFile` against a simulated lamp.
They check what Genies exposes to the composer and transcript, what the agent receives, and
what Genies stores in the inbox. They do not test clipboard or drag-and-drop handling in Swing.
''')
@Subject(Genies)
@Timeout(90)
class Attaching_Files_To_A_Message_Spec extends Specification {
    @TempDir Path tmp

    def 'An eight-file draft rejects a ninth file until the user removes an attachment'() {
        reportInfo '''
            Genies limits each message to eight attachments. The draft keeps the first eight
            and signals that it rejected the ninth. Removing an attachment clears the limit
            indicator and lets the user add the rejected file again.
        '''
        given: 'Juniper is awake and the user has nine local files to attach'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var files = (1..9).collect { number -> Files.writeString(tmp.resolve("note-${number}.txt".toString()), "Note $number".toString()) }
            var eventually = new PollingConditions(timeout: 20)
            var draft = { app.state().get().genie().draftImages() }
            var attachmentNames = { draft().items().stream().map { it.attachment().name() }.sorted().toList() }
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }

        when: 'the user adds all nine files to the same draft'
            files.each { app.attachFile(juniper.id(), it) }

        then: 'the draft contains the first eight files and reports that the limit was reached'
            eventually.eventually {
                assert draft().limitReached()
                assert attachmentNames() == (1..8).collect { "note-${it}.txt".toString() }
            }

        when: 'the user removes the first file'
            var first = draft().items().stream().filter { it.attachment().name() == 'note-1.txt' }.findFirst().orElseThrow()
            app.removeAttachment(juniper.id(), first.id())

        then: 'the draft has seven files and no limit notice'
            eventually.eventually {
                assert draft().items().size() == 7
                assert !draft().limitReached()
            }

        when: 'the user adds the ninth file again'
            app.attachFile(juniper.id(), files.last())

        then: 'Genies accepts the file in the freed place'
            eventually.eventually {
                assert attachmentNames() == (2..9).collect { "note-${it}.txt".toString() }
                assert !draft().limitReached()
            }

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'A screenshot stays with its message on a new branch and is removed when the conversation is deleted'() {
        reportInfo '''
            The user sends a screenshot, then returns to Juniper's first answer to send a different
            follow-up with another screenshot. The new branch shares the first message and its
            attachment; the follow-up gets its own message folder in the same conversation folder.
            Genies can recover both previews after restart. Deleting the conversation removes its
            attachment folder without removing a loose file in `~/inbox`.
        '''
        given: 'Juniper is awake, its agent records the context it receives, and the inbox already contains a loose file'
            var host = new ScenarioHost(tmp)
            var seenContext = new CopyOnWriteArrayList<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agentAtWork { String text, agent ->
                    seenContext.add(agent.context().stream().map { it.value() }.toList())
                    "I heard: $text".toString()
                } }
            var juniper = Genie.named('Juniper')
            var shelf = host.home.resolve('genies')
            var app = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var image = new BufferedImage(90, 60, BufferedImage.TYPE_INT_RGB)
            var eventually = new PollingConditions(timeout: 20)
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }
            var lamp = app.lampOf(juniper.id())
            var inbox = Lamp.agentHome(lamp).orElseThrow().resolve('inbox')
            var loose = Files.writeString(inbox.resolve('loose.txt'), 'not a chat attachment')
            var questions = { Genies chat ->
                chat.state().get().genie().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }
            }

        when: 'the user pastes two pictures, removes one, and sends the remaining picture with text'
            app.attachImage(juniper.id(), image)
            app.attachImage(juniper.id(), image)
            eventually.eventually { assert app.state().get().genie().draftImages().items().size() == 2 }
            app.removeAttachment(juniper.id(), app.state().get().genie().draftImages().items().first().id())
            eventually.eventually { assert app.state().get().genie().draftImages().items().size() == 1 }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Compare this screenshot.') } }
            app.send()

        then: 'the first message shows one attachment, and Genies clears the draft images'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                var messages = questions(app)
                assert messages*.text() == ['Compare this screenshot.']
                assert messages.first().attachments()*.name() == ['image-1.png']
                assert app.state().get().genie().draftImages().items().isEmpty()
            }
        and: 'Genies stores the image under the conversation key and message ID, and gives the agent that file path'
            var conversation = Lamp.conversations(lamp).first()
            var group = inbox.resolve('conversations/key_' + conversation.key().orElseThrow().value())
            var id = questions(app).first().ref()
            Files.isRegularFile(group.resolve(id).resolve('image-1.png'))
            conversation.entry(new LampId.Message(id)).isPresent()
            seenContext == [["/home/agent/inbox/conversations/${group.fileName}/$id/image-1.png".toString()]]

        when: 'the user sends a text-only follow-up to Juniper’s first answer'
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('First follow-up.') } }
            app.send()
            eventually.eventually {
                var shown = app.state().get().genie()
                assert shown.transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }.size() == 2
                assert shown.phase() == Genie.Phase.READY
                assert shown.conversations().here().leaf() ==
                    Lamp.conversation(lamp, conversation.id()).orElseThrow().leaf().orElseThrow().value()
            }
        and: 'the user returns to the first answer and sends a different follow-up with a screenshot, creating a branch'
            var firstAnswer = conversation.leaf().orElseThrow().value()
            app.goTo(juniper.id(), conversation.file(), firstAnswer)
            eventually.eventually { assert questions(app)*.ref() == [id] }
            app.attachImage(juniper.id(), image)
            eventually.eventually { assert app.state().get().genie().draftImages().items().size() == 1 }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Different follow-up.') } }
            app.send()

        then: 'the new branch shows the original message with its attachment and the new follow-up with its own attachment'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                var messages = questions(app)
                assert messages*.text() == ['Compare this screenshot.', 'Different follow-up.']
                assert messages.first().ref() == id
                assert messages.first().attachments()*.name() == ['image-1.png']
                assert messages.last().attachments()*.name() == ['image-1.png']
            }
            var forkId = questions(app).last().ref()
            forkId != id
            Files.isRegularFile(group.resolve(forkId).resolve('image-1.png'))

        when: 'the user closes Genies and reopens the branch while Juniper sleeps'
            var closed = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { closed.countDown() }) }
            closed.await(20, TimeUnit.SECONDS)
            var reopened = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                       { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            reopened.goTo(juniper.id(), conversation.file(), forkId)

        then: 'Genies finds a preview for each of the same two message IDs'
            eventually.eventually {
                var messages = questions(reopened)
                assert messages*.ref() == [id, forkId]
                assert messages.every { it.attachments().first() instanceof ChatAttachment.Image }
            }

        when: 'the user deletes this conversation while Juniper sleeps'
            reopened.forget(juniper.id(), conversation.file())

        then: 'Genies removes the conversation and its attachment folder, but leaves the loose inbox file'
            eventually.eventually {
                assert !Files.exists(group)
                assert Lamp.conversation(lamp, conversation.id()).isEmpty()
            }
            Files.readString(loose) == 'not a chat attachment'

        cleanup:
            var runningApp = reopened ?: app
            if (runningApp != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { runningApp.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'A local PNG stays in the draft until the user sends it without text'() {
        reportInfo '''
            The composer uses `Genies.attachFile` to stage a file rather than deliver it to the
            inbox immediately. When the user sends the PNG without text, Genies copies the original
            bytes into the new conversation's attachment folder under the sent message ID.
        '''
        given: 'Juniper is awake and the user has a local file named `My screenshot.png`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var picture = tmp.resolve('My screenshot.png')
            javax.imageio.ImageIO.write(new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB), 'png', picture.toFile())
            var questions = { app.state().get().genie().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU } }
            var eventually = new PollingConditions(timeout: 20)
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }
            var lamp = app.lampOf(juniper.id())
            var inbox = Lamp.agentHome(lamp).orElseThrow().resolve('inbox')

        when: 'the user adds `My screenshot.png` to the draft through `Genies.attachFile`'
            app.attachFile(juniper.id(), picture)

        then: 'the draft shows the original file name and a preview, with neither a loose file nor an attachment folder in the inbox'
            eventually.eventually {
                var image = app.state().get().genie().draftImages().items().first().attachment()
                assert image.name() == 'My screenshot.png'
                assert image instanceof ChatAttachment.Image
            }
            !Files.exists(inbox.resolve('My screenshot.png'))
            !Files.exists(inbox.resolve('conversations'))

        when: 'the user sends the draft without adding text'
            app.send()

        then: 'the sent message names the PNG, and its saved copy matches the local source file byte for byte'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                assert questions().first().attachments()*.name() == ['My screenshot.png']
            }
            var conversation = Lamp.conversations(lamp).first()
            var key = conversation.key().orElseThrow().value()
            var message = questions().first().ref()
            Files.mismatch(picture, inbox.resolve("conversations/key_$key/$message/My screenshot.png".toString())) == -1L
            Files.isRegularFile(picture)

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Genies keeps the draft when a file or symbolic link blocks the attachment upload'() {
        reportInfo '''
            Genies uploads the image before submitting the prompt. A regular file at
            `~/inbox/conversations` prevents Genies from creating the attachment folder. A symbolic
            link at that path must not redirect the upload. After removing both obstructions in
            turn, the user can send the original screenshot without the draft text.
        '''
        given: 'Juniper is awake, but a regular file already occupies `~/inbox/conversations`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }
            var lamp = app.lampOf(juniper.id())
            var inbox = Lamp.agentHome(lamp).orElseThrow().resolve('inbox')
            var obstruction = Files.writeString(inbox.resolve('conversations'), 'a regular file')
            var otherInbox = Files.createDirectory(tmp.resolve('not-the-inbox'))
            var outside = Files.writeString(otherInbox.resolve('keep.txt'), 'not for the agent')

        when: 'the user attaches a pasted image and tries to send it with `Look here.` as the message text'
            app.attachImage(juniper.id(), new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB))
            eventually.eventually { assert app.state().get().genie().draftImages().items().size() == 1 }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Look here.') } }
            app.send()

        then: 'Genies reports the upload failure, creates no conversation, and leaves the text and image ready to send'
            eventually.eventually {
                var shown = app.state().get().genie()
                assert shown.transcript().entries().any { it.notice().orElse(null) instanceof Notice.ChatAttachmentSendFailed }
                assert shown.draft() == 'Look here.'
                assert shown.draftImages().items().size() == 1
                assert shown.canSend()
            }
            Lamp.conversations(lamp).isEmpty()

        when: 'the user retries with a symbolic link to a directory outside the inbox in place of the regular file'
            Files.delete(obstruction)
            Files.createSymbolicLink(obstruction, otherInbox)
            app.send()

        then: 'Genies reports a second failure, adds no files to the linked directory, and leaves the existing file’s contents intact'
            eventually.eventually {
                assert app.state().get().genie().transcript().entries().count {
                    it.notice().orElse(null) instanceof Notice.ChatAttachmentSendFailed
                } == 2
            }
            Files.readString(outside) == 'not for the agent'
            Files.list(otherInbox).withCloseable { it.toList() } == [outside]

        when: 'the user removes the symbolic link, clears the draft text, and sends the image alone'
            Files.delete(obstruction)
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('') } }
            app.send()

        then: 'Genies shows one sent message with the default request to look at the attachments and creates one conversation'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                var messages = app.state().get().genie().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }
                assert messages*.text() == [app.state().get().lang().CHAT().SENT_ATTACHMENTS()]
                assert messages.first().attachments().size() == 1
            }
            Lamp.conversations(lamp).size() == 1

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Genies keeps the draft when an accepted run fails before delivering the message'() {
        reportInfo """
            A lamp can accept a prompt without delivering the message to the agent. Here, an
            unknown model prevents delivery after the file upload. Genies removes the unsent
            message from the transcript and the uploaded copy from the inbox, but keeps the
            draft text and attachment ready to resend.
        """
        given: 'Juniper is awake with a configured model name that differs from the model the service offers'
            var host = new ScenarioHost(tmp)
            var model = 'azure/gpt-6.1-sol'
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .modelsOffered(model).agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults().withModel(model + '-typo'),
                                  host.launcher, { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            var chat = { app.state().get().genie() }
            app.wake(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.READY }
            var inbox = Lamp.agentHome(app.lampOf(juniper.id())).orElseThrow().resolve('inbox')
            var notes = Files.writeString(tmp.resolve('notes.txt'), 'Please keep these notes.')

        and: 'the user drafts `Look at my notes.` and attaches `notes.txt`'
            app.attachFile(juniper.id(), notes)
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Look at my notes.') } }
            eventually.eventually {
                assert chat().draftImages().items().size() == 1
                assert chat().canSend()
            }

        when: 'the user sends the draft, but the accepted run cannot use the configured model'
            app.send()

        then: 'Genies reports the failure, shows no sent user message, and leaves the draft ready to resend'
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert chat().transcript().entries().any { it.notice().orElse(null) instanceof Notice.ChatAttachmentSendFailed }
                assert chat().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }.isEmpty()
                assert chat().draft() == 'Look at my notes.'
                assert chat().draftImages().items()*.attachment()*.name() == ['notes.txt']
                assert chat().canSend()
            }
        and: 'the inbox contains no regular files after the failure'
            Files.walk(inbox).withCloseable { it.noneMatch { file -> Files.isRegularFile(file) } }

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Genies does not replace an earlier question while a follow-up attachment uploads'() {
        reportInfo """
            The user tries to rephrase a saved question while Genies is still uploading an
            attachment for a follow-up. Genies leaves the original question unchanged and
            does not submit the replacement text. After Juniper answers the follow-up,
            Genies marks the original question as editable again.
        """
        given: 'Juniper has answered `My first question.`, and the follow-up is a draft containing only `notes.txt`'
            var host = new ScenarioHost(tmp)
            var heard = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> heard.add(text); "I heard: $text".toString() } }
            var launcher = new HeldFileTransfers(host.launcher)
            var transfer = launcher.holdNextWrite()
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(),
                                  launcher, { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            var chat = { app.state().get().genie() }
            app.wake(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.READY }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('My first question.') } }
            app.send()
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert !chat().transcript().entries().first().ref().isEmpty()
            }
            var first = chat().transcript().entries().first()
            app.attachFile(juniper.id(), Files.writeString(tmp.resolve('notes.txt'), 'Notes for Juniper.'))
            eventually.eventually { assert chat().canSend() }

        when: 'the user sends the draft, then tries to replace the first question with `A different first question.` during the upload'
            app.send()
            transfer.awaitWrite()
            SwingUtilities.invokeAndWait { app.askInstead(first.ref(), 'A different first question.') }

        then: 'the earlier question still has its original text and is not editable'
            !chat().canAskInstead(first)
            chat().transcript().entries().first().text() == 'My first question.'

        when: 'the upload finishes and Juniper answers the attachment message'
            transfer.release()

        then: 'Juniper has received the original question and the default attachment-only request, and the user can edit the original question again'
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert chat().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }.size() == 2
                assert chat().canAskInstead(first)
            }
            heard == ['My first question.', app.state().get().lang().CHAT().SENT_ATTACHMENTS()]

        cleanup:
            transfer?.release()
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'An attachment follow-up sent during the first answer is saved in the same conversation'() {
        reportInfo """
            The user sends a follow-up with `notes.txt` before Juniper finishes the first
            answer in a new chat. The first answer finishes before the test lets the file
            transfer complete. Both questions must end up in one saved conversation, even
            though the conversation was not yet saved when the user sent the follow-up.
        """
        given: 'Juniper is answering `First question.`, and the user has drafted `Read my notes.` with `notes.txt` attached'
            var host = new ScenarioHost(tmp)
            var answering = new CountDownLatch(1)
            var finishFirstAnswer = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text ->
                    if (text == 'First question.') {
                        answering.countDown()
                        if (!finishFirstAnswer.await(20, TimeUnit.SECONDS)) throw new IOException('first answer was not released')
                    }
                    "I heard: $text".toString()
                } }
            var launcher = new HeldFileTransfers(host.launcher)
            var transfer = launcher.holdNextWrite()
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            var chat = { app.state().get().genie() }
            var lamp = app.lampOf(juniper.id())
            app.wake(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.READY }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('First question.') } }
            app.send()
            if (!answering.await(20, TimeUnit.SECONDS)) throw new IOException('first answer did not start')
            app.attachFile(juniper.id(), Files.writeString(tmp.resolve('notes.txt'), 'Notes for Juniper.'))
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Read my notes.') } }
            eventually.eventually { assert chat().canSend() }

        when: 'the user sends the follow-up with the attachment before the first answer finishes'
            app.send()
            eventually.eventually { assert !chat().canSend() }

        and: 'the first answer finishes and Genies shows the saved conversation before the file transfer is released'
            finishFirstAnswer.countDown()
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert !chat().conversations().here().file().isEmpty()
            }
            transfer.awaitWrite()
            transfer.release()

        then: 'both question IDs belong to the same saved conversation and the live follow-up lists `notes.txt`'
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                var conversations = Lamp.conversations(lamp)
                assert conversations.size() == 1
                var questions = chat().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }
                assert questions*.text() == ['First question.', 'Read my notes.']
                assert questions.last().attachments()*.name() == ['notes.txt']
                var conversation = conversations.first()
                assert questions.every { conversation.entry(new LampId.Message(it.ref())).isPresent() }
            }

        when: 'the user leaves and reopens the saved conversation'
            app.startAfresh(juniper.id())
            eventually.eventually { assert chat().transcript().entries().isEmpty() }
            app.goTo(juniper.id(), Lamp.conversations(lamp).first().file(), '')

        then: 'the reopened conversation shows both questions and lists `notes.txt` on the follow-up'
            eventually.eventually {
                var questions = chat().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }
                assert questions*.text() == ['First question.', 'Read my notes.']
                assert questions.last().attachments()*.name() == ['notes.txt']
            }

        cleanup:
            finishFirstAnswer?.countDown()
            transfer?.release()
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Starting a new chat or putting Juniper to sleep cancels the pending send but keeps the draft'() {
        reportInfo """
            The user is sending `Read my notes.` with `notes.txt`, but the file transfer stalls.
            Starting a new chat must not wait for that transfer. The user retries from the new
            chat and puts Juniper to sleep while the second transfer is also stalled. Neither
            attempt delivers the message; the draft survives and no uploaded file remains in
            the inbox after Juniper goes to sleep.
        """
        given: 'Juniper has answered `First question.`, and the next draft contains `Read my notes.` and `notes.txt`'
            var host = new ScenarioHost(tmp)
            var heard = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> heard.add(text); "I heard: $text".toString() } }
            var launcher = new HeldFileTransfers(host.launcher)
            var firstTransfer = launcher.holdNextWrite()
            var secondTransfer = launcher.holdNextWrite()
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 15)
            var chat = { app.state().get().genie() }
            app.wake(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.READY }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('First question.') } }
            app.send()
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert !chat().conversations().here().file().isEmpty()
            }
            app.attachFile(juniper.id(), Files.writeString(tmp.resolve('notes.txt'), 'My notes.'))
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Read my notes.') } }
            eventually.eventually { assert chat().canSend() }

        when: 'the user sends the draft and starts a new chat while the upload is stalled'
            app.send()
            firstTransfer.awaitWrite()
            app.startAfresh(juniper.id())

        then: 'the new chat opens before the transfer is released, and the unsent draft stays available'
            eventually.eventually {
                assert chat().conversations().here().file().isEmpty()
                assert chat().transcript().entries().isEmpty()
                assert chat().draft() == 'Read my notes.'
                assert chat().draftImages().items()*.attachment()*.name() == ['notes.txt']
                assert chat().canSend()
            }

        when: 'the user retries in the new chat and puts Juniper to sleep during the second upload'
            app.send()
            secondTransfer.awaitWrite()
            app.sleep(juniper.id())

        then: 'Juniper goes to sleep before the transfer is released; the draft survives, the inbox has no regular files, and only the first question was delivered'
            eventually.eventually {
                assert chat().phase() == Genie.Phase.ASLEEP
                assert chat().draft() == 'Read my notes.'
                assert chat().draftImages().items().size() == 1
                var inbox = Lamp.agentHome(app.lampOf(juniper.id())).orElseThrow().resolve('inbox')
                assert Files.walk(inbox).withCloseable { it.noneMatch { file -> Files.isRegularFile(file) } }
            }
            heard == ['First question.']
            Lamp.conversations(app.lampOf(juniper.id())).size() == 1

        cleanup:
            firstTransfer?.release()
            secondTransfer?.release()
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'One message carries a Markdown document and a PNG, and both reappear when the conversation is reopened'() {
        reportInfo '''
            The user asks Juniper to compare `Release notes.md` with `Screenshot.png`. Genies
            keeps both files in the draft until sending, then stores exact copies and passes
            their sandbox paths in the prompt context. When the user reopens the conversation,
            Genies restores the file names and the screenshot preview on the original message.
        '''
        given: 'Juniper is awake, and its agent records the file paths it receives in prompt context'
            var host = new ScenarioHost(tmp)
            var pathsSeen = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agentAtWork { String text, agent ->
                    agent.context().each { pathsSeen.addAll(it.value().readLines()) }
                    'I have the notes and the screenshot.'
                } }
            var juniper = Genie.named('Juniper')
            var shelf = host.home.resolve('genies')
            var app = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }

        and: 'the user has a Markdown document and a local PNG screenshot'
            var notes = Files.writeString(tmp.resolve('Release notes.md'), '# Changes\nA new menu.\n')
            var screenshot = tmp.resolve('Screenshot.png')
            javax.imageio.ImageIO.write(new BufferedImage(90, 60, BufferedImage.TYPE_INT_RGB), 'png', screenshot.toFile())
            var lamp = app.lampOf(juniper.id())
            var inbox = Lamp.agentHome(lamp).orElseThrow().resolve('inbox')
            var questions = { Genies chat ->
                chat.state().get().genie().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU }
            }

        when: 'the composer passes both local files to `Genies.attachFile`'
            app.attachFile(juniper.id(), notes)
            app.attachFile(juniper.id(), screenshot)

        then: 'the draft supplies both names and a raster preview only for the screenshot; the inbox stays empty'
            eventually.eventually {
                var attachments = app.state().get().genie().draftImages().items()*.attachment().collectEntries { [(it.name()): it] }
                assert attachments.keySet() == ['Release notes.md', 'Screenshot.png'] as Set
                assert attachments['Release notes.md'] instanceof ChatAttachment.OtherFile
                assert attachments['Screenshot.png'] instanceof ChatAttachment.Image
            }
            Files.list(inbox).withCloseable { it.toList() }.isEmpty()

        when: 'the user asks Juniper to compare the notes and screenshot and sends both attachments'
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Compare the notes with this screenshot.') } }
            app.send()

        then: 'one user message names both files, and the draft no longer holds them'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                assert questions(app)*.text() == ['Compare the notes with this screenshot.']
                assert questions(app).first().attachments()*.name() == ['Release notes.md', 'Screenshot.png']
                assert app.state().get().genie().draftImages().items().isEmpty()
            }

        and: 'the message folder holds byte-for-byte copies at the two paths given to the agent'
            var conversation = Lamp.conversations(lamp).first()
            var messageId = questions(app).first().ref()
            var relative = "conversations/key_${conversation.key().orElseThrow().value()}/$messageId".toString()
            conversation.entry(new LampId.Message(messageId)).isPresent()
            Files.mismatch(notes, inbox.resolve(relative).resolve(notes.fileName)) == -1L
            Files.mismatch(screenshot, inbox.resolve(relative).resolve(screenshot.fileName)) == -1L
            pathsSeen == ["/home/agent/inbox/$relative/Release notes.md", "/home/agent/inbox/$relative/Screenshot.png"]*.toString()

        when: 'the user closes Genies, reopens it, and selects the saved conversation while Juniper sleeps'
            var closed = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { closed.countDown() }) }
            closed.await(20, TimeUnit.SECONDS)
            var reopened = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                       { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            reopened.goTo(juniper.id(), conversation.file(), '')

        then: 'Genies shows both attachments on the original message, including the screenshot preview'
            eventually.eventually {
                assert questions(reopened)*.ref() == [messageId]
                var files = questions(reopened).first().attachments()
                assert files*.name() == ['Release notes.md', 'Screenshot.png']
                assert files.first() instanceof ChatAttachment.OtherFile
                assert files.last() instanceof ChatAttachment.Image
            }

        cleanup:
            var runningApp = reopened ?: app
            if (runningApp != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { runningApp.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Two attachments with the same file name do not overwrite one another'() {
        reportInfo '''
            Two folders each contain `notes.txt`, with different contents. The user sends both
            files without typing a message. Genies adds a suffix to one name in the message
            folder, so both sets of notes have distinct paths and neither local source file changes.
        '''
        given: 'Juniper is awake and the user has two different files named `notes.txt`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> 'I have both files.' } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var first = Files.writeString(Files.createDirectory(tmp.resolve('first')).resolve('notes.txt'), 'First set of notes')
            var second = Files.writeString(Files.createDirectory(tmp.resolve('second')).resolve('notes.txt'), 'Second set of notes')
            var eventually = new PollingConditions(timeout: 20)
            app.wake(juniper.id())
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }
            var lamp = app.lampOf(juniper.id())
            var questions = { app.state().get().genie().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU } }

        when: 'the user attaches both files and presses Send without adding text'
            app.attachFile(juniper.id(), first)
            app.attachFile(juniper.id(), second)
            eventually.eventually { assert app.state().get().genie().draftImages().items().size() == 2 }
            app.send()

        then: 'Genies shows one message with the default request to look at the files and two distinct attachment names'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                assert questions()*.text() == [app.state().get().lang().CHAT().SENT_ATTACHMENTS()]
                assert questions().first().attachments()*.name() == ['notes (2).txt', 'notes.txt']
            }

        and: 'the two saved files contain the two original sets of notes'
            var conversation = Lamp.conversations(lamp).first()
            var relative = "inbox/conversations/key_${conversation.key().orElseThrow().value()}/${questions().first().ref()}".toString()
            var folder = Lamp.agentHome(lamp).orElseThrow().resolve(relative)
            [Files.readString(folder.resolve('notes.txt')), Files.readString(folder.resolve('notes (2).txt'))] as Set ==
                ['First set of notes', 'Second set of notes'] as Set
            Files.readString(first) == 'First set of notes'
            Files.readString(second) == 'Second set of notes'

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    def 'Genies reopens a saved screenshot without listing a symbolic link or named pipe as an attachment'() {
        reportInfo '''
            Genies uses the conversation key and the saved message ID to find attachments on disk.
            In that message folder, `image-1.png` is the screenshot the user sent. A symbolic link
            to the screenshot and a named pipe are not attachments, even if both names end in `.png`.
        '''
        given: 'the user sent `Look at this screenshot.` with a pasted screenshot and put Juniper to sleep after the answer'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            var chat = { app.state().get().genie() }
            var questions = { chat().transcript().entries().retainIf { it.kind() == Entry.Kind.YOU } }
            app.wake(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.READY }
            app.state().update { it.update(juniper.id()) { g -> g.withDraft('Look at this screenshot.') } }
            app.attachImage(juniper.id(), new BufferedImage(90, 60, BufferedImage.TYPE_INT_RGB))
            eventually.eventually { assert chat().draftImages().items().size() == 1 }
            app.send()
            eventually.eventually {
                assert chat().phase() == Genie.Phase.READY
                assert !chat().conversations().here().file().isEmpty()
            }
            app.sleep(juniper.id())
            eventually.eventually { assert chat().phase() == Genie.Phase.ASLEEP }
            var lamp = app.lampOf(juniper.id())
            var conversation = Lamp.conversations(lamp).first()
            var messageId = questions().first().ref()

        and: 'the saved message folder also contains `linked.png`, a link to `image-1.png`, and `pipe.png`, a named pipe with no writer'
            var inbox = Lamp.agentHome(lamp).orElseThrow().resolve('inbox')
            var conversationKey = conversation.key().orElseThrow().value()
            var messageFolder = inbox.resolve("conversations/key_$conversationKey/$messageId".toString())
            Files.createSymbolicLink(messageFolder.resolve('linked.png'), Path.of('image-1.png'))
            var pipe = new ProcessBuilder('mkfifo', messageFolder.resolve('pipe.png').toString()).start()
            if (pipe.waitFor() != 0) throw new IOException('could not create pipe.png')

        when: 'the user starts a new chat, then opens the saved conversation from disk'
            app.startAfresh(juniper.id())
            eventually.eventually { assert chat().transcript().entries().isEmpty() }
            app.goTo(juniper.id(), conversation.file(), '')

        then: 'the same saved message shows `image-1.png` with a preview and no other attachments'
            eventually.eventually {
                assert questions()*.ref() == [messageId]
                assert questions().first().attachments()*.name() == ['image-1.png']
                assert questions().first().attachments().first() instanceof ChatAttachment.Image
            }

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }

    // Stall sandbox stdin at the launcher boundary. Engine launches, empty stdin and reads
    // from the sandbox still use the simulator normally; no assumptions about SSH arguments.
    private static final class HeldFileTransfers implements LampLauncher {
        private final LampLauncher delegate
        private final LinkedBlockingQueue<Hold> writes = new LinkedBlockingQueue<>()

        HeldFileTransfers(LampLauncher delegate) { this.delegate = delegate }

        Hold holdNextWrite() {
            var hold = new Hold()
            writes.add(hold)
            hold
        }

        @Override Process launch(List<String> arguments, Association<String, String> environment) {
            delegate.launch(arguments, environment)
        }

        @Override Process exec(List<String> commandLine) {
            var process = delegate.exec(commandLine)
            var pending = writes
            var stdin = new OutputStream() {
                private final OutputStream destination = process.outputStream
                private boolean firstWrite = true

                @Override void write(int value) {
                    write([(byte) value] as byte[], 0, 1)
                }

                @Override void write(byte[] bytes, int offset, int length) {
                    if (firstWrite && length > 0) {
                        firstWrite = false
                        pending.poll()?.hold()
                    }
                    destination.write(bytes, offset, length)
                }

                @Override void flush() { destination.flush() }
                @Override void close() { destination.close() }
            }
            new Process() {
                @Override OutputStream getOutputStream() { stdin }
                @Override InputStream getInputStream() { process.inputStream }
                @Override InputStream getErrorStream() { process.errorStream }
                @Override int waitFor() { process.waitFor() }
                @Override boolean waitFor(long time, TimeUnit unit) { process.waitFor(time, unit) }
                @Override int exitValue() { process.exitValue() }
                @Override boolean isAlive() { process.isAlive() }
                @Override void destroy() { process.destroy() }
                @Override Process destroyForcibly() { process.destroyForcibly(); this }
            }
        }
    }

    private static final class Hold {
        private final CountDownLatch writing = new CountDownLatch(1)
        private final CountDownLatch released = new CountDownLatch(1)

        void awaitWrite() {
            if (!writing.await(20, TimeUnit.SECONDS)) throw new IOException('no attachment bytes reached the sandbox process')
        }

        void hold() {
            writing.countDown()
            try {
                if (!released.await(35, TimeUnit.SECONDS)) throw new IOException('the attachment transfer was not released')
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt()
                throw new InterruptedIOException('the attachment transfer was cancelled')
            }
        }

        void release() { released.countDown() }
    }
}
