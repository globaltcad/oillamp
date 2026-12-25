package dev.gui.view

import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title

import javax.swing.JFileChooser
import java.nio.file.Files
import java.nio.file.Path

@Title('Saving a file a genie made never replaces another file unasked')
@Narrative('''
A genie hands its user files, which the user saves where they like with a file dialog. The dialog
suggests the file's own name, so the second `report.pdf` a genie makes would land on the first.
Swing's file dialog does not ask about that, so Genies' own does.
''')
@Subject(SaveFileChooser)
class Saving_What_A_Genie_Made_Spec extends Specification {

    @TempDir Path folder

    def 'Choosing #what #outcome'() {
        reportInfo '''
            Only a file that is there needs a question. Where the user would rather keep it, the
            dialog stays open, so that they can type another name instead of starting over.
        '''
        given: 'a folder with a report, and the dialog, with a user who gives one answer'
            Files.writeString(folder.resolve('report.txt'), 'the first report')
            var asked = []
            var chooser = new SaveFileChooser({ dialog, file -> asked << file.name; replace })
            chooser.dialogType = JFileChooser.SAVE_DIALOG
            var approved = false
            chooser.addActionListener { if (it.actionCommand == JFileChooser.APPROVE_SELECTION) approved = true }

        when: 'the user chooses the name and presses "Save"'
            chooser.selectedFile = folder.resolve(name).toFile()
            chooser.approveSelection()

        then: 'they are asked only about a file that is there, and the dialog goes on only if it may'
            asked == questions
            approved == goesOn

        where:
            what                                    | name         | replace || questions      | goesOn | outcome
            'a new name'                            | 'second.txt' | false   || []             | true   | 'saves without a question'
            'a taken name, and to replace the file' | 'report.txt' | true    || ['report.txt'] | true   | 'saves after the question'
            'a taken name, and to keep the file'    | 'report.txt' | false   || ['report.txt'] | false  | 'leaves the dialog open'
    }
}
