package gui

import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Hardware
import dev.gui.model.Lang
import dev.gui.model.OllamaSetup
import dev.gui.model.Settings
import spock.lang.Specification
import sprouts.Tuple

import java.time.Duration

/**
 *  How a new user's genies get a model: the settings welcome them, and Genies sets up Ollama on
 *  their computer, with a model suggested for it.
 *
 *  <p>All of it follows from values: what the computer has, what Genies found, and the settings.
 *  So it is pinned here without a window, without Ollama and without the internet.
 */
class SettingUpAModelSpec extends Specification {

    def 'How large a model is, read from its name, and how it would run here'() {
        reportInfo """
            Let's consider two computers: one with 16 GB of memory and no graphics card a model
            can run on, and one with 32 GB of memory and an NVIDIA GeForce RTX 4070 with 12 GB
            of its own. Without asking anyone, `Hardware.fit` judges a model by what Genies' own
            list knows of it, or else by its name: Ollama names a model by its size, such as
            qwen3:8b for eight billion parameters, and adds q8_0 or fp16 when each takes more bits
            than the five of its usual quantisation.

            A model runs where it fits with the context of a genie: all on the graphics card;
            partly on the card and partly on the processor, when card and memory together hold
            it; on the processor alone; or nowhere well, when it is too large. How quickly it
            answers follows from the gigabytes it reads for each token it writes. A mixture of
            experts, such as qwen3:30b-a3b, reads only the 3 billion parameters of the experts it
            picks, so it keeps a fair pace on the processor that a model of 14 billion
            parameters, which reads all of them, does not.
        """
        given:
            def gigabyte = 1L << 30
            def laptop = new Hardware(16 * gigabyte, Optional.empty())
            def gaming = new Hardware(32 * gigabyte, Optional.of(new Hardware.Graphics('NVIDIA GeForce RTX 4070', 12 * gigabyte)))
        expect:
            laptop.fit(model).runs() == onTheLaptop
            gaming.fit(model).runs() == onTheGamingComputer
            laptop.fit(model).pace() == fairPace
            Math.round(laptop.fit(model).size()) == gigabytes
        where:
            model                     | onTheLaptop                  | onTheGamingComputer                  | fairPace | gigabytes
            'qwen3:4b'                | Hardware.Runs.ON_PROCESSOR   | Hardware.Runs.ON_GRAPHICS            | true     | 2
            'qwen3:8b'                | Hardware.Runs.ON_PROCESSOR   | Hardware.Runs.ON_GRAPHICS            | true     | 5
            'qwen3:8b-q8_0'           | Hardware.Runs.TOO_LARGE      | Hardware.Runs.PARTLY_ON_GRAPHICS     | false    | 8
            'qwen3:14b'               | Hardware.Runs.TOO_LARGE      | Hardware.Runs.PARTLY_ON_GRAPHICS     | false    | 8
            'qwen3:30b-a3b'           | Hardware.Runs.TOO_LARGE      | Hardware.Runs.PARTLY_ON_GRAPHICS     | true     | 17
            'gpt-oss:20b'             | Hardware.Runs.TOO_LARGE      | Hardware.Runs.PARTLY_ON_GRAPHICS     | true     | 12
            'gemma3:270m'             | Hardware.Runs.ON_PROCESSOR   | Hardware.Runs.ON_GRAPHICS            | true     | 0
            'mixtral:8x7b'            | Hardware.Runs.TOO_LARGE      | Hardware.Runs.TOO_LARGE              | false    | 33
            'llama3.2'                | Hardware.Runs.UNKNOWN        | Hardware.Runs.UNKNOWN                | false    | 0
    }

    def 'Genies suggests the best model the computer runs well'() {
        reportInfo """
            Of the models it knows can use tools, as a genie must, Genies suggests the best one
            that runs on the graphics card, which answers far faster; without one that fits there,
            the best that runs at a fair pace on the processor. A large model
            whose every parameter works on each word is passed over on the processor: it would
            fit, but answer too slowly to be of help. With too little memory for any, it
            suggests the smallest.
        """
        given:
            def gigabyte = 1L << 30
            def card = graphics == 0 ? Optional.empty() : Optional.of(new Hardware.Graphics('a card', graphics * gigabyte))
        expect:
            new Hardware(memory * gigabyte, card).suggested() == suggested
        where:
            memory | graphics | suggested
            64     | 0        | 'qwen3:30b-a3b'
            32     | 0        | 'gpt-oss:20b'
            16     | 0        | 'qwen3:8b'
            8      | 0        | 'qwen3:1.7b'
            4      | 0        | 'qwen3:1.7b'
            32     | 12       | 'qwen3:8b'
            32     | 24       | 'gpt-oss:20b'
            64     | 48       | 'qwen3:32b'
    }

