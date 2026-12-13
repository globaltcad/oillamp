package dev.gui.view

import dev.gui.model.Genie
import dev.gui.model.Transcript
import dev.gui.pi.PiEvent
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title
import sprouts.From
import sprouts.Var

@Title('Grouping what a genie does')
@Narrative('''
A genie that works on a question may call the same tool dozens of times before it answers. Shown
one under the other, those calls push the conversation out of sight. So the chat puts consecutive
calls of one tool into a group, and consecutive thoughts too.

While a group grows it is open, so that the user can watch the genie work. Once the genie goes on
to something else, the group folds into a single line with a count, and makes room for what comes
next. But it must never fold away what the user is looking at: a row they expanded, a place they
scrolled back to, or a match their search took them to. Then it stays open until they fold it.

`GenieStepGroups` decides all this. It is the view model between a genie and the rows of its chat: it
follows the genie, and says which groups there are and which of them are open. So these scenarios
let a genie work, and read the groups, without a window.
''')
@Subject(GenieStepGroups)
class Grouping_What_A_Genie_Does_Spec extends Specification {

    def 'Let\'s consider a genie that looks around with one tool and reads with another: each tool gets a group, and only the growing one is open'() {
        given: 'Robin was asked to tidy up, and the user watches at the end of the chat'
            var robin = Var.of(
                Genie.named('Robin').withPhase(Genie.Phase.WORKING).withTranscript(Transcript.empty().you('Tidy up my notes'))
            )
            var chat = new GenieStepGroups(robin, { false })

        when: 'Robin runs two commands'
            robin.update { it.withTranscript(it.transcript()
                .hear(new PiEvent.ToolStarted('call_1', 'bash', 'ls', 'ls'))
                .hear(new PiEvent.ToolStarted('call_2', 'bash', 'pwd', 'pwd'))
            )}
            var commands = chat.blocks().get().last()

        then: 'both are in one open group, below the question'
            chat.blocks().get().toList().collect { it.entries().size() } == [1, 2]
            chat.open(commands.id()).get()

        when: 'Robin goes on to read a file'
            robin.update { it.withTranscript(it.transcript().hear(new PiEvent.ToolStarted('call_3', 'read', 'notes.md', 'notes.md'))) }

        then: 'the file gets a group of its own, and the commands fold away'
            chat.blocks().get().toList().collect { it.entries().size() } == [1, 2, 1]
            chat.open(chat.blocks().get().last().id()).get()
            !chat.open(commands.id()).get()
    }

    def 'Let\'s consider a user who has #reads while the genie works: the group stays open when the answer begins, until they fold it'() {
        given: 'Robin has run two commands, and the first one printed something'
            var robin = Var.of(
                Genie.named('Robin').withPhase(Genie.Phase.WORKING).withTranscript(
                    Transcript.empty().you('Tidy up my notes')
                        .hear(new PiEvent.ToolStarted('call_1', 'bash', 'ls', 'ls'))
                        .hear(new PiEvent.ToolFinished('call_1', false, 'notes.md'))
                        .hear(new PiEvent.ToolStarted('call_2', 'bash', 'pwd', 'pwd'))
                )
            )
            var chat = new GenieStepGroups(robin, { scrolledBack })
            var commands = chat.blocks().get().last().id()
            var open = chat.open(commands)

        and: 'we note every time the group opens or folds'
            var changes = []
            open.onChange(From.ALL, { changes << it.currentValue().orElseThrow() })

        when: 'the user reads, with the first command expanded or not'
            robin.update { it.withTranscript(new Transcript(
                it.transcript().entries().map { it.ref() == 'call_1' ? it.withExpanded(expanded) : it }
            ))}

        and: 'Robin begins to answer'
            robin.update { it.withTranscript(it.transcript().hear(new PiEvent.Said('All tidy'))) }

        then: 'the group is still open, and did not even start to fold'
            open.get()
            changes == []

        when: 'the user is done reading, and folds it'
            chat.choose(commands, false)

        then:
            !open.get()

        where:
            reads                        | expanded | scrolledBack
            'expanded a command'         | true     | false
            'scrolled back in the chat'  | false    | true
    }

    def 'Let\'s consider a search that goes to a match in a group that still grows: the match stays in sight when the run ends'() {
        given: 'Robin is running commands, so their group is open anyway'
            var robin = Var.of(
                Genie.named('Robin').withPhase(Genie.Phase.WORKING).withTranscript(
                    Transcript.empty().you('Tidy up my notes')
                        .hear(new PiEvent.ToolStarted('call_1', 'bash', 'ls', 'ls'))
                        .hear(new PiEvent.ToolStarted('call_2', 'bash', 'pwd', 'pwd'))
                )
            )
            var chat = new GenieStepGroups(robin, { false })
            var commands = chat.blocks().get().last().id()

        when: 'the search opens the group for its match'
            chat.choose(commands, true)

        and: 'Robin is done'
            robin.update { it.withPhase(Genie.Phase.READY) }

        then:
            chat.open(commands).get()
    }
}
