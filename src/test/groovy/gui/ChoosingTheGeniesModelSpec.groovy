package gui

import dev.gui.Genies
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Lang
import dev.gui.model.Settings
import dev.gui.model.Transcript
import dev.gui.pi.PiEvent
import dev.lamp.Lamp
import dev.cli.CliCommand
import oillamp.ScenarioHost
import sprouts.From
import sprouts.Tuple
import sprouts.Viewable
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout

import javax.swing.SwingUtilities
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Narrative('''
The genies' model: the one in Genies' settings, for every genie and every conversation.

The settings hold one model for all genies, and nothing else decides. Changed while a genie is
awake, it applies to the genie's next message, and the genie's lamp stays lit, so whatever runs
on its desktop goes on. Which model wrote an answer is shown when the user points at the answer.

## What Genies does, and what it leaves to the lamp

Genies uses the Lamp API and nothing else. It does not know that a genie's agent is pi, nor
where pi keeps its settings: the lamp's engine looks after that.

```
 Genies                                   Lamp API                     the lamp's engine
 ──────                                   ────────                     ─────────────────
 a genie wakes:
   Genies.wake ──────────────────────────▶ LampClient.at
                                              .modelService(url)      ─▶ oillamp at <dir> --embedded
                                              .modelKey(key)               --model <id> …
                                              .model(id)                   writes pi's default model
                                              .instructions(text)          and the instructions, and
                                              .start()                     has every run answered by <id>

 the settings' model changes while it is awake, as the user leaves the settings page:
   Genies ───────────────────────────────▶ lamp.useModel(id, key?)   ─▶ oillamp agent <dir> model <id>
                                                                          [--model-key-env …]
                                                                          the next run, and pi's
                                                                          default for new chats
```

`url`, `key` and `id` come from the settings; `text` is the genie's instructions, which tell it
its name and how Genies works. Genies hands a new model to an awake genie's lamp only when the
lamp reaches its models through the service the settings now name: the lamp's model relay sends
every request to the service it was lit with, which may not know a model from another place at
all. A new key for that service goes along with the model (`agent <dir> model <id>
--model-key-env`), and the relay sends it from then on.

## How the scenarios see it

The lamp is oillamp's real engine, in this JVM, on a simulated machine with a stand-in pi that
keeps track of its model as pi does, and writes into each answer which model gave it. What
Genies gave the lamp is read from the engine's command line, as the scenarios' launcher
recorded it; which model wrote an answer, from the chat as Genies shows it.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class ChoosingTheGeniesModelSpec extends Specification {

    /** The model the settings name in most scenarios: one Eden AI offers, as Eden AI names it. */
    static final String GPT = 'azure/gpt-6.1-sol'
    /** Another one, for a genie that answered before the settings changed. */
    static final String DEEPSEEK = 'tensorx/deepseek/deepseek-v4.1-flash'

    /** The settings for each place a model can run, by the place's name in the settings. */
    static final Map<String, Settings> SETTINGS = [
            'Eden AI'                 : Settings.defaults().withModel(GPT),
            'a server elsewhere'      : Settings.defaults().withPlace(Settings.Place.ELSEWHERE)
                    .withElsewhere(new Settings.Elsewhere('https://llm.example.com/v1', '', 'llama3.3:70b')),
            'a server on this machine': Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
                    .withLocal(new Settings.OnThisMachine('http://127.0.0.1:1234/v1', 'qwen2.5-7b-instruct')),
            'Ollama, the simple way'  : Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
                    .withLocal(new Settings.OnThisMachine(Settings.OLLAMA, 'genies/qwen3:8b'))]

    /** Model names a user might enter, by what is special about them. */
    static final Map<String, String> NAMES = [
            'as Eden AI names it'                       : GPT,
            'with a space'                              : 'azure/gpt 6.1',
            'with a non-breaking hyphen from a web page': 'azure/gpt\u20116.1-sol']

    @TempDir Path tmp
    ScenarioHost host
    Genies app
    UUID jafar
    Path lamp
    /** Jafar as Genies' state shows him, kept up to date as the state changes. */
    Genie genie = Genie.named('Jafar')

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'You said: ' + prompt } }
        // Genies opens with Jafar on its shelf, never woken, and a key in its environment.
        jafar = genie.id()
        app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, genie), Settings.defaults(), host.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
        lamp = app.lampOf(jafar)
        Viewable.cast(app.state()).onChange(From.ALL, { it ->
            synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
        })
        SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }
    }

    def cleanup() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    @Rollup
    def 'The model in the settings reaches the genie\'s lamp, wherever the model runs'() {
        reportInfo """
            Whichever way the user reaches a model, the model the settings name is the one the
            genie's lamp is given, as the model server names it, since that is how pi names it
            too: the Eden AI name, the name a server lists, or Genies' own version of an Ollama
            model, which it calls genies/ and the model. pi in the lamp reaches each of them
            through the same provider, so the name is all the lamp needs.
        """
        when: 'Jafar wakes with settings for the place in the row below'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(SETTINGS[where]) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'the genie\'s engine was started with the model the settings name there'
            modelGivenWhenLit() == model

        where:
            where                      || model
            'Eden AI'                  || GPT
            'a server elsewhere'       || 'llama3.3:70b'
            'a server on this machine' || 'qwen2.5-7b-instruct'
            'Ollama, the simple way'   || 'genies/qwen3:8b'
    }

    def 'A model changed while the genie is awake writes its next answer, in the same conversation and in a new one, and the lamp stays lit'() {
        reportInfo """
            The user picks another model in the settings while a genie is awake, and goes on
            chatting where they were. The next answer comes from the new model, though the
            conversation began on the old one, and so does the first answer of a chat the user
            starts afresh. Genies only tells the lamp; the lamp's engine sees to both. The
            genie's lamp is not put out for it: whatever the genie had open on its desktop is
            still there.
        """
        given: 'a genie that answered on DeepSeek'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(DEEPSEEK)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        when: 'the settings change to GPT, as leaving the settings page applies them, and the chat goes on'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and again') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 2 }

        then: 'Genies told the lamp the new model, through the Lamp API'
            host.engines.any { it.arguments == ['agent', lamp.toString(), 'model', GPT, '--embedded'] }

        and: 'GPT wrote the new answer in the same conversation, and pointing at each answer says so'
            Lamp.conversations(lamp).size() == 1
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${DEEPSEEK}", "Written by ${GPT}"]*.toString()

        and: 'the lamp stayed lit'
            host.engines.findAll { it.arguments.first() == 'at' }.size() == 1
            app.desktopOf(jafar).isPresent()

        when: 'the user starts a new chat'
            SwingUtilities.invokeAndWait { app.startAfresh(jafar) }
            waitUntil { answers().isEmpty() }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello again') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        then: 'GPT wrote its first answer'
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${GPT}".toString()]
    }

    def 'Pointing at an answer of a conversation read back from the lamp says which model wrote it'() {
        reportInfo """
            The chat is drawn again from the conversation the lamp keeps, when the genie wakes
            or the user opens a conversation. pi recorded the model with each answer, so each
            answer still says which model wrote it, also in a conversation that changed model.
            The user's own messages say nothing.
        """
        given: 'a conversation answered by DeepSeek, then by GPT'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(DEEPSEEK)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and again') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 2 }

        when: 'the genie sleeps and wakes, and the chat is read back from the lamp'
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withTranscript(Transcript.empty()) } } }
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 2 }

        then: 'each answer names its own model, and the user\'s messages name none'
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${DEEPSEEK}", "Written by ${GPT}"]*.toString()
            genie.transcript().entries().findAll { it.kind() == Entry.Kind.YOU }*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ['', '']
    }

    def 'A model from another place waits until the genie wakes again'() {
        reportInfo """
            An awake genie's lamp sends every request to the service it was lit with. A model
            from another place, such as an Ollama model after switching away from Eden AI, is
            not known there: handed over at once, it would make the next message fail with a
            confusing error. So the genie keeps answering with its old model, and takes all the
            new settings together when it next wakes, as the settings say.
        """
        given: 'a genie awake on Eden AI\'s GPT'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the settings change to Ollama on this computer'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withPlace(Settings.Place.THIS_MACHINE)
                    .withLocal(new Settings.OnThisMachine(Settings.OLLAMA, 'genies/qwen3:8b'))).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        then: 'GPT still answers, and the lamp was not told of the change'
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${GPT}".toString()]
            !host.engines.any { it.arguments.size() > 2 && it.arguments[0] == 'agent' && it.arguments[2] == 'model' }

        when: 'the genie sleeps and wakes with the new settings'
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'its lamp is lit with all of them'
            modelGivenWhenLit() == 'genies/qwen3:8b'
            optionGivenWhenLit('--model-service') == Settings.OLLAMA
    }

    def 'A new key for the same service reaches the awake genie at once, and the lamp stays lit'() {
        reportInfo """
            The user pastes another Eden AI key while a genie is awake, perhaps because the old
            one ran out of credit. They expect the next message to go out with it, as a new model
            does, without the genie's desktop going away. Genies hands the key to the lamp with
            the model, through the Lamp API, in the engine's environment and never as an
            argument; the lamp's relay sends it to the service from then on. Without a new model
            the key still goes, with the model the genie already has.
        """
        given: 'a genie awake on Eden AI\'s GPT'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the user pastes another key, and keeps the model'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withEdenAi(new Settings.EdenAi(Settings.KeySource.ENTERED, 'sk-another-key', GPT))).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            waitUntil { keysHandedOver() == ['sk-another-key'] }

        then: 'the lamp was told the same model with the new key, which is not on its command line'
            var told = host.engines.find { it.environment.containsKey(CliCommand.ModelOverride.KEY_VARIABLE) && it.arguments[0] == 'agent' }
            told.arguments == ['agent', lamp.toString(), 'model', GPT, '--model-key-env', CliCommand.ModelOverride.KEY_VARIABLE, '--embedded']
            !told.arguments.any { it.contains('sk-another-key') }

        when: 'the user then picks DeepSeek with that key, and the chat goes on'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withEdenAi(new Settings.EdenAi(Settings.KeySource.ENTERED, 'sk-another-key', DEEPSEEK))).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        then: 'DeepSeek answers; the key was handed over only once, and the lamp stayed lit'
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${DEEPSEEK}".toString()]
            keysHandedOver() == ['sk-another-key']
            host.engines.findAll { it.arguments.first() == 'at' }.size() == 1
            app.desktopOf(jafar).isPresent()
    }

    def 'A genie that kept running while Genies was closed keeps its model until it wakes again'() {
        reportInfo """
            Genies finds a genie it left running when it opens again, and joins its lamp. Which
            service and key that lamp was lit with, Genies cannot know: the settings may have
            changed while it was closed. Handing the lamp a model that its service may not have
            could break the genie's next message, so the joined genie keeps the model it was lit
            with, and takes the settings' model when it next wakes.
        """
        given: 'a genie on DeepSeek, left running as Genies closed'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(DEEPSEEK)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            var closedDown = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closedDown.countDown() }) }
            assert closedDown.await(1, TimeUnit.MINUTES)

        when: 'Genies opens again with GPT in its settings, joins the genie, the user leaves the settings page, and asks something'
            genie = Genie.named('Jafar')
            app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, app.state().get().find(jafar).orElseThrow()), Settings.defaults().withModel(GPT), host.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            Viewable.cast(app.state()).onChange(From.ALL, { it ->
                synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
            })
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        then: 'DeepSeek answered'
            answers()*.writtenBy(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ["Written by ${DEEPSEEK}".toString()]
    }

    def 'When the model service refuses a request, the chat says which model it refused it for'() {
        reportInfo """
            A service may refuse a request for one model and take the same request for another,
            as Eden AI did for a DeepSeek model with a reasoning setting it stopped accepting.
            Naming the model tells the user what to change. Without a known model, the chat says
            what it said before.
        """
        given: 'what Eden AI answered when it refused the DeepSeek model'
            var refusal = '400: {"message":"OpenAIException - Invalid request","type":"invalid_request_error","param":null,"code":"invalid_parameter"}'

        expect: 'as the answer fails'
            Transcript.empty().you('hi').hear(new PiEvent.Answered('', refusal, 0, DEEPSEEK)).entries().last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    "${DEEPSEEK} refused the request (400): OpenAIException - Invalid request.".toString()

        and: 'read back from the conversation'
            Transcript.empty().hear(new PiEvent.History(Tuple.of(PiEvent.History.Line,
                    new PiEvent.History.Line(true, 'hi', 'q1', false, false, ''),
                    new PiEvent.History.Line(false, refusal, 'a1', false, true, DEEPSEEK)), 'a1')).entries().last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    "${DEEPSEEK} refused the request (400): OpenAIException - Invalid request.".toString()

        and: 'with no model known'
            Transcript.empty().you('hi').hear(new PiEvent.Answered('', refusal, 0, '')).entries().last().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    'The model service refused the request (400): OpenAIException - Invalid request.'
    }

    def 'A message whose run fails before pi is given it, as on a model the service does not offer, is marked as not delivered in the chat'() {
        reportInfo """
            Let's consider a user whose settings name a model the model service does not offer,
            here because of a typo. They write to the genie, and the run fails when pi cannot
            switch to that model, before pi is given the message, so the message never enters the
            genie's conversation. The chat still shows the message, and after it a notice that it
            did not reach the genie: otherwise the user would take the genie's next answer as one
            that knows of it. Genies tells by looking for the message in the conversation pi
            saved. Then the user fixes the model and writes again; that message reaches the genie,
            and gets no such notice.
        """
        given: 'a model service that offers GPT only, and a genie woken with settings that misspell GPT'
            host.machine { it.modelsOffered(GPT) }
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT + '-typo')) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the user writes to the genie'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }

        then: 'the chat shows the message, followed by the notice that it was not delivered'
            waitUntil { genie.phase() == Genie.Phase.READY && whatTheChatSays() == ['you: hello', 'not delivered'] }

        when: 'the user changes the settings to GPT, and writes again'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel(GPT)).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft(':)') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && answers().size() == 1 }

        then: 'the genie answered the new message, and the chat holds no second not-delivered notice'
            whatTheChatSays() == ['you: hello', 'not delivered', 'you: :)', 'genie: You said: :)']
    }

    def 'While genies are awake, the settings say calmly what reaches them now and what later'() {
        reportInfo """
            A new model or key reaches awake genies at once. A new place or address needs the
            genie's lamp to be lit again, which would end what runs on its desktop, so Genies
            does not do that by itself; the settings say it happens when a genie next wakes.
            With every genie asleep there is nothing to say.
        """
        given: 'one genie asleep, and one awake'
            var asleep = Genie.named('Jafar')
            var awake = Genie.named('Iago').waking().awake()

        expect: 'nothing to say with every genie asleep, and one calm line once one is awake'
            GeniesState.of(Tuple.of(Genie, asleep), Settings.defaults(), Optional.empty()).noteForAwakeGenies().isEmpty()
            GeniesState.of(Tuple.of(Genie, asleep, awake), Settings.defaults(), Optional.empty()).noteForAwakeGenies() ==
                    Optional.of('Genies that are awake answer with a new model or key from their next message on. ' +
                                'A new place or address reaches them when they next wake, and so does ' +
                                'everything for a genie that kept running while Genies was closed.')
    }

    @Rollup
    def 'A model name that no service could have is pointed out in the settings'() {
        reportInfo """
            A name with a space, or a character pasted along from a web page such as a
            non-breaking hyphen, would fail every message. The settings say so before a genie
            wakes with it.
        """
        expect: 'the settings point at the name the row below describes, or not'
            Settings.defaults().withModel(NAMES[name]).problem(Optional.of('sk-key'), new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).SETTINGS_PAGE()).orElse('').contains("A model's name has no spaces") == pointedOut

        where:
            name                                       || pointedOut
            'as Eden AI names it'                      || false
            'with a space'                             || true
            'with a non-breaking hyphen from a web page' || true
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** The user's messages, the genie's answers, and each notice that a message was not delivered, in the chat's order. */
    private List<String> whatTheChatSays() {
        genie.transcript().entries().collect { Entry entry ->
            entry.kind() == Entry.Kind.YOU ? "you: ${entry.text()}".toString()
          : entry.kind() == Entry.Kind.GENIE && !entry.isWriting() ? "genie: ${entry.text()}".toString()
          : entry.notice().filter { it instanceof dev.gui.model.Notice.NotDelivered }.isPresent() ? 'not delivered'
          : null
        }.findAll { it != null }
    }

    private List<Entry> answers() {
        genie.transcript().entries().findAll { it.kind() == Entry.Kind.GENIE && !it.isWriting() }
    }

    /** The model the genie's lamp was last lit with, from its engine's command line. */
    private String modelGivenWhenLit() { optionGivenWhenLit('--model') }

    /** The value of {@code option} on the command line of the engine that last lit the genie's lamp. */
    private String optionGivenWhenLit(String option) {
        var arguments = host.engines.findAll { it.arguments.first() == 'at' }.last().arguments
        arguments[arguments.indexOf(option) + 1]
    }

    /** The keys Genies handed to the lit lamp with `agent <dir> model`, in order. */
    private List<String> keysHandedOver() {
        host.engines.findAll { it.arguments[0] == 'agent' }
                .collect { it.environment[CliCommand.ModelOverride.KEY_VARIABLE] }.findAll { it != null }
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()}), " +
                                 "its chat ${genie.transcript().entries()*.text()}" as Object)
    }
}