    def 'The computer and a model, in words'() {
        reportInfo """
            The settings say what the computer has, and how the model chosen would run on it, so
            the user knows what to expect before a long download.
        """
        given:
            def gigabyte = 1L << 30
            def laptop = new Hardware(16 * gigabyte, Optional.empty())
        expect:
            laptop.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == '16 GB of memory, and no graphics card a model can run on.'
            new Hardware(64 * gigabyte, Optional.of(new Hardware.Graphics('NVIDIA GeForce RTX 4090', 24 * gigabyte))).words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    '64 GB of memory, and the graphics card NVIDIA GeForce RTX 4090 with 24 GB.'
            laptop.words('qwen3:8b', new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'About 4.7 GB to download. It runs on the processor. Its first answer can take several minutes, later ones come sooner.'
            laptop.words('qwen3:14b', new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).startsWith('About 8.1 GB to download. Running, it needs about 13 GB of memory')
            laptop.words('llama3.2', new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Its name does not say how large it is, so Genies cannot tell how well it runs here.'
    }

    def 'Without genies, the window starts with the settings, and without the list of genies'() {
        reportInfo """
            A new user has no genies yet, and their genies need a model before anything else. So
            Genies starts with the settings, which welcome them. The settings show the simple way
            to a model, Ollama set up by Genies, unless the genies use another way already. When
            the last genie is deleted, the window goes back to the settings.
        """
        given:
            def none = Tuple.of(Genie)
            def eden = Settings.defaults()
            def ollama = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
            def genie = Genie.named('Aladdin')
        when:
            def first = GeniesState.of(none, ollama, Optional.empty())
            def again = GeniesState.of(Tuple.of(Genie, genie), eden, Optional.of('sk-env'))
        then:
            first.page() == GeniesState.Page.SETTINGS
            !first.advanced()
            again.page() == GeniesState.Page.CHAT
            again.advanced()
            again.remove(genie.id()).page() == GeniesState.Page.SETTINGS
    }

    def 'What Genies found decides the model wanted at first'() {
        reportInfo """
            Once Genies looked at the computer, the model wanted is the one the genies use, if
            they use Ollama; otherwise the one Genies suggests. A model the user chose meanwhile
            stays chosen. `OllamaSetup.offered` lists the models Ollama has first; Genies' own
            versions of them, named genies/..., are not among them, but the models they were made
            from are. The model Genies suggests for the computer comes next, then the other models
            it knows of, those that answer at a fair pace on this computer before those that would
            be slow: on 64 GB of memory without a graphics card, qwen3:32b and qwen3:14b read too
            many gigabytes for each token.
        """
        given:
            def gigabyte = 1L << 30
            def found = new OllamaSetup.Found('/usr/local/bin/ollama', '0.24.0',
                    Tuple.of(String, 'qwen3:8b', 'genies/qwen3:8b', 'llava:7b'), new Hardware(64 * gigabyte, Optional.empty()), false)
            def eden = Settings.defaults()
            def ollama = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE).withModel('genies/qwen3:8b')
        expect:
            OllamaSetup.NOT_YET.found(found, eden).wanted() == 'qwen3:30b-a3b'
            OllamaSetup.NOT_YET.found(found, ollama).wanted() == 'qwen3:8b'
            OllamaSetup.NOT_YET.withWanted('llava:7b').found(found, ollama).wanted() == 'llava:7b'
            OllamaSetup.NOT_YET.found(found, eden).step() == OllamaSetup.Step.IDLE
            OllamaSetup.NOT_YET.found(found, eden).offered().toList() ==
                    ['qwen3:8b', 'llava:7b', 'qwen3:30b-a3b', 'gpt-oss:20b', 'qwen3:4b', 'qwen3:1.7b', 'qwen3:32b', 'qwen3:14b']
    }

    def 'Before the user gets a model, the settings say how much memory it takes and how much is free'() {
        reportInfo """
            Let's consider a computer with 32 GB of memory, 17 GB of which are free because the user
            has other programs open. Genies suggests models by all the memory a computer has, as
            what is free changes from minute to minute. So that nobody is surprised, it says how
            much `qwen3:8b` takes while it runs, which is more than its download, and how much is
            free now. A model Ollama has already is not said to need a download.
        """
        given: 'the computer, and what Genies found there: Ollama, without a model and with one'
            var gigabyte = 1L << 30
            var computer = new Hardware(32 * gigabyte, Optional.empty(), 17 * gigabyte)
            var english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)
            var advice = { List<String> models ->
                OllamaSetup.NOT_YET.withWanted('qwen3:8b').found(
                        new OllamaSetup.Found('/usr/bin/ollama', '0.40.26', Tuple.of(String, *models), computer, false), Settings.defaults()).advice(english)
            }

        expect: 'the download, the pace and the memory are said before the model is there'
            advice([]) == 'About 4.7 GB to download. It runs on the processor. Its first answer can take several minutes, ' +
                    "later ones come sooner. While it runs, it takes about 8.8 GB of memory; 17 GB are free now."

        and: 'once it is there, no download is'
            advice(['qwen3:8b']).startsWith('It is on this computer already. It runs on the processor.')
    }

    def 'While a model is downloaded, the settings say about how much longer it takes'() {
        reportInfo """
            Let's consider a download of 12 GB that has run for two minutes, in which 4 GB arrived.
            The other 8 GB take twice as long at that pace, so about four minutes are left. In the
            first five seconds, too little has arrived to tell, and only the amount is said.
        """
        given: 'the sizes'
            var gigabyte = 1L << 30
            var english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)

