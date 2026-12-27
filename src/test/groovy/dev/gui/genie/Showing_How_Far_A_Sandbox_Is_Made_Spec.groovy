package dev.gui.genie

import dev.cli.LampEvent
import dev.gui.model.Genie
import dev.gui.model.Lang
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Title

@Title('Showing how far a sandbox is made')
@Narrative('''
When the first genie wakes, podman builds the image that every sandbox starts from: Debian with a
desktop, a browser and the programs an agent works with. That takes several minutes. The line under
the genie's name says how far it is, so that the user can tell that it goes on.
''')
class Showing_How_Far_A_Sandbox_Is_Made_Spec extends Specification {

    def 'Each step podman begins is shown under the genie\'s name, and what podman prints during a step is not'() {
        reportInfo """
            Podman prints `STEP 7/23: RUN apt-get install …` as it begins the seventh of 23 steps,
            and then whatever the step prints, which can be hundreds of lines. Oillamp passes each
            line on to Genies. Genies shows the step's number, and keeps showing it until the next
            step begins.
        """
        given: 'two lines podman printed: one that begins a step, and one from within it'
            var begins = new LampEvent.Output('podman build', 'STEP 7/23: RUN apt-get install --yes labwc')
            var within = new LampEvent.Output('podman build', 'Setting up labwc (0.8.3-1) ...')

        expect: 'the first changes what is shown'
            LampLighterImpl.describe(begins).get().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    'making the sandbox, step 7 of 23; this happens once and takes several minutes'

        and: 'the second does not'
            LampLighterImpl.describe(within).isEmpty()
    }
}
