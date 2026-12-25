package gui

import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Lang
import dev.gui.model.ModelLookUp
import dev.gui.model.ModelLookUps
import dev.gui.model.Settings
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title
import sprouts.Tuple

@Title('Looking up the models of every service on its own')
@Narrative('''
Genies asks a model service which models it offers, and shows them in the settings that name
that service. More than one settings can be on show over time: the ones every genie shares,
and the ones of a genie's own model. They may name different services, and each should show
what its own service answered, never what another one did.

So Genies keeps `ModelLookUps`: one answer for each service, a service being a place and the
address it is asked at. An answer is filed under the service that gave it, whenever it arrives.
Answers of services that no settings name any more are dropped.
''')
@Subject([ModelLookUps, ModelLookUp])
class Looking_Up_Models_Per_Service_Spec extends Specification {

    static final String OLLAMA = 'http://127.0.0.1:11434/v1'
    static final String LM_STUDIO = 'http://127.0.0.1:1234/v1'

    Settings local = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
    Settings eden = Settings.defaults()

    def 'Let\'s consider settings that were never asked: they offer nothing, and say nothing'() {
        expect:
            ModelLookUps.NONE.of(local).models().isEmpty()
            ModelLookUps.NONE.of(local).note(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ''
            ModelLookUps.NONE.of(local).state().isEmpty()
    }

    def 'Let\'s consider two services that both answered: each settings shows its own answer'() {
        given:
            var lmStudio = local.withLocal(local.local().withAddress(LM_STUDIO))
            var lookUps = ModelLookUps.NONE
                .with(new ModelLookUp(Settings.Place.THIS_MACHINE, OLLAMA, Tuple.of(String, 'qwen2.5:7b'), Optional.of(new ModelLookUp.State.Answered())))
                .with(new ModelLookUp(Settings.Place.THIS_MACHINE, LM_STUDIO, Tuple.of(String, 'gemma', 'phi'), Optional.of(new ModelLookUp.State.Answered())))

        expect:
            lookUps.of(local).models().toList() == ['qwen2.5:7b']
            lookUps.of(lmStudio).models().toList() == ['gemma', 'phi']
            lookUps.of(eden).models().isEmpty()
    }

    def 'Let\'s consider a service asked again: it keeps what it offered while the answer is awaited'() {
        given:
            var answered = ModelLookUps.NONE.with(
                new ModelLookUp(Settings.Place.THIS_MACHINE, OLLAMA, Tuple.of(String, 'a', 'b'), Optional.of(new ModelLookUp.State.Answered()))
            )

        when:
            var asking = answered.asking(local)

        then:
            asking.of(local).models().toList() == ['a', 'b']
            asking.of(local).note(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Asking for the models…'
    }

    def 'Let\'s consider answers kept only for the services some settings name'() {
        given:
            var lookUps = ModelLookUps.NONE
                .with(new ModelLookUp(Settings.Place.THIS_MACHINE, OLLAMA, Tuple.of(String, 'a'), Optional.of(new ModelLookUp.State.Answered())))
                .with(new ModelLookUp(Settings.Place.EDEN_AI, Settings.EDEN_AI_SERVICE, Tuple.of(String, 'b'), Optional.of(new ModelLookUp.State.Answered())))

        expect:
            lookUps.keeping([local]).found().size() == 1
            lookUps.keeping([local]).of(local).models().toList() == ['a']
            lookUps.keeping([local, eden]) == lookUps
            lookUps.keeping([]).found().isEmpty()
    }

    def 'Let\'s consider the window: a late answer is filed under the service that gave it, and dropped if nobody names it'() {
        given:
            var state = GeniesState.of(Tuple.of(Genie), local, Optional.empty())

        when: 'Eden AI answers, though the settings name this computer'
            var late = state.modelsFound(Settings.Place.EDEN_AI, Settings.EDEN_AI_SERVICE, Tuple.of(String, 'mistral/x'))

        then:
            late.lookUps().found().isEmpty()

        when: 'this computer answers'
            var answered = state.modelsFound(Settings.Place.THIS_MACHINE, OLLAMA, Tuple.of(String, 'qwen2.5:7b'))

        then:
            answered.lookUps().of(answered.settings()).models().toList() == ['qwen2.5:7b']

        when: 'the settings move to Eden AI, and then back'
            var moved = answered.withSettings(answered.settings().withPlace(Settings.Place.EDEN_AI))
            var back = moved.withSettings(moved.settings().withPlace(Settings.Place.THIS_MACHINE))

        then: 'the answer of the service nobody names was dropped'
            moved.lookUps().found().isEmpty()
            back.lookUps().of(back.settings()).models().isEmpty()
    }
}
