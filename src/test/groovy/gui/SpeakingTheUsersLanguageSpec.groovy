package gui

import dev.gui.Genies
import dev.gui.genie.Shelf
import dev.gui.genie.SystemLook
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Handout
import dev.gui.model.History
import dev.gui.model.HostAccess
import dev.gui.model.OllamaSetup
import dev.gui.model.Schedule
import dev.gui.model.Lang
import dev.gui.model.Notice
import dev.gui.model.Transcript
import dev.gui.pi.PiEvent
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.gui.view.GeniesView
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.SwingUtilities
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Genies speaks the language the user picks, and until then the desktop\'s')
@Narrative('''
Genies says every text of its window in English, German, Spanish, Japanese or Chinese. Until the
user picks one beside the palette on the settings page, it speaks the language of the desktop it
starts on, if it is one of these, and English otherwise. The desktop's language is the one of the
locale its programs are started with, which `LC_ALL`, `LC_MESSAGES` and `LANG` name, the first set
deciding, after GNU's `LANGUAGE` list, as for any other program; where none is set, as on Windows
and macOS, it is the language the computer was set up in.

The genies answer in the language Genies speaks: their instructions say so. A genie that is awake
when the user picks another is given new instructions at once.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class SpeakingTheUsersLanguageSpec extends Specification {

    @TempDir Path tmp

    def 'SystemLook takes the language from LC_ALL, LC_MESSAGES and LANG, the first set deciding'() {
        reportInfo """
            Let's consider a desktop whose programs are started with the locale variables below.
            `SystemLook.lang()` reads the first of `LC_ALL`, `LC_MESSAGES` and `LANG` that is set,
            and takes its language from the part before the territory, such as `de` in
            `de_DE.UTF-8`. A language Genies does not speak, or the plain `C` locale, says nothing.
        """
        expect:
            SystemLook.ofEnvironment({ String name -> Optional.ofNullable(variables[name]) }).lang() == Optional.ofNullable(lang)

        where:
            variables                                            || lang
            [LANG: 'de_DE.UTF-8']                                || Lang.GERMAN
            [LANG: 'es_ES.UTF-8']                                || Lang.SPANISH
            [LANG: 'ja_JP.UTF-8']                                || Lang.JAPANESE
            [LANG: 'zh_CN.UTF-8']                                || Lang.CHINESE
            [LANG: 'en_GB.UTF-8']                                || Lang.ENGLISH
            [LANG: 'de_DE.UTF-8', LC_MESSAGES: 'ja_JP.UTF-8']    || Lang.JAPANESE
            [LC_ALL: 'es_ES.UTF-8', LC_MESSAGES: 'ja_JP.UTF-8']  || Lang.SPANISH
            [LANG: 'fr_FR.UTF-8']                                || null
            [LANG: 'C']                                          || null
            [:]                                                  || null
            [LANGUAGE: 'es:en', LANG: 'de_DE.UTF-8']             || Lang.SPANISH
            [LANGUAGE: 'fr:ja', LANG: 'de_DE.UTF-8']             || Lang.JAPANESE
            [LANGUAGE: 'fr', LANG: 'de_DE.UTF-8']                || Lang.GERMAN
            [LANGUAGE: 'es', LANG: 'C.UTF-8']                    || null
    }

    def 'Where no variable names a locale, as on Windows and macOS, SystemLook takes the language the computer was set up in'() {
        reportInfo """
            Let's consider a Spanish speaker who starts Genies from the Start menu of Windows or
            the Finder of macOS: no locale variable is set, but the computer was set up in
            Spanish, as Java's default locale says. `SystemLook.lang()` then takes that one. A
            locale variable, where one is set, still decides.
        """
        expect:
            new SystemLook({ String name -> Optional.ofNullable(variables[name]) }, { '' }, Optional.empty(), Optional.of(computer)).lang() == Optional.ofNullable(lang)

        where:
            variables              | computer                         || lang
            [:]                    | Locale.forLanguageTag('es-MX')   || Lang.SPANISH
            [:]                    | Locale.forLanguageTag('zh-TW')   || Lang.CHINESE
            [:]                    | Locale.forLanguageTag('fr-FR')   || null
            [LANG: 'de_DE.UTF-8']  | Locale.forLanguageTag('es-ES')   || Lang.GERMAN
    }

    def 'A shelf keeps the tone along with the language, and reads a file from before tone in the default tone'() {
        given:
            var shelf = new Shelf(tmp)

        when: 'a language with another tone is kept'
            shelf.keep(Lang.GERMAN.withTone(Lang.Tone.TECHNICAL))

        then: 'the shelf reads both back'
            new Shelf(tmp).lang() == Optional.of(Lang.GERMAN.withTone(Lang.Tone.TECHNICAL))

        when: 'a look.json from before tone was kept names only the language'
            Files.writeString(tmp.resolve('look.json'), '{"lang":"JAPANESE"}')

        then: 'it reads in the default tone'
            new Shelf(tmp).lang() == Optional.of(Lang.JAPANESE)
    }

    def 'Genies speaks the language of the desktop until the user picks one, and theirs from then on'() {
        reportInfo """
            Let's consider a user who starts Genies for the first time on a desktop whose `LANG` is
            `de_DE.UTF-8`: its window speaks German, and its shelf keeps no language yet. Then the
            settings page's language box sets the state's language to Japanese, which Genies keeps
            in `look.json` on its shelf, without keeping the palette, which the user did not pick.
            The next time Genies starts, from the same German desktop, it speaks Japanese.
        """
        given: 'a desktop that speaks German'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            var shelf = sandbox.home.resolve('genies')
            var german = { String name -> name == 'LANG' ? Optional.of('de_DE.UTF-8') : Optional.<String>empty() }

        when: 'Genies starts for the first time'
            Genies first = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, german)

        then:
            first.state().get().lang() == Lang.GERMAN
            new Shelf(shelf).lang() == Optional.empty()

        when: 'the state\'s language becomes Japanese, and Genies quits and starts again'
            SwingUtilities.invokeAndWait { first.state().update { it.withLang(Lang.JAPANESE) } }
            var quitted = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { first.quit(false, Optional.empty(), { quitted.countDown() }) }
            quitted.await(60, TimeUnit.SECONDS)

        then: 'the shelf keeps the language alone'
            new Shelf(shelf).lang() == Optional.of(Lang.JAPANESE)
            new Shelf(shelf).palette() == Optional.empty()

        when:
            Genies again = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, german)

        then:
            again.state().get().lang() == Lang.JAPANESE

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { again?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(60, TimeUnit.SECONDS)
    }

    def 'Picking a language on the settings page speaks it at once'() {
        reportInfo """
            Let's consider a user on the settings page of Genies, which speaks English in the
            technical tone, as it does on a desktop that names no language. Beside the switch
            between the dark and the light palette is a box that lists each language by its own
            name: English, Deutsch, Español, 日本語 and 中文. Choosing Deutsch there turns the
            card's title from "Personalization" into "Personalisierung" at once, and every other
            text of the window with it, while the tone stays technical.
        """
        given: 'Genies on its settings page, in English with the technical tone'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            Genies app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie), Settings.defaults(), sandbox.launcher, { Optional.empty() })
            GeniesView view
            SwingUtilities.invokeAndWait {
                view = new GeniesView(app)
                app.state().update { it.withPage(GeniesState.Page.SETTINGS).withLang(Lang.ENGLISH.withTone(Lang.Tone.TECHNICAL)) }
            }
            JComboBox languages
            SwingUtilities.invokeAndWait { languages = descendants(view).find { it instanceof JComboBox && it.getItemAt(0) instanceof Lang.Spoken } as JComboBox }

        expect: 'the box names each language in itself, and the card speaks English'
            (0..<languages.itemCount).collect { (languages.getItemAt(it) as Lang.Spoken).NAME_IN_ITSELF() } == ['English', 'Deutsch', 'Español', '日本語', '中文']
            labelled(view, 'Personalization')

        when: 'the user chooses Deutsch'
            SwingUtilities.invokeAndWait { languages.selectedItem = Lang.Spoken.GERMAN }

        then:
            app.state().get().lang() == Lang.GERMAN.withTone(Lang.Tone.TECHNICAL)
            labelled(view, 'Personalisierung')
            !labelled(view, 'Personalization')

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(60, TimeUnit.SECONDS)
    }

    def 'A genie that is awake when the user picks another language is told to answer in it, without its lamp being lit again'() {
        reportInfo """
            Let's consider a user who wakes Juniper while Genies speaks English, and then picks
            German on the settings page. A genie is told the language to answer in by its
            instructions, which its lamp is given when it wakes. So Genies gives Juniper's lamp
            new instructions with the Lamp API's `Lamp.useInstructions`, and the lamp's engine
            writes them into pi's `~/.pi/agent/APPEND_SYSTEM.md`, which pi reads before each
            message. Lighting the lamp again instead would end whatever runs on Juniper's desktop.
            (That pi holds the new file from the next message on is shown in oillamp's own
            scenarios, under "Giving the agent instructions".)
        """
        given: 'Genies speaking English, with Juniper awake and told to answer in English'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'Fine.' } }
            var juniper = Genie.named('Juniper')
            Genies app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), sandbox.launcher,
                    { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(Lang.ENGLISH) } }
            SwingUtilities.invokeAndWait { app.wake(juniper.id()) }
            waitUntil { app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY }
            var instructions = Lamp.agentHome(app.lampOf(juniper.id())).orElseThrow().resolve('.pi/agent/APPEND_SYSTEM.md')
            assert Files.readString(instructions).contains('Always answer in English')

        when: 'the user picks German'
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(Lang.GERMAN) } }

        then: 'pi\'s instructions file in Juniper\'s home says to answer in Deutsch, as German calls itself'
            waitUntil { Files.readString(instructions).contains('Always answer in Deutsch') }

        and: 'Genies ran `oillamp agent <dir> instructions` for the lamp lit when Juniper woke, ran no second `oillamp at`, and Juniper is still ready'
            sandbox.engines.count { it.arguments.first() == 'at' } == 1
            sandbox.engines.any { it.arguments.first() == 'agent' && it.arguments[2] == 'instructions' }
            app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(3, TimeUnit.MINUTES)
    }

    def 'What the history page is busy with is said in the language Genies speaks, even after it began'() {
        reportInfo """
            Let's consider a genie moving to its branch "try". While oillamp moves it, the history
            page says so: "Moving to try…". Genies keeps what is on its way as a value without
            words, `History.Busy.MovingTo`, and only the page says it, in the language Genies
            speaks. So a user who switches to German while the genie is still moving reads
            "Wechsle zu try…", and not the English the move began in.
        """
        given: 'a history moving to the branch try'
            def history = History.UNREAD.withBusy(new History.Busy.MovingTo('try'))

        expect: 'it is said in each language, the branch named in it'
            history.busy().get().words(Lang.ENGLISH) == 'Moving to try…'
            history.busy().get().words(Lang.GERMAN) == 'Wechsle zu try…'
            history.busy().get().words(Lang.JAPANESE) == 'try に移動中…'

        and: 'once it is done, nothing is said'
            history.notBusy().busy().isEmpty()
    }

    def 'What failed on the history page is said in the language Genies speaks, and why in oillamp\'s own words'() {
        reportInfo """
            Let's consider oillamp refusing to delete the branch "try" because the disk is full.
            The history page says what failed in the language Genies speaks, and then why, as
            oillamp said it: oillamp speaks English, and its words are quoted, not translated.
            A note, such as that a save saved nothing as nothing changed, is said in that
            language too.
        """
        given: 'a history whose branch try could not be deleted'
            def history = History.UNREAD.withProblem(new History.Problem.CouldNotDeleteBranch('try', 'no space left on device'))

        expect: 'what failed is said in each language, and why as oillamp said it'
            history.problem().get().words(Lang.ENGLISH) == 'oillamp could not delete the branch try: no space left on device'
            history.problem().get().words(Lang.GERMAN) == 'oillamp konnte den Zweig try nicht löschen: no space left on device'
            history.problem().get().words(Lang.CHINESE) == 'oillamp 无法删除分支 try：no space left on device'

        and: 'a note is said in each language too'
            History.Note.NOTHING_TO_DELETE.words(Lang.SPANISH) == 'El historial cabe en su tamaño, así que no hay nada que eliminar.'

        and: 'once the next change begins, neither is said'
            history.withNote(History.Note.NOTHING_CHANGED).noProblem().noNote().problem().isEmpty()
    }

    def 'What failed on the schedule and host access pages, and what keeps host access from being saved, is said in the language Genies speaks'() {
        reportInfo """
            Let's consider a job oillamp could not switch off, and host access it could not
            save. As on the history page, each page says what failed in the language Genies
            speaks, and why as oillamp said it. Before saving, the host access page also says
            what oillamp would refuse, `HostAccess.Rules.mistake()`, such as a line of an
            allowlist that is not a folder: in the language Genies speaks, with the line quoted
            as the user typed it.
        """
        given: 'a job that could not be switched off, and host access that could not be saved'
            def job = new Schedule.Problem.CouldNotSwitchOff('the lamp is busy')
            def access = new HostAccess.Problem.CouldNotSave('permission denied')

        and: 'host access rules whose read allowlist has the line "Dokumente", which is not a folder'
            def rules = new HostAccess.Rules(HostAccess.May.READ, HostAccess.Guards.ALLOWLISTS_CHECKER, 'Dokumente', '~', 'Nur lesen.', HostAccess.Web.DEFAULTS)

        expect: 'each failure is said in each language, and why as oillamp said it'
            job.words(Lang.ENGLISH) == 'The job could not be switched off: the lamp is busy'
            job.words(Lang.GERMAN) == 'Der Auftrag ließ sich nicht ausschalten: the lamp is busy'
            access.words(Lang.ENGLISH) == 'oillamp could not save it: permission denied'
            access.words(Lang.SPANISH) == 'oillamp no pudo guardarlo: permission denied'

        and: 'the mistake is said in each language, with the line as it was typed'
            rules.mistake().orElseThrow().words(Lang.ENGLISH) == '"Dokumente" is not a folder. Write ~, or a folder starting with ~/ or with /.'
            rules.mistake().orElseThrow().words(Lang.GERMAN) == '„Dokumente“ ist kein Ordner. Schreib ~ oder einen Ordner, der mit ~/ oder mit / beginnt.'
            rules.mistake().orElseThrow().words(Lang.JAPANESE) == '「Dokumente」はフォルダーではありません。~ か、~/ または / で始まるフォルダーを書いてください。'
    }

    def 'How far setting up Ollama is, is said in the language Genies speaks'() {
        reportInfo """
            Let's consider Genies downloading the model qwen3:8b for Ollama. The settings say how
            far the download is, and the steps before and after it. Genies keeps each as a value,
            such as how many bytes of how many arrived, and the settings say it in the language
            Genies speaks, the amounts in MB and GB.
        """
        given: 'a download of qwen3:8b, 512 MB of 2 GB along'
            def downloading = new OllamaSetup.Says.DownloadingModel('qwen3:8b', 512L << 20, 2L << 30)

        expect: 'it is said in each language'
            downloading.words(Lang.ENGLISH) == 'Downloading qwen3:8b: 512 MB of 2.0 GB.'
            downloading.words(Lang.GERMAN) == 'Lade qwen3:8b herunter: 512 MB von 2.0 GB.'
            downloading.words(Lang.JAPANESE) == 'qwen3:8b をダウンロード中：512 MB / 2.0 GB'

        and: 'before anything arrived, it says only what it downloads'
            new OllamaSetup.Says.DownloadingModel('qwen3:8b', 0, 0).words(Lang.SPANISH) == 'Descargando qwen3:8b…'

        and: 'so are the other steps'
            new OllamaSetup.Says.StartingOllama().words(Lang.CHINESE) == '正在启动 Ollama…'
    }

    def 'Why setting up Ollama failed is said in the language Genies speaks, and what Ollama said as it said it'() {
        reportInfo """
            Let's consider a user who asked Genies for a model Ollama does not know, and another
            whose download Ollama broke off. The settings say why in the language Genies speaks;
            what Ollama itself said, as why it broke off, stays as Ollama put it.
        """
        given: 'a model Ollama does not know, and a download Ollama broke off'
            def unknown = new OllamaSetup.Says.Failed(new OllamaSetup.Failure.NoSuchModel('qwen9'))
            def brokeOff = new OllamaSetup.Says.Failed(new OllamaSetup.Failure.CouldNotDownload('qwen3:8b', 'connection reset'))

        expect: 'why is said in each language, and what Ollama said as it said it'
            unknown.words(Lang.ENGLISH) == 'Ollama has no model called qwen9. Check its name on ollama.com/library.'
            unknown.words(Lang.GERMAN) == 'Ollama kennt kein Modell namens qwen9. Prüfe den Namen auf ollama.com/library.'
            brokeOff.words(Lang.SPANISH) == 'Ollama no pudo descargar qwen3:8b: connection reset'
    }

    def 'What looking up the models found is said in the language Genies speaks'() {
        reportInfo """
            Let's consider a user who looked up the models of the model server on their computer,
            which offers two. The note under the list says so in the language Genies speaks, as
            it says that it is still asking. Genies keeps only the answer, and words the note when
            it shows it.
        """
        given: 'settings that name this computer, whose model server offers two models'
            def state = GeniesState.of(Tuple.of(Genie), Settings.defaults(), Optional.empty())
            def local = state.withSettings(state.settings().withPlace(Settings.Place.THIS_MACHINE))
            def found = local.modelsFound(Settings.Place.THIS_MACHINE, 'http://127.0.0.1:11434/v1', Tuple.of(String, 'a', 'b'))

        expect: 'the note says so in each language'
            found.lookUps().of(found.settings()).note(Lang.ENGLISH) == 'The model server offers 2 models.'
            found.lookUps().of(found.settings()).note(Lang.GERMAN) == 'Der Modellserver bietet 2 Modelle an.'
            found.lookUps().of(found.settings()).note(Lang.CHINESE) == '模型服务器提供 2 个模型。'

        and: 'while it asks, it says so'
            local.askingForModels(local.settings()).with { it.lookUps().of(it.settings()) }.note(Lang.SPANISH) == 'Consultando los modelos…'
    }

    def 'What a genie is doing is said in the language Genies speaks, and what its lamp reports as oillamp put it'() {
        reportInfo """
            Let's consider a genie that uses the tool "read", and another whose lamp makes its
            sandbox. Under each genie's name, Genies says what it is doing in the language it
            speaks. A step its lamp reports in oillamp's own words, such as "Pulling the base
            image", is said as oillamp put it.
        """
        given: 'a genie using the tool read, and its lamp\'s steps'
            def jafar = Genie.named('Jafar').withPhase(Genie.Phase.WORKING).withActivity(new Genie.Activity.Using('read'))

        expect: 'what it does is said in each language'
            jafar.status(Lang.ENGLISH) == 'using read'
            jafar.status(Lang.GERMAN) == 'benutzt read'
            jafar.status(Lang.JAPANESE) == 'read を使っています'

        and: 'so are the steps of waking, and a step its lamp reports stays as oillamp put it'
            new Genie.Activity.MakingTheSandbox().words(Lang.SPANISH) == 'creando el sandbox; la primera vez tarda varios minutos'
            new Genie.Activity.LampSays('Pulling the base image').words(Lang.GERMAN) == 'Pulling the base image'
    }

    def 'Why a genie broke is said in the language Genies speaks'() {
        reportInfo """
            Let's consider a genie whose sandbox stopped by itself, and one whose lamp, lit with
            `oillamp at`, Genies could not join. The window says why in the language Genies
            speaks; the detail oillamp gave stays as oillamp put it.
        """
        given: 'a genie whose sandbox stopped'
            def stopped = Genie.named('Jafar').broken(new Genie.Broke.SandboxStopped('exit code 137'))

        expect: 'why is said in each language, with oillamp\'s detail as it put it'
            stopped.activity().words(Lang.ENGLISH) == "The genie's sandbox stopped: exit code 137"
            stopped.activity().words(Lang.GERMAN) == 'Die Sandbox des Dschinns hat angehalten: exit code 137'

        and: 'a lamp that could not be joined goes on as it is, as the window says'
            new Genie.Broke.JoinFailed(new Genie.Broke.Failed('connection refused.')).words(Lang.SPANISH) ==
                    'connection refused. Su lámpara sigue como está.'
    }

    def 'What Genies says in a chat is said in the language Genies speaks, even after it was said'() {
        reportInfo """
            Let's consider a chat in which the user saved a moment by hand, "before the
            refactor", and then stopped an answer half way. Genies says both in the chat. It keeps
            each as a value, and the chat says it in the language Genies speaks: a user who then
            switches to German reads both in German, not only what comes after.
        """
        given: 'a chat with a save and a stopped answer'
            def chat = Transcript.empty().notice(new Notice.Saved('before the refactor'))
                    .you('hi').hear(new PiEvent.Answered('Half', 'Request was aborted', 0, ''))
            def saved = chat.entries().first()
            def stopped = chat.entries().last()

        expect: 'each is said in English'
            saved.words(Lang.ENGLISH) == 'Saved as a moment of the history: before the refactor. The history page brings the genie back to it.'
            stopped.words(Lang.ENGLISH) == 'Stopped before the answer was done.'

        and: 'and in German, once the user picks it'
            saved.words(Lang.GERMAN) == 'Als Stand im Verlauf gespeichert: before the refactor. Auf der Verlaufsseite bringst du den Dschinn dorthin zurück.'
            stopped.words(Lang.GERMAN) == 'Angehalten, bevor die Antwort fertig war.'

        and: 'what the user and the genie wrote is said as they wrote it'
            chat.entries()*.words(Lang.GERMAN).subList(1, 3) == ['hi', 'Half']
    }

    def 'Why the model could not answer is said in the language Genies speaks, and what the service said as it said it'() {
        reportInfo """
            Let's consider a model service that refuses the key, answering 401 and "invalid api
            key". The chat says plainly who refused what, in the language Genies speaks, and then
            what the service said, as it said it.
        """
        given: 'an answer that failed as the service refused the key'
            def chat = Transcript.empty().you('hi').hear(new PiEvent.Answered('', '401 invalid api key', 0, ''))
            def refused = chat.entries().last()

        expect: 'it is said in each language, the service\'s words as it put them'
            refused.isFailed()
            refused.words(Lang.ENGLISH) == 'The model service refused the key (401): invalid api key.'
            refused.words(Lang.GERMAN) == 'Der Modelldienst hat den Schlüssel abgelehnt (401): invalid api key.'
            refused.words(Lang.CHINESE) == '模型服务拒绝了该密钥（401）：invalid api key.'
    }

    def 'A file handed over in a chat is said in the language Genies speaks'() {
        reportInfo """
            Let's consider a genie that hands the user a small file, notes.txt, of 312 bytes,
            and a user who gives it a file in return. The chat shows each as a file, with what
            happened to it, in the language Genies speaks.
        """
        given: 'a file handed over, and one given'
            def chat = Transcript.empty().handedOver(new Handout('notes.txt', 312)).gave('plan.md')

        expect: 'each is said in each language'
            chat.entries()*.words(Lang.ENGLISH) == ['handed you a file, 312 bytes', 'you gave the genie this file, in ~/inbox']
            chat.entries()*.words(Lang.GERMAN) == ['hat dir eine Datei gegeben, 312 Bytes', 'du hast dem Dschinn diese Datei gegeben, in ~/inbox']
    }

    def 'A new genie is named in the language Genies speaks, and keeps that name'() {
        reportInfo """
            Let's consider a user of Genies in German who adds a genie without naming it. It is
            called "Dschinn 1", as Genies speaks German. The name is the genie's from then on: it
            stays "Dschinn 1" when the user switches to English, as any name they chose would.
        """
        given: 'Genies, in German'
            def german = GeniesState.of(Tuple.of(Genie), Settings.defaults(), Optional.empty()).withLang(Lang.GERMAN)

        when: 'the user adds a genie without naming it, then switches to English'
            def added = german.add(Genie.named(german.freshName())).withLang(Lang.ENGLISH)

        then: 'it is named in German, and keeps that name'
            added.genie().name() == 'Dschinn 1'

        and: 'the next one is named in English'
            added.freshName() == 'Genie 2'
    }

    /// Whether a label in `view` says `text`.
    private static boolean labelled(Container view, String text) {
        boolean found = false
        SwingUtilities.invokeAndWait { found = descendants(view).any { it instanceof JLabel && it.text == text } }
        found
    }

    private static List descendants(Container parent) {
        parent.components.collectMany { it instanceof Container ? [it] + descendants(it) : [it] }
    }

    /** Waits up to 40 seconds for {@code condition}, and says so if it never holds. */
    private static boolean waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        throw new AssertionError('never happened' as Object)
    }
}