        when: 'two minutes have passed'
            var left = OllamaSetup.left(4 * gigabyte, 8 * gigabyte, Duration.ofMinutes(2))

        then: 'about four minutes are left'
            new OllamaSetup.Says.DownloadingModel('gpt-oss:20b', 4 * gigabyte, 12 * gigabyte, left).words(english) ==
                    'Downloading gpt-oss:20b: 4.0 GB of 12.0 GB, about 4 minutes left.'

        and: 'after two seconds, nothing can be told yet'
            OllamaSetup.left(gigabyte, 11 * gigabyte, Duration.ofSeconds(2)).isEmpty()
    }

    def 'Choosing another model clears away why the last one failed'() {
        reportInfo """
            Let's consider a user who mistyped a model's name. Genies says that Ollama has no such
            model. When the user then picks `qwen3:8b`, that message would look as if it were
            about `qwen3:8b`, so it goes.
        """
        given: 'settings that say why `qwen9` failed'
            var failed = OllamaSetup.NOT_YET.withWanted('qwen9')
                    .at(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(new OllamaSetup.Failure.NoSuchModel('qwen9')))

        expect: 'the message goes with the name'
            failed.withWanted('qwen3:8b').says().isEmpty()
            failed.withWanted('qwen3:8b').step() == OllamaSetup.Step.IDLE

        and: 'it stays for as long as the name does'
            failed.withWanted('qwen9') == failed
    }

    def 'While the settings offer a model, they say which one the genies use until it is set up'() {
        reportInfo """
            Let's consider a user who chooses `gpt-oss:20b` on the settings page. Until they press
            the button that sets it up, their genies go on with the model they have. The settings
            say which one that is, by the name the user knows it by: `genies/qwen3:8b` is Genies' own
            version of `qwen3:8b`. In the advanced settings, the user can also name a model that
            Genies did not make, such as `phi4`. A new user has no model yet, so nothing is said.
        """
        given: 'settings that use Ollama with the model the genies have, and `gpt-oss:20b` chosen'
            var settings = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE).withModel(used)
            var state = GeniesState.of(Tuple.of(Genie), settings, Optional.<String>empty()).withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL))
            var found = new OllamaSetup.Found('/usr/bin/ollama', '0.40.26', Tuple.of(String), new Hardware(32L << 30, Optional.empty()), false)

        expect:
            state.withOllama(state.ollama().withWanted('gpt-oss:20b').found(found, settings)).usedUntilThen() == Optional.ofNullable(said)

        where:
            used              || said
            'genies/qwen3:8b' || 'Until then, your genies use qwen3:8b.'
            'phi4'            || 'Until then, your genies use phi4.'
            ''                || null
    }

    def 'Setting up does only what is left to do'() {
        reportInfo """
            The button that sets up a model says what it will do: install Ollama and get the
            model, only get the model, or only use it, when Ollama has it already. Ollama that
            runs but was installed some other way, such as in a container, is used as it is.
        """
        given:
            def computer = new Hardware(16L << 30, Optional.empty())
            def setup = { String installed, String version, List<String> models ->
                OllamaSetup.NOT_YET.withWanted('qwen3:8b').found(
                        new OllamaSetup.Found(installed, version, Tuple.of(String, *models), computer, false), Settings.defaults())
            }
        expect:
            setup('', '', []).todo(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Install Ollama and get qwen3:8b'
            setup('', '0.24.0', []).todo(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Get qwen3:8b'
            setup('/usr/bin/ollama', '', []).todo(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Get qwen3:8b'
            setup('/usr/bin/ollama', '0.24.0', ['qwen3:8b']).todo(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Use qwen3:8b'
            setup('/usr/bin/ollama', '0.24.0', ['qwen3:latest']).withWanted('qwen3').todo(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Use qwen3'
    }

    def 'Once set up, the genies use the model as Genies prepared it'() {
        reportInfo """
            Genies makes its own version of the model, genies/qwen3:8b, with a context large
            enough for a genie's instructions and its tools' output. The settings then name that
            version, at Ollama's usual address on this computer, and the settings show the model
            is in use.
        """
        given:
            def state = GeniesState.of(Tuple.of(Genie), Settings.defaults(), Optional.empty())
                    .withOllama(OllamaSetup.NOT_YET.withWanted('qwen3:8b').at(OllamaSetup.Step.TRYING, 0, new OllamaSetup.Says.Trying('qwen3:8b')))
        when:
            def ready = state.usingOllama('qwen3:8b')
        then:
            ready.settings().place() == Settings.Place.THIS_MACHINE
            ready.settings().service() == 'http://127.0.0.1:11434/v1'
            ready.settings().model() == 'genies/qwen3:8b'
            ready.settings().usesOllama()
            ready.ollama().inUse(ready.settings())
            ready.ollama().step() == OllamaSetup.Step.IDLE
            !ready.settingsProblem().isPresent()
    }
}
