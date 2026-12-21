package dev.gui.view

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.Handout
import dev.gui.model.Settings
import oillamp.ScenarioHost
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple
import swingtree.UI

import javax.swing.*
import java.awt.Container
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('The composer stays a readable column in a wide window')
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CenteringTheComposerSpec extends Specification {

    @TempDir Path tmp
    ScenarioHost sandbox
    Genies app
    GeniesView view

    def setup() {
        sandbox = new ScenarioHost(tmp)
        sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
        var juniper = Genie.named('Juniper')
        app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, Genie.asleep(juniper.id(), juniper.name())),
                Settings.defaults(), sandbox.launcher, { Optional.of('sk-key') })
        SwingUtilities.invokeAndWait {
            app.state().update { state ->
                state.withGenie(state.genie().waking().awake().withDraft('Tell me a story')
                    .withHandouts(Tuple.of(Handout.class, new Handout('report.pdf', 12345))))
            }
            view = new GeniesView(app)
        }
    }

    def cleanup() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        if (app != null) assert done.await(30, TimeUnit.SECONDS)
    }

    def 'The composer fills a narrow chat and is centered and capped as the window widens'() {
        reportInfo '''
            The composer stands in a centered column, as wide at most as the conversation's. In
            a narrow window it fills the chat. On a wide or ultrawide desktop the field stays
            under the conversation instead of stretching across the whole panel. The outbox and attachment controls
            remain part of the composer, aligned with it.
        '''
        given: 'the Genies window, laid out without being shown'
            JFrame frame
            SwingUtilities.invokeAndWait {
                frame = new JFrame()
                frame.contentPane.add(view)
                frame.pack()
            }

        expect: 'at each width the composer stays centered in its grid and at most a readable width'
            for (int width : [520, 900, 1300, 1800, 2400].collect { UI.scale(it) }) {
                layoutAt(frame, width)
                var composer = composer()
                var grid = composer.parent
                assert outbox().width == composer.width :
                    "at $width px the outbox is ${outbox().width} px, unlike the ${composer.width} px composer"
                var centre = composer.x + composer.width / 2
                assert Math.abs(centre - grid.width / 2) <= 2 :
                    "at $width px the composer centre $centre is not centered in its ${grid.width} px grid"
                if (width == UI.scale(520)) {
                    assert composer.width >= grid.width - 2 :
                        "at $width px the composer is ${composer.width} px, not filling its ${grid.width} px grid"
                } else {
                    assert composer.width <= UI.scale(780) :
                        "at $width px the composer stretched to ${composer.width} px"
                    assert composer.width >= UI.scale(400) :
                        "at $width px the composer shrank to ${composer.width} px"
                }
            }

        cleanup:
            SwingUtilities.invokeAndWait { frame?.dispose() }
    }

    /// Gives the window `width` and lets its layout settle.
    private void layoutAt(JFrame frame, int width) {
        SwingUtilities.invokeAndWait {
            frame.setSize(width, UI.scale(1000))
            frame.validate()
        }
        3.times {
            Thread.sleep(150)
            SwingUtilities.invokeAndWait { frame.validate() }
        }
    }

    /// The composer card holding the draft text area.
    private JComponent composer() {
        JTextArea area = null
        SwingUtilities.invokeAndWait {
            area = descendants(view).find { it instanceof JTextArea && it.text == 'Tell me a story' } as JTextArea
            if (area == null) throw new AssertionError('the composer text area was not found')
        }
        return SwingUtilities.getAncestorOfClass(JPanel, area) as JComponent
    }

    /// The outbox row holding its label and files, which follows the composer column.
    private JComponent outbox() {
        JLabel label = null
        SwingUtilities.invokeAndWait {
            label = descendants(view).find { it instanceof JLabel && it.text == 'OUTBOX' } as JLabel
            if (label == null) throw new AssertionError('the outbox label was not found')
        }
        return label.parent as JComponent
    }

    private static List descendants(Container parent) {
        parent.components.collectMany { it instanceof Container ? [it] + descendants(it) : [it] }
    }
}
