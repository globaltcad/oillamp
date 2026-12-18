package gui

import dev.gui.genie.Shelf
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Lang
import dev.gui.model.Settings
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title
import sprouts.Tuple

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

@Title('A genie that answers with a model of its own')
@Narrative('''
Genies' settings name one model, which every genie answers with. A genie may use another instead:
its own model, as `Genie.ownModel`, which are `Settings` like the shared ones. Which settings a
genie goes by is `GeniesState.settingsFor`: its own, and the shared ones when it has none.

Genies keeps each genie's own model with the genie, on its shelf, and nowhere in the lamp's
`oillamp.toml`. A lamp that someone else lit and Genies only found has no model of its own: its
configuration names its model.
''')
@Subject([GeniesState, Genie, Shelf])
class Choosing_A_Genies_Own_Model_Spec extends Specification {

    @TempDir Path tmp

    Settings shared = Settings.defaults().withModel('mistral/shared')
    Settings own = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
        .withLocal(new Settings.OnThisMachine('http://127.0.0.1:1234/v1', 'qwen2.5-7b-instruct'))
    Genie jafar = Genie.named('Jafar')
    Genie iago = Genie.named('Iago')

    GeniesState state(Genie... genies) {
        GeniesState.of(Tuple.of(Genie, genies), shared, Optional.of('sk-env'))
    }

    def 'Let\'s consider a genie with no model of its own: it goes by the shared settings'() {
        given:
            var window = state(jafar, iago)

        expect:
            window.settingsFor(jafar) == shared
            window.settingsFor(jafar.id()) == shared
            window.settingsFor(UUID.randomUUID()) == shared
    }

    def 'Let\'s consider Jafar given a model of his own: only he goes by it, until it is taken away'() {
        given:
            var window = state(jafar, iago)

        when:
            var given = window.withOwnModel(jafar.id(), Optional.of(own))

        then:
            given.settingsFor(given.find(jafar.id()).get()) == own
            given.settingsFor(iago.id()) == shared
            given.settings() == shared

        when: 'the shared settings change'
            var changed = given.withSettings(shared.withModel('mistral/other'))

        then: 'his own stay as they were'
            changed.settingsFor(jafar.id()) == own
            changed.settingsFor(iago.id()).model() == 'mistral/other'

        when:
            var taken = given.withOwnModel(jafar.id(), Optional.empty())

        then:
            taken.settingsFor(jafar.id()) == shared
    }

    def 'Let\'s consider a genie switched to its own model: it starts as a copy of the shared one, and keeps what the user changes'() {
        given:
            var window = state(jafar, iago)

        when:
            var given = window.givingAnOwnModel(jafar.id())

        then: 'a copy, in the advanced way, as the shared settings do not use Ollama'
            given.find(jafar.id()).get().ownModel() == Optional.of(shared)
            given.advanced()
            given.settingsFor(iago.id()) == shared

        when: 'the user changes it, and switches to its own model again, as the window may ask twice'
            var changed = given.withOwnModel(jafar.id(), Optional.of(shared.withModel('mistral/mine')))
                               .givingAnOwnModel(jafar.id())

        then:
            changed.settingsFor(jafar.id()).model() == 'mistral/mine'

        and: 'with the shared settings on Ollama, it opens in the simple way'
            var ollama = own.withLocal(new Settings.OnThisMachine(Settings.OLLAMA, 'genies/qwen3:8b'))
            !window.withSettings(ollama).givingAnOwnModel(jafar.id()).advanced()
    }

    def 'Let\'s consider a lamp from elsewhere: it has no model of its own'() {
        given:
            var found = Genie.elsewhere(UUID.randomUUID(), tmp.resolve('lamp'))
            var window = state(jafar, found)

        expect:
            found.withOwnModel(Optional.of(own)).ownModel().isEmpty()
            window.withOwnModel(found.id(), Optional.of(own)).settingsFor(found.id()) == shared
            window.givingAnOwnModel(found.id()) == window
    }

    def 'Let\'s consider a genie there is not: giving it a model changes nothing'() {
        given:
            var window = state(jafar)

        expect:
            window.withOwnModel(UUID.randomUUID(), Optional.of(own)) == window
    }

    def 'Whether a genie can reach its model is judged by the settings it goes by'() {
        given:
            var broken = own.withLocal(new Settings.OnThisMachine('http://127.0.0.1:1234/v1', ''))
            var window = state(jafar, iago).withOwnModel(jafar.id(), Optional.of(broken))

        expect:
            window.settingsProblem(jafar.id()).isPresent()
            window.settingsProblem(jafar.id()).get().contains('Name the model')
            window.settingsProblem(iago.id()).isEmpty()
            window.settingsProblem().isEmpty()
    }

    def 'Ollama is in use when the shared settings use it, or any genie\'s own'() {
        given:
            var ollama = own.withLocal(new Settings.OnThisMachine(Settings.OLLAMA, 'genies/qwen3:8b'))
            var window = state(jafar, iago)

        expect: 'not by the shared settings, nor by a model on another port'
            !window.usesOllama()
            !window.withOwnModel(jafar.id(), Optional.of(own)).usesOllama()

        and: 'by a genie\'s own, whatever the shared ones say'
            window.withOwnModel(jafar.id(), Optional.of(ollama)).usesOllama()
            window.withSettings(ollama).usesOllama()
    }

