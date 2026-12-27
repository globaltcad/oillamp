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
import dev.gui.model.Palette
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

@Title('Genies speaks the language and tone the user picks, and until then the desktop\'s')
@Narrative('''
Genies says every text of its window in English, German, Spanish, Japanese or Chinese, and in
either the playful tone of a genie or the technical tone of a sandbox. Until the user picks them
beside the palette on the settings page, it speaks the language of the desktop it starts on, if it
is one of these, and English otherwise, in the playful tone. The desktop's language is the one of
the locale its programs are started with, which `LC_ALL`, `LC_MESSAGES` and `LANG` name, the first
set deciding, after GNU's `LANGUAGE` list, as for any other program; where none is set, as on
Windows and macOS, it is the language the computer was set up in.

The genies answer in the language Genies speaks, and are told in the tone it speaks in: their
instructions say so. A genie that is awake when the user picks another language or tone is given
new instructions at once.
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
            [LANG: 'de_DE.UTF-8']                                || new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)
            [LANG: 'es_ES.UTF-8']                                || new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)
            [LANG: 'ja_JP.UTF-8']                                || new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)
            [LANG: 'zh_CN.UTF-8']                                || new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)
            [LANG: 'en_GB.UTF-8']                                || new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)
            [LANG: 'de_DE.UTF-8', LC_MESSAGES: 'ja_JP.UTF-8']    || new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)
            [LC_ALL: 'es_ES.UTF-8', LC_MESSAGES: 'ja_JP.UTF-8']  || new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)
            [LANG: 'fr_FR.UTF-8']                                || null
            [LANG: 'C']                                          || null
            [:]                                                  || null
            [LANGUAGE: 'es:en', LANG: 'de_DE.UTF-8']             || new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)
            [LANGUAGE: 'fr:ja', LANG: 'de_DE.UTF-8']             || new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)
            [LANGUAGE: 'fr', LANG: 'de_DE.UTF-8']                || new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)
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
            [:]                    | Locale.forLanguageTag('es-MX')   || new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)
            [:]                    | Locale.forLanguageTag('zh-TW')   || new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)
            [:]                    | Locale.forLanguageTag('fr-FR')   || null
            [LANG: 'de_DE.UTF-8']  | Locale.forLanguageTag('es-ES')   || new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)
    }

    def 'A shelf keeps the tone along with the language, and reads a file from before tone in the default tone'() {
        given:
            var shelf = new Shelf(tmp)

        when: 'a language with another tone is kept'
            shelf.keep(Lang.Spoken.GERMAN)
            shelf.keep(Lang.Tone.TECHNICAL)

        then: 'the shelf reads both back'
            new Shelf(tmp).lang() == Optional.of(new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL))

        when: 'the palette is kept too'
            shelf.keep(Palette.LIGHT)

        then: 'keeping the palette leaves language and tone alone'
            new Shelf(tmp).palette() == Optional.of(Palette.LIGHT)
            new Shelf(tmp).lang() == Optional.of(new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL))

        when: 'another language and tone are kept'
            shelf.keep(Lang.Spoken.JAPANESE)
            shelf.keep(Lang.Tone.PLAYFUL)

        then: 'keeping the language and tone leaves the palette alone'
            new Shelf(tmp).palette() == Optional.of(Palette.LIGHT)
            new Shelf(tmp).lang() == Optional.of(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL))

        when: 'a look.json from before tone was kept names only the language'
            Files.writeString(tmp.resolve('look.json'), '{"lang":"JAPANESE"}')

        then: 'it reads in the default tone, and a launch default applies when no tone was kept'
            new Shelf(tmp).lang() == Optional.of(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL))
            new Shelf(tmp).langOr(SystemLook.ofEnvironment({ Optional.empty() }), Lang.Tone.TECHNICAL) ==
                    new Lang(Lang.Spoken.JAPANESE, Lang.Tone.TECHNICAL)

        when: 'a look.json names a tone but no language, or an unknown tone'
            Files.writeString(tmp.resolve('look.json'), '{"tone":"TECHNICAL"}')

        then: 'the saved tone still wins over the launch default'
            new Shelf(tmp).langOr(SystemLook.ofEnvironment({ Optional.empty() }), Lang.Tone.PLAYFUL) ==
                    new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL)

        when: 'a look.json names an unknown tone'
            Files.writeString(tmp.resolve('look.json'), '{"lang":"JAPANESE","tone":"LOUD"}')

        then: 'the launch default applies'
            new Shelf(tmp).langOr(SystemLook.ofEnvironment({ Optional.empty() }), Lang.Tone.TECHNICAL) ==
                    new Lang(Lang.Spoken.JAPANESE, Lang.Tone.TECHNICAL)
    }

    def 'Every spoken language and tone words every part of the window, the full cross product'() {
        reportInfo """
            Let's consider every combination of the five languages Genies speaks and the two tones
            it speaks them in: ten values of Lang. Each combination must word every text of every
            part of the window without blanks, technical Chinese must not call the lamp a divine
            lamp, and the technical voice must differ from the playful one where it speaks of
            genies, waking and lamps.
        """
        given: 'all wording records of Lang, and every text method with sample arguments'
            def parts = Lang.declaredClasses.findAll { it.isRecord() && it.declaredConstructors.any { c -> c.parameterCount == 1 && c.parameterTypes[0] == Lang } }
            assert parts.collect { it.simpleName }.toSet() == ['Window', 'Header', 'Desktop', 'Chat', 'Dialogs', 'ActionsPage',
                'HomeFolders', 'HostAccessPage', 'NotificationsPage', 'SettingsPage', 'SchedulePage', 'HistoryPage', 'Dates',
                'ModelPart', 'Parts'].toSet()
            def sample = { Class type ->
                if (type == String) return 'X'
                if (type == int || type == Integer) return 2
                if (type == long || type == Long) return 3L
                if (type == boolean || type == Boolean) return true
                if (type == List) return ['a', 'b']
                if (type == java.time.DayOfWeek) return java.time.DayOfWeek.MONDAY
                if (type == java.time.LocalDate) return java.time.LocalDate.of(2026, 10, 1)
                if (type == java.time.YearMonth) return java.time.YearMonth.of(2026, 10)
                throw new IllegalArgumentException("No sample argument for " + type)
            }
            def texts = { Lang lang ->
                parts.collectMany { partClass ->
                    def ctor = partClass.getDeclaredConstructor(Lang)
                    ctor.accessible = true
                    def part = ctor.newInstance(lang)
                    partClass.declaredMethods.findAll { m ->
                        java.lang.reflect.Modifier.isPublic(m.modifiers) &&
                        !java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                        m.returnType == String
                    }.collect { m ->
                        def args = m.parameterTypes.collect { sample(it) } as Object[]
                        ((String) m.invoke(part, args))
                    }
                }
            }

        expect: 'each combination words every text, with or without arguments, without blanks'
            Lang.Spoken.values().every { spoken ->
                Lang.Tone.values().every { tone ->
                    texts(new Lang(spoken, tone)).every { !it.isBlank() }
                }
            }

        and: 'technical wording never uses the playful words of its language'
            def playfulWords = [
                (Lang.Spoken.ENGLISH): [' genie', 'genie '],
                (Lang.Spoken.GERMAN): ['Dschinn'],
                (Lang.Spoken.SPANISH): ['genio'],
                (Lang.Spoken.JAPANESE): ['ジーニー'],
                (Lang.Spoken.CHINESE): ['精灵', '神灯']
            ]
            Lang.Spoken.values().every { spoken ->
                texts(new Lang(spoken, Lang.Tone.TECHNICAL)).every { text ->
                    playfulWords[spoken].every { !text.contains(it) } &&
                    (spoken != Lang.Spoken.CHINESE || !text.replaceAll('(?i)oillamp', '').contains('lamp'))
                }
            }

        and: 'the language names themselves are present for every language and tone'
            Lang.Spoken.values().every { spoken ->
                def name = spoken.NAME_IN_ITSELF()
                !name.isBlank() && Lang.Tone.values().every { tone -> new Lang(spoken, tone).NAME_IN_ITSELF() == name }
            }

        and: 'the technical voice differs from the playful one in every language'
            Lang.Spoken.values().every { spoken ->
                var playful = new Lang(spoken, Lang.Tone.PLAYFUL)
                var technical = new Lang(spoken, Lang.Tone.TECHNICAL)
                playful.WINDOW().GENIE_NUMBERED(1) != technical.WINDOW().GENIE_NUMBERED(1) &&
                playful.WINDOW().LIGHTING_THE_LAMP() != technical.WINDOW().LIGHTING_THE_LAMP() &&
                playful.HISTORY_PAGE().WOKE_UP() != technical.HISTORY_PAGE().WOKE_UP() &&
                playful.SCHEDULE_PAGE().WAKE() != technical.SCHEDULE_PAGE().WAKE() &&
                playful.SETTINGS_PAGE().ITS_LIGHT_ITS_LANGUAGE_AND_ITS_TONE() != technical.SETTINGS_PAGE().ITS_LIGHT_ITS_LANGUAGE_AND_ITS_TONE()
            }

        and: 'in English the technical voice says sandbox, start and snapshot where the playful one says genie, wake and moment'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL).WINDOW().GENIE_NUMBERED(1) == 'Sandbox 1'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).WINDOW().GENIE_NUMBERED(1) == 'Genie 1'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL).HISTORY_PAGE().WOKE_UP() == 'Started'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).HISTORY_PAGE().WOKE_UP() == 'Woke up'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL).SCHEDULE_PAGE().WAKE() == 'Start sandbox'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).SCHEDULE_PAGE().WAKE() == 'Wake'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL).CHAT().SAVED_AS_A_MOMENT_OF_THE_HISTORY('x').contains('snapshot')
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).CHAT().SAVED_AS_A_MOMENT_OF_THE_HISTORY('x').contains('moment')

        and: 'the technical tone names the app Oillamp - GUI, and no technical text calls it Genies'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL).APP_NAME() == 'Oillamp - GUI'
            new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).APP_NAME() == 'Genies'
            Lang.Spoken.values().every { spoken ->
                new Lang(spoken, Lang.Tone.TECHNICAL).APP_NAME() == 'Oillamp - GUI' &&
                texts(new Lang(spoken, Lang.Tone.TECHNICAL)).every { !it.contains('Genies') }
            }
    }

    def 'Technical errors for adding lamps and linking folders name Oillamp - GUI and keep playful wording'() {
        given:
            def english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL)
            def playful = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)

        expect: 'technical messages use the technical app name and wording'
            english.DIALOGS().IS_ALREADY_A_GENIES_LAMP('/x') == '/x is already a sandbox lamp managed by Oillamp - GUI.'
            english.DIALOGS().IS_NO_LAMP('/x') == '/x is not a lamp: it has no oillamp.toml and no .oillamp folder. `oillamp at /x` makes one there.'
            english.HOME_FOLDERS().HAS_NO_HOME_YET('Juniper') == 'Juniper has no home directory yet. It gets one when it first starts.'
            english.HOME_FOLDERS().ITS_HOME_HAS_NO_FOLDER('Juniper', 'workspace/keys') == "Juniper's home directory has no folder workspace/keys."

        and: 'the playful messages stay as they were'
            playful.DIALOGS().IS_ALREADY_A_GENIES_LAMP('/x') == "/x is a genie's lamp already, kept by Genies itself."
            playful.DIALOGS().IS_NO_LAMP('/x') == '/x is no lamp: it has no oillamp.toml, nor a .oillamp folder. `oillamp at /x` makes one there.'
            playful.HOME_FOLDERS().HAS_NO_HOME_YET('Juniper') == 'Juniper has no home yet. It gets one as it first wakes.'
            playful.HOME_FOLDERS().ITS_HOME_HAS_NO_FOLDER('Juniper', 'workspace/keys') == "Juniper's home has no folder workspace/keys."
    }

    def 'Genies speaks the language and tone of the desktop until the user picks them, and theirs from then on'() {
        reportInfo """
            Let's consider a user who starts Genies for the first time on a desktop whose `LANG` is
            `de_DE.UTF-8`: its window speaks German in the playful tone, and its shelf keeps no
            language yet. Then the settings page's boxes set the state's language to Japanese and
            its tone to technical, which Genies keeps in `look.json` on its shelf, without keeping
            the palette, which the user did not pick. The next time Genies starts, from the same
            German desktop, it speaks Japanese technically.
        """
        given: 'a desktop that speaks German'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            var shelf = sandbox.home.resolve('genies')
            var german = { String name -> name == 'LANG' ? Optional.of('de_DE.UTF-8') : Optional.<String>empty() }

        when: 'Genies starts for the first time'
            Genies first = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, german)

        then:
            first.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)
            new Shelf(shelf).lang() == Optional.empty()

        when: 'the state\'s language becomes Japanese in the technical tone, and Genies quits and starts again'
            SwingUtilities.invokeAndWait { first.state().update { it.withLang(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.TECHNICAL)) } }
            var quitted = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { first.quit(false, Optional.empty(), { quitted.countDown() }) }
            quitted.await(60, TimeUnit.SECONDS)

        then: 'the shelf keeps language and tone alone'
            new Shelf(shelf).lang() == Optional.of(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.TECHNICAL))
            new Shelf(shelf).palette() == Optional.empty()

        when:
            Genies again = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, german)

        then:
            again.state().get().lang() == new Lang(Lang.Spoken.JAPANESE, Lang.Tone.TECHNICAL)

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { again?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(60, TimeUnit.SECONDS)
    }

    def 'The CLI starts in the technical tone by default, a saved tone wins, and packaged Genies stays playful'() {
        reportInfo """
            Let's consider a user who starts Oillamp - GUI with `oillamp gui` on a desktop whose
            language is German. With no tone kept yet, it starts in German in the technical tone.
            If the user then picks the playful tone and quits, the next `oillamp gui` keeps that
            choice, as it keeps a chosen palette. The packaged app, which oillamp does not start
            with `gui`, stays playful when no tone is kept, and so does `oillamp gui --personal`.
        """
        given: 'a desktop that speaks German, and environments for CLI, --personal, and packaged starts'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            var german = { String name -> name == 'LANG' ? Optional.of('de_DE.UTF-8') : Optional.<String>empty() }
            var cli = { String name ->
                name == 'LANG' ? Optional.of('de_DE.UTF-8')
                : name == 'OILLAMP_GUI_TONE' ? Optional.of('TECHNICAL') : Optional.<String>empty()
            }
            var personal = { String name ->
                name == 'LANG' ? Optional.of('de_DE.UTF-8')
                : name == 'OILLAMP_GUI_TONE' ? Optional.of('PLAYFUL') : Optional.<String>empty()
            }
            Genies first = null
            Genies again = null
            Genies packaged = null
            Genies personalApp = null
            Genies savedApp = null

        when: 'Genies starts from the CLI with no saved tone'
            var shelf = sandbox.home.resolve('genies')
            first = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, cli)

        then: 'it speaks German in the technical tone'
            first.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL)

        when: 'the user picks the playful tone, quits, and starts again from the CLI'
            SwingUtilities.invokeAndWait { first.state().update { it.withLang(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) } }
            var quitted = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { first.quit(false, Optional.empty(), { quitted.countDown() }) }
            quitted.await(60, TimeUnit.SECONDS)
            again = Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, cli)

        then: 'the saved playful tone wins over the CLI default'
            again.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)

        when: 'the packaged app starts with no tone variable'
            packaged = Genies.open(sandbox.home.resolve('genies-packaged'), Tuple.of(Genie), Settings.defaults(), sandbox.launcher, german)

        then: 'it stays playful'
            packaged.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)

        when: 'the CLI is asked for the personal tone on a fresh shelf'
            personalApp = Genies.open(sandbox.home.resolve('genies-personal'), Tuple.of(Genie), Settings.defaults(), sandbox.launcher, personal)

        then: 'it starts playful too'
            personalApp.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)

        when: 'a saved technical tone meets --personal'
            var saved = sandbox.home.resolve('genies-saved-technical')
            new Shelf(saved).keep(Lang.Spoken.GERMAN)
            new Shelf(saved).keep(Lang.Tone.TECHNICAL)
            savedApp = Genies.open(saved, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, personal)

        then: 'the saved tone wins'
            savedApp.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL)

        cleanup:
            [again, packaged, personalApp, savedApp].findAll().each { app ->
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(60, TimeUnit.SECONDS)
            }
    }

    def 'Picking only a language keeps no tone, and picking only a tone keeps no language'() {
        reportInfo """
            Let's consider a user who starts Oillamp - GUI with `oillamp gui`, which asks for the
            technical tone, and picks German on the settings page. They never touch the tone. When
            they later start the packaged app, which asks for no tone and so is playful, it speaks
            German playfully. The other way round, a user on a German desktop who picks only the
            technical tone still gets the language of their desktop, even when they later set the
            desktop to Spanish.

            So Genies must write only the choice that was made into `look.json`. It once wrote the
            language and the tone together. The technical tone of `oillamp gui` then counted as
            the user's own choice, the packaged app opened in it, and `oillamp gui --personal`
            did nothing.
        """
        given: 'a start with `oillamp gui`, starts of the packaged app, and a shelf for each of two users'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            var startedWith = { Map<String, String> variables -> { String name -> Optional.ofNullable(variables[name]) } }
            var open = { Path shelf, Map<String, String> variables ->
                Genies.open(shelf, Tuple.of(Genie), Settings.defaults(), sandbox.launcher, startedWith(variables))
            }
            var quit = { Genies app ->
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                assert done.await(60, TimeUnit.SECONDS)
            }
            var languagePicked = sandbox.home.resolve('language-picked')
            var tonePicked = sandbox.home.resolve('tone-picked')

        when: 'the first user starts `oillamp gui` on an English desktop, picks German, and quits'
            var gui = open(languagePicked, [LANG: 'en_US.UTF-8', OILLAMP_GUI_TONE: 'TECHNICAL'])
            SwingUtilities.invokeAndWait { gui.state().update { it.withLang(it.lang().withSpoken(Lang.Spoken.GERMAN)) } }
            quit(gui)

        and: 'then starts the packaged app'
            var packaged = open(languagePicked, [LANG: 'en_US.UTF-8'])
            var packagedLang = packaged.state().get().lang()
            quit(packaged)

        then: 'it speaks the German they picked, in the playful tone of the packaged app'
            packagedLang == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)

        when: 'the second user starts the packaged app on a German desktop, picks the technical tone, and quits'
            var german = open(tonePicked, [LANG: 'de_DE.UTF-8'])
            SwingUtilities.invokeAndWait { german.state().update { it.withLang(it.lang().withTone(Lang.Tone.TECHNICAL)) } }
            quit(german)

        and: 'then starts it again, on a desktop set to Spanish'
            var spanish = open(tonePicked, [LANG: 'es_ES.UTF-8'])
            var spanishLang = spanish.state().get().lang()
            quit(spanish)

        then: 'it speaks Spanish, as the desktop does, in the technical tone they picked'
            spanishLang == new Lang(Lang.Spoken.SPANISH, Lang.Tone.TECHNICAL)
    }

    def 'Picking a language and a tone on the settings page speaks them at once'() {
        reportInfo """
            Let's consider a user on the settings page of Genies, which speaks English (the
            desktop names no language), with the user having chosen the technical tone. Beside the switch
            between the dark and the light palette are two boxes: one lists each language by its
            own name (English, Deutsch, Español, 日本語 and 中文), and the other offers the
            technical and playful tones. Choosing Deutsch there turns the card's title from
            "Personalization" into "Personalisierung" at once, and every other text of the window
            with it, while the tone stays technical. Choosing Playful then changes what the
            model card says of a model that works from "Deine Sandboxes erreichen ihr Modell." to
            "Deine Dschinns erreichen ihr Modell.", keeping the language German.
        """
        given: 'Genies on its settings page, in English with the technical tone'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)) }
            Genies app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie), Settings.defaults(), sandbox.launcher, { Optional.empty() })
            GeniesView view
            SwingUtilities.invokeAndWait {
                view = new GeniesView(app)
                app.state().update { it.withPage(GeniesState.Page.SETTINGS).withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL)) }
            }
            JComboBox languages
            JComboBox tones
            SwingUtilities.invokeAndWait {
                languages = descendants(view).find { it instanceof JComboBox && it.getItemAt(0) instanceof Lang.Spoken } as JComboBox
                tones = descendants(view).find { it instanceof JComboBox && it.getItemAt(0) instanceof Lang.Tone } as JComboBox
            }

        expect: 'the language box names each language in itself, the tone box names both tones, and the card speaks English'
            (0..<languages.itemCount).collect { (languages.getItemAt(it) as Lang.Spoken).NAME_IN_ITSELF() } == ['English', 'Deutsch', 'Español', '日本語', '中文']
            renderedItems(tones) == ['Technical', 'Playful']
            tones.selectedItem == Lang.Tone.TECHNICAL
            labelled(view, 'Personalization')
            labelled(view, '✓  Your sandboxes can reach their model.')

        when: 'the user chooses Deutsch'
            SwingUtilities.invokeAndWait { languages.selectedItem = Lang.Spoken.GERMAN }

        then:
            app.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL)
            renderedItems(tones) == ['Technisch', 'Verspielt']
            labelled(view, 'Personalisierung')
            !labelled(view, 'Personalization')
            labelled(view, '✓  Deine Sandboxes erreichen ihr Modell.')

        when: 'the user chooses the playful tone'
            SwingUtilities.invokeAndWait { tones.selectedItem = Lang.Tone.PLAYFUL }

        then:
            app.state().get().lang() == new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)
            labelled(view, '✓  Deine Dschinns erreichen ihr Modell.')
            !labelled(view, '✓  Deine Sandboxes erreichen ihr Modell.')

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(60, TimeUnit.SECONDS)
    }

    def 'A genie that is awake when the user picks another language or tone is told to answer in it, without its lamp being lit again'() {
        reportInfo """
            Let's consider a user who wakes Juniper while Genies speaks English playfully, and
            then picks German on the settings page, and then the technical tone. A genie is told
            the language and tone to answer in by its instructions, which its lamp is given when
            it wakes. So Genies gives Juniper's lamp new instructions with the Lamp API's
            `Lamp.useInstructions`, and the lamp's engine writes them into pi's
            `~/.pi/agent/APPEND_SYSTEM.md`, which pi reads before each message. Lighting the lamp
            again instead would end whatever runs on Juniper's desktop. (That pi holds the new
            file from the next message on is shown in oillamp's own scenarios, under "Giving the
            agent instructions".)
        """
        given: 'Genies speaking English, with Juniper awake and told to answer in English'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'Fine.' } }
            var juniper = Genie.named('Juniper')
            Genies app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), sandbox.launcher,
                    { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) } }
            SwingUtilities.invokeAndWait { app.wake(juniper.id()) }
            waitUntil { app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY }
            var instructions = Lamp.agentHome(app.lampOf(juniper.id())).orElseThrow().resolve('.pi/agent/APPEND_SYSTEM.md')
            assert Files.readString(instructions).contains('Always answer in English')

        when: 'the user picks German'
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) } }

        then: 'pi\'s instructions file in Juniper\'s home says to answer in Deutsch, as German calls itself'
            waitUntil { Files.readString(instructions).contains('Always answer in Deutsch') }

        and: 'Genies ran `oillamp agent <dir> instructions` for the lamp lit when Juniper woke, ran no second `oillamp at`, and Juniper is still ready'
            sandbox.engines.count { it.arguments.first() == 'at' } == 1
            sandbox.engines.any { it.arguments.first() == 'agent' && it.arguments[2] == 'instructions' }
            app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY

        when: 'the user picks the technical tone'
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL)) } }

        then: 'pi\'s instructions file says it is an AI agent in an oillamp sandbox, still answering in Deutsch'
            waitUntil { Files.readString(instructions).contains('an AI agent') }
            Files.readString(instructions).contains('Always answer in Deutsch')
            !Files.readString(instructions).contains('a genie')

        and: 'still no second `oillamp at`, and Juniper is still ready'
            sandbox.engines.count { it.arguments.first() == 'at' } == 1
            app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(3, TimeUnit.MINUTES)
    }

    def 'A genie left running is told the tone Genies opens in the next time, without its lamp being lit again'() {
        reportInfo """
            Let's consider a user who wakes Juniper in the packaged app, which is playful, and
            quits it, leaving Juniper running. Then they start `oillamp gui`, which finds the same
            genies and is technical. Genies joins Juniper's lamp, which still has the instructions
            it was lit with: "You are Juniper, a genie…".

            So once Genies has joined the lamp, it gives it the instructions for the language and
            tone it speaks now. The lamp's engine writes them into pi's
            `~/.pi/agent/APPEND_SYSTEM.md`, which pi reads before each message. Without this,
            Juniper would go on as a genie in a window that speaks of sandboxes and agents, until
            it was put to sleep and woken again.
        """
        given: 'Juniper, woken in the packaged app and left running as the app closed'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'Fine.' } }
            var juniper = Genie.named('Juniper')
            var shelf = sandbox.home.resolve('genies')
            var packaged = { String name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() }
            var gui = { String name -> name == 'OILLAMP_GUI_TONE' ? Optional.of('TECHNICAL') : packaged(name) }
            Genies app = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), sandbox.launcher, packaged)
            SwingUtilities.invokeAndWait { app.wake(juniper.id()) }
            waitUntil { app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY }
            var instructions = Lamp.agentHome(app.lampOf(juniper.id())).orElseThrow().resolve('.pi/agent/APPEND_SYSTEM.md')
            assert Files.readString(instructions).contains('You are Juniper, a genie')
            var closed = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closed.countDown() }) }
            assert closed.await(1, TimeUnit.MINUTES)

        when: 'the user starts `oillamp gui`, and Genies has joined Juniper\'s lamp'
            app = Genies.open(shelf, Tuple.of(Genie, juniper), Settings.defaults(), sandbox.launcher, gui)
            waitUntil { app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY }

        then: 'pi\'s instructions file in Juniper\'s home says it is an AI agent, and no longer a genie'
            waitUntil { Files.readString(instructions).contains('You are Juniper, an AI agent') }
            !Files.readString(instructions).contains('a genie')

        and: 'the lamp is the one lit in the packaged app: `oillamp at` ran only once'
            sandbox.engines.count { it.arguments.first() == 'at' } == 1

        cleanup:
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(3, TimeUnit.MINUTES)
    }

    def 'A sleeping genie wakes with the language and tone Genies speaks'() {
        reportInfo """
            Let's consider a user who picks German and the technical tone on the settings page
            before waking Juniper. A sleeping genie has no lamp to tell yet, so Genies gives the
            instructions in that language and tone when it wakes: the agent is told it is an AI
            agent in an oillamp sandbox and to answer in Deutsch.
        """
        given: 'a sleeping genie, and Genies set to German in the technical tone'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'Fine.' } }
            var juniper = Genie.named('Juniper')
            Genies app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), sandbox.launcher,
                    { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(new Lang(Lang.Spoken.GERMAN, Lang.Tone.TECHNICAL)) } }

        when: 'Juniper wakes'
            SwingUtilities.invokeAndWait { app.wake(juniper.id()) }
            waitUntil { app.state().get().find(juniper.id()).orElseThrow().phase() == Genie.Phase.READY }

        then: 'the engine was given technical instructions in German'
            var engine = sandbox.engines.find { it.arguments.first() == 'at' }
            engine.environment.OILLAMP_INSTRUCTIONS.contains('an AI agent')
            engine.environment.OILLAMP_INSTRUCTIONS.contains('Always answer in Deutsch')
            !engine.environment.OILLAMP_INSTRUCTIONS.contains('a genie')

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
            history.busy().get().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Moving to try…'
            history.busy().get().words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Wechsle zu try…'
            history.busy().get().words(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)) == 'try に移動中…'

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
            history.problem().get().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'oillamp could not delete the branch try: no space left on device'
            history.problem().get().words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'oillamp konnte den Zweig try nicht löschen: no space left on device'
            history.problem().get().words(new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)) == 'oillamp 无法删除分支 try：no space left on device'

        and: 'a note is said in each language too'
            History.Note.NOTHING_TO_DELETE.words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'El historial cabe en su tamaño, así que no hay nada que eliminar.'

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
            job.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The job could not be switched off: the lamp is busy'
            job.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Der Auftrag ließ sich nicht ausschalten: the lamp is busy'
            access.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'oillamp could not save it: permission denied'
            access.words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'oillamp no pudo guardarlo: permission denied'

        and: 'the mistake is said in each language, with the line as it was typed'
            rules.mistake().orElseThrow().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == '"Dokumente" is not a folder. Write ~, or a folder starting with ~/ or with /.'
            rules.mistake().orElseThrow().words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == '„Dokumente“ ist kein Ordner. Schreib ~ oder einen Ordner, der mit ~/ oder mit / beginnt.'
            rules.mistake().orElseThrow().words(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)) == '「Dokumente」はフォルダーではありません。~ か、~/ または / で始まるフォルダーを書いてください。'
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
            downloading.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Downloading qwen3:8b: 512 MB of 2.0 GB.'
            downloading.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Lade qwen3:8b herunter: 512 MB von 2.0 GB.'
            downloading.words(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)) == 'qwen3:8b をダウンロード中：512 MB / 2.0 GB'

        and: 'before anything arrived, it says only what it downloads'
            new OllamaSetup.Says.DownloadingModel('qwen3:8b', 0, 0).words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'Descargando qwen3:8b…'

        and: 'so are the other steps'
            new OllamaSetup.Says.StartingOllama().words(new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)) == '正在启动 Ollama…'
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
            unknown.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Ollama has no model called qwen9. Check its name on ollama.com/library.'
            unknown.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Ollama kennt kein Modell namens qwen9. Prüfe den Namen auf ollama.com/library.'
            brokeOff.words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'Ollama no pudo descargar qwen3:8b: connection reset'

        and: 'when the connection to Ollama ended instead, it says that what arrived is not lost'
            new OllamaSetup.Says.Failed(new OllamaSetup.Failure.StoppedDownloading('qwen3:8b')).words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    'The download of qwen3:8b broke off. What arrived is kept: get it again to go on from there.'

        and: 'without an internet connection, it says what to check'
            new OllamaSetup.Says.Failed(new OllamaSetup.Failure.OllamaComNotReached()).words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) ==
                    "ollama.com could not be reached. Check this computer's internet connection, then try again."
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
            found.lookUps().of(found.settings()).note(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The model server offers 2 models.'
            found.lookUps().of(found.settings()).note(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Der Modellserver bietet 2 Modelle an.'
            found.lookUps().of(found.settings()).note(new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)) == '模型服务器提供 2 个模型。'

        and: 'while it asks, it says so'
            local.askingForModels(local.settings()).with { it.lookUps().of(it.settings()) }.note(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'Consultando los modelos…'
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
            jafar.status(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'using read'
            jafar.status(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'benutzt read'
            jafar.status(new Lang(Lang.Spoken.JAPANESE, Lang.Tone.PLAYFUL)) == 'read を使っています'

        and: 'so are the steps of waking, and a step its lamp reports stays as oillamp put it'
            new Genie.Activity.MakingTheSandbox().words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) == 'creando el sandbox; la primera vez tarda varios minutos'
            new Genie.Activity.LampSays('Pulling the base image').words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Pulling the base image'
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
            stopped.activity().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == "The genie's sandbox stopped: exit code 137"
            stopped.activity().words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Die Sandbox des Dschinns hat angehalten: exit code 137'

        and: 'a lamp that could not be joined goes on as it is, as the window says'
            new Genie.Broke.JoinFailed(new Genie.Broke.Failed('connection refused.')).words(new Lang(Lang.Spoken.SPANISH, Lang.Tone.PLAYFUL)) ==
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
            saved.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Saved as a moment of the history: before the refactor. The history page brings the genie back to it.'
            stopped.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Stopped before the answer was done.'

        and: 'and in German, once the user picks it'
            saved.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Als Stand im Verlauf gespeichert: before the refactor. Auf der Verlaufsseite bringst du den Dschinn dorthin zurück.'
            stopped.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Angehalten, bevor die Antwort fertig war.'

        and: 'what the user and the genie wrote is said as they wrote it'
            chat.entries()*.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)).subList(1, 3) == ['hi', 'Half']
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
            refused.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'The model service refused the key (401): invalid api key.'
            refused.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == 'Der Modelldienst hat den Schlüssel abgelehnt (401): invalid api key.'
            refused.words(new Lang(Lang.Spoken.CHINESE, Lang.Tone.PLAYFUL)) == '模型服务拒绝了该密钥（401）：invalid api key.'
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
            chat.entries()*.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == ['handed you a file, 312 bytes', 'you gave the genie this file, in ~/inbox']
            chat.entries()*.words(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL)) == ['hat dir eine Datei gegeben, 312 Bytes', 'du hast dem Dschinn diese Datei gegeben, in ~/inbox']
    }

    def 'A new genie is named in the language Genies speaks, and keeps that name'() {
        reportInfo """
            Let's consider a user of Genies in German who adds a genie without naming it. It is
            called "Dschinn 1", as Genies speaks German. The name is the genie's from then on: it
            stays "Dschinn 1" when the user switches to English, as any name they chose would.
        """
        given: 'Genies, in German'
            def german = GeniesState.of(Tuple.of(Genie), Settings.defaults(), Optional.empty()).withLang(new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL))

        when: 'the user adds a genie without naming it, then switches to English'
            def added = german.add(Genie.named(german.freshName())).withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL))

        then: 'it is named in German, and keeps that name'
            added.genie().name() == 'Dschinn 1'

        and: 'the next one is named in English'
            added.freshName() == 'Genie 2'
    }

    /// The labels a combo box shows for its items, as its renderer words them now.
    private static List<String> renderedItems(JComboBox box) {
        List<String> items = []
        SwingUtilities.invokeAndWait {
            items = (0..<box.itemCount).collect { int i ->
                def cell = box.renderer.getListCellRendererComponent(null, box.getItemAt(i), i, false, false)
                cell instanceof JLabel ? cell.text : cell.toString()
            }
        }
        items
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