    def 'Updating Ollama interrupts only the awake genies that use it'() {
        given:
            var ollama = own.withLocal(new Settings.OnThisMachine(Settings.OLLAMA, 'genies/qwen3:8b'))
            var awake = iago.waking().awake()
            var window = state(jafar, awake)

        expect: 'Iago is awake, on a model that is not Ollama'
            !window.updatingOllamaInterrupts()

        and: 'awake on the shared Ollama'
            window.withSettings(ollama).updatingOllamaInterrupts()

        and: 'awake with an Ollama of his own'
            window.withOwnModel(iago.id(), Optional.of(ollama)).updatingOllamaInterrupts()

        and: 'asleep with one, there is nothing to interrupt'
            !window.withOwnModel(jafar.id(), Optional.of(ollama)).updatingOllamaInterrupts()
    }

    def 'A genie\'s own model that names no model takes the first one its service offers'() {
        given:
            var blank = own.withLocal(new Settings.OnThisMachine('http://127.0.0.1:1234/v1', ''))
            var window = state(jafar, iago).withOwnModel(jafar.id(), Optional.of(blank))

        when:
            var found = window.modelsFound(Settings.Place.THIS_MACHINE, 'http://127.0.0.1:1234/v1', Tuple.of(String, 'phi', 'gemma'))

        then:
            found.settingsFor(jafar.id()).model() == 'gemma'
            found.settings() == shared

        and: 'what the service offered is shown for his settings, and not for the shared ones'
            found.lookUps().of(found.settingsFor(jafar.id())).models().toList() == ['gemma', 'phi']
            found.lookUps().of(found.settings()).models().isEmpty()
    }

    def 'What a service offered is kept as long as some genie\'s own model names it'() {
        given:
            var window = state(jafar, iago).withOwnModel(jafar.id(), Optional.of(own))
                .modelsFound(Settings.Place.THIS_MACHINE, 'http://127.0.0.1:1234/v1', Tuple.of(String, 'gemma'))

        expect:
            window.lookUps().found().size() == 1

        when: 'Jafar goes back to the shared settings'
            var taken = window.withOwnModel(jafar.id(), Optional.empty())

        then:
            taken.lookUps().found().isEmpty()

        when: 'or is deleted'
            var deleted = window.remove(jafar.id())

        then:
            deleted.lookUps().found().isEmpty()
    }

    def 'A genie\'s own model is kept on the shelf, with its key, where only this user can read it'() {
        given:
            var shelf = new Shelf(tmp)
            var secret = Settings.defaults().withElsewhere(new Settings.Elsewhere('https://llm.example.com/v1', 'sk-server', 'llama3.3:70b'))
                .withPlace(Settings.Place.ELSEWHERE)

        when:
            shelf.keep(Tuple.of(Genie, jafar.withOwnModel(Optional.of(secret)), iago))
            var found = new Shelf(tmp).genies()

        then:
            found*.name() == ['Jafar', 'Iago']
            found[0].ownModel() == Optional.of(secret)
            found[1].ownModel().isEmpty()
            PosixFilePermissions.toString(Files.getPosixFilePermissions(tmp.resolve('genies.json'))) == 'rw-------'
    }

    def 'A shelf from before genies had models of their own still reads, and none of its genies has one'() {
        given:
            Files.writeString(tmp.resolve('genies.json'), """
                {"genies": [{"id": "${jafar.id()}", "name": "Jafar"}]}
            """)

        when:
            var found = new Shelf(tmp).genies()

        then:
            found*.name() == ['Jafar']
            found[0].ownModel().isEmpty()
    }

    def 'A model of its own that was given up is not on the shelf any more'() {
        given:
            var shelf = new Shelf(tmp)
            shelf.keep(Tuple.of(Genie, jafar.withOwnModel(Optional.of(own))))

        when:
            shelf.keep(Tuple.of(Genie, jafar.withOwnModel(Optional.empty())))

        then:
            new Shelf(tmp).genies()[0].ownModel().isEmpty()
            !Files.readString(tmp.resolve('genies.json')).contains('qwen2.5')
    }

    def 'The model page names the genie, and says which model the app default is, in every language'() {
        expect: 'each language words the page, with the genie\'s name in it'
            Lang.Spoken.values().every { spoken ->
                Lang.Tone.values().every { tone ->
                    var page = new Lang(spoken, tone).MODEL_PART()
                    page.WHICH_MODEL_ANSWERS_WITH('Jafar').contains('Jafar') &&
                    page.ONLY_ANSWERS_WITH_THIS_MODEL('Jafar').contains('Jafar') &&
                    page.THE_APP_DEFAULT_IS('Jafar', 'gpt-6', page.AT_EDEN_AI()).with { text -> text.contains('Jafar') && text.contains('gpt-6') && text.contains(page.AT_EDEN_AI()) } &&
                    !page.APP_DEFAULT().isBlank() && page.APP_DEFAULT() != page.OWN_MODEL()
                }
            }

        and: 'in English, as the user reads it'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).MODEL_PART().THE_APP_DEFAULT_IS('Jafar', 'mistral/shared', new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).MODEL_PART().ON_THE_SERVER_AT('https://llm.example.com/v1')) ==
                'Jafar answers with mistral/shared on the server at https://llm.example.com/v1, as the settings every genie shares say. Change it there.'
    }
}
