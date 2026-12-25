package gui

import dev.cli.LampAguiServing
import dev.cli.LampAguiToken
import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Lang
import dev.gui.model.Settings
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Adding a login for a chat app on a genie\'s access page')
@Narrative('''
A chat app on a phone often has neither a camera nor a clipboard at hand for a 64-digit AG-UI
token. So the AG-UI part of a genie's access page offers two ways in: "Token", a random token
Genies makes, and "Username and password", a login. For a login the user types a username,
a password and the password again. Genies makes from them the token a chat app makes from the
same username and password (`docs/AGUI.md`, "Tokens from a username and a password"), and puts
the username and the token's SHA-256 into the lamp's `logins_as_sha256`. The password is kept
nowhere, and the token neither.

The form's rules live in `HostAccess.AguiLogin`, the choice of the way in `HostAccess.AguiWay`,
both in the genie's `HostAccess` beside the page's draft, and `Genies.addAguiLogin` makes the
login. Here the app is driven as its window drives it; its lamps are oillamp's real engine, in
this JVM, on a simulated machine, with a stand-in pi.
''')
@Subject([HostAccess.AguiLogin, HostAccess.AguiWay, Genies])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Adding_A_Login_For_A_Chat_App_Spec extends Specification {

    static final String ALICE_SHA256 = '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037'

    @TempDir Path tmp

    def 'The login form says what is wrong with what the user typed, a field at a time: #situation'() {
        reportInfo '''
            The form checks its fields in the order it shows them, and names the first mistake,
            in the words of the user's language. A username must be one a chat app can make: 1 to
            64 characters once the spaces around it are left out, without `|` or a control
            character. It must not be the username of a login the AG-UI part has already, here
            `alice`. The password needs at least 12 characters, as Genies writes the login and a
            short password is quickly guessed, and the repetition must be the same. A field the
            user has not typed into yet says nothing, so that an empty form is not covered in
            mistakes. Only a form with every field filled and no mistake is ready for Add.
        '''
        given: 'the AG-UI part with the login of `alice`, and the login form as the user filled it'
            var agui = HostAccess.Agui.DEFAULTS.withLogin(new LampAguiToken.Login('alice', ALICE_SHA256))
            var form = HostAccess.AguiLogin.EMPTY.withUsername(username).withPassword(password).withRepeat(repeat)

        expect: 'the form names #said, and is ready for Add only without a mistake and with every field filled'
            form.mistake(agui).map { it.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) }.orElse('nothing') == said
            form.ready(agui) == ready

        where:
            situation                                | username       | password             | repeat               || said                                         | ready
            'nothing typed yet'                      | ''             | ''                   | ''                   || 'nothing'                                    | false
            'a username alone'                       | 'bob'          | ''                   | ''                   || 'nothing'                                    | false
            'a username with a bar'                  | 'b|b'          | ''                   | ''                   || 'A username has 1 to 64 characters, without |' | false
            'a username of spaces'                   | '   '          | 'long enough pass'   | 'long enough pass'   || 'A username has 1 to 64 characters, without |' | false
            'a username of 65 letters'               | 'b' * 65       | ''                   | ''                   || 'A username has 1 to 64 characters, without |' | false
            'the username of the login there'        | 'alice'        | 'long enough pass'   | 'long enough pass'   || 'This username is taken'                       | false
            'that username with spaces around it'    | ' alice '      | 'long enough pass'   | 'long enough pass'   || 'This username is taken'                       | false
            'that username in other case'            | 'Alice'        | 'long enough pass'   | 'long enough pass'   || 'nothing'                                    | true
            'a password of 11 characters'            | 'bob'          | 'eleven char'        | ''                   || 'A password has at least 12 characters'        | false
            'a repetition that differs'              | 'bob'          | 'long enough pass'   | 'long enough pas'    || 'Type the password twice the same'             | false
            'a password not repeated yet'            | 'bob'          | 'long enough pass'   | ''                   || 'nothing'                                    | false
            'everything right'                       | 'bob'          | 'long enough pass'   | 'long enough pass'   || 'nothing'                                    | true
    }

    def 'Every mistake of the login form is worded in every language Genies speaks'() {
        reportInfo '''
            Genies speaks English, German, Spanish, Japanese and Chinese, and the login form names
            its mistakes in the one the user chose. Each of the four mistakes has its own words in
            each language.
        '''
        expect: 'each mistake has words in each language, and no two mistakes have the same words in one language'
            Lang.Spoken.values().every { spoken ->
                Lang.Tone.values().every { tone ->
                    var lang = new Lang(spoken, tone)
                    var said = [new HostAccess.LoginMistake.UsernameDoesNotFit(), new HostAccess.LoginMistake.UsernameTaken(),
                                new HostAccess.LoginMistake.PasswordTooShort(), new HostAccess.LoginMistake.PasswordsDiffer()]
                                .collect { it.words(lang) }
                    said.every { !it.isBlank() } && said.toSet().size() == 4
                }
            }
    }

    def 'Leaving the login form for "Token" forgets what the user typed into it, the passwords too'() {
        reportInfo '''
            A password the user typed and did not add must not linger in Genies' state, where it
            could reach a log or a screen. So choosing "Token" again empties the login form, and a
            later return to "Username and password" starts with an empty form. The form
            prints no password either, should it reach a log while it holds one.
        '''
        given: 'the access of a genie with the login form chosen, and a username and a password typed into it'
            var access = HostAccess.UNREAD.withAguiWay(HostAccess.AguiWay.LOGIN)
                    .withAguiLogin(HostAccess.AguiLogin.EMPTY.withUsername('bob').withPassword('long enough pass').withRepeat('long enough pass'))

        expect: 'the form prints the username, and not the password'
            access.aguiLogin().toString().contains('bob')
            !access.aguiLogin().toString().contains('long enough pass')

        when: 'the user chooses "Token", then "Username and password" again'
            var token = access.withAguiWay(HostAccess.AguiWay.TOKEN)
            var back = token.withAguiWay(HostAccess.AguiWay.LOGIN)

        then: 'the form is empty both times'
            token.aguiLogin() == HostAccess.AguiLogin.EMPTY
            back.aguiLogin() == HostAccess.AguiLogin.EMPTY

        and: 'neither the form nor the way in is a change the page has to save'
            !back.changed()
    }

    def 'Add makes the login of `alice` from the contract\'s test vector, forgets the password, and Save writes the login into `logins_as_sha256`'() {
        reportInfo '''
            Let's consider a user who sets up a chat app on their phone for the genie Jafar. On the
            AG-UI part they choose "Username and password", type the username `alice` and the
            password `correct horse battery staple` twice, and press Add. Genies makes the login
            off Swing's event thread, as that takes about half a second: the form drops the
            passwords at once, and holds the username alone meanwhile. Then the draft has the
            login of `alice` with the SHA-256 that the contract's test vector gives, the form is
            empty, and the login waits to be saved like a new token. Save writes it into the
            lamp's file, which, as the Lamp API reads it, then lists the login, and no file of the
            lamp or of Genies holds the password.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            var sandbox = new ScenarioHost(tmp)
            sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'You said: ' + prompt } }
            var genie = Genie.named('Jafar')
            var jafar = genie.id()
            app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, genie), Settings.defaults(), sandbox.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { access(jafar) != null && app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { access(jafar).lamp() }

        when: 'the user chooses a server on this computer and "Username and password", and fills in the form'
            SwingUtilities.invokeAndWait {
                change(jafar) { it.withDraft(it.draft().withAgui(it.draft().agui().withServe(HostAccess.Serving.LOCAL)))
                                  .withAguiWay(HostAccess.AguiWay.LOGIN)
                                  .withAguiLogin(HostAccess.AguiLogin.EMPTY.withUsername('alice')
                                          .withPassword('correct horse battery staple').withRepeat('correct horse battery staple')) }
            }

        and: 'presses Add, and Genies reads the form as Add left it, on the event thread'
            HostAccess.AguiLogin right
            SwingUtilities.invokeAndWait {
                app.addAguiLogin(jafar)
                right = access(jafar).aguiLogin()
            }

        then: 'right after Add, before the login is made, the form holds the username alone: the passwords are gone'
            right == new HostAccess.AguiLogin('alice', '', '', true)

        when: 'the login is made'
            waitUntil { !access(jafar).aguiLogin().making() }

        then: 'the draft has the login of `alice` with the SHA-256 of the test vector, and the form is empty again'
            access(jafar).draft().agui().logins().toList() == [new LampAguiToken.Login('alice', ALICE_SHA256)]
            access(jafar).aguiLogin() == HostAccess.AguiLogin.EMPTY

        and: 'the login is a change to save, as a new token is'
            access(jafar).aguiChanged()

        when: 'the user presses the AG-UI part\'s Save'
            SwingUtilities.invokeAndWait { app.saveAgui(jafar) }
            waitUntil { !access(jafar).busy() && !access(jafar).changed() }

        then: 'the lamp\'s file serves on this computer to the login of `alice`, as the Lamp API reads it'
            var agui = sandbox.settingsPage(app.lampOf(jafar)).config().agui()
            agui.serve() == LampAguiServing.LOCAL
            agui.logins().toList() == [new LampAguiToken.Login('alice', ALICE_SHA256)]

        and: 'no file of the lamp, and none on Genies\' shelf, holds the password'
            filesHolding(sandbox.home, 'correct horse battery staple').isEmpty()

        cleanup:
            quit()
    }

    def 'A login is removed from the AG-UI part by its username'() {
        reportInfo '''
            The AG-UI part lists a login by its username, and its remove button takes the login of
            that username out of the draft, leaving the other logins and the tokens. A chat app
            that signs in with the removed login is refused once the part is saved.
        '''
        given: 'the AG-UI part with a token and the logins of `alice` and `Zoë`'
            var zoe = LampAguiToken.Login.of('Zoë', 'pássword with spaces  ')
            var agui = HostAccess.Agui.DEFAULTS.withToken('ab' * 32)
                    .withLogin(new LampAguiToken.Login('alice', ALICE_SHA256)).withLogin(zoe)

        when: 'the user removes the login of `alice`'
            var left = agui.withoutLogin('alice')

        then: 'the login of `Zoë` and the token are left'
            left.logins()*.username() == ['Zoë']
            left.hashes().toList() == ['ab' * 32]
            !left.hasLogin('alice')
    }

    Genies app

    private HostAccess access(UUID genie) { app.state().get().find(genie).map { it.hostAccess() }.orElse(null) }

    private void change(UUID genie, Closure<HostAccess> how) {
        app.state().update { it.update(genie) { g -> g.withHostAccess(how(g.hostAccess())) } }
    }

    private void quit() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    private static List<Path> filesHolding(Path root, String text) {
        try (var all = Files.walk(root)) {
            return all.filter { Files.isRegularFile(it) && !Files.isSymbolicLink(it) && Files.size(it) < 1_000_000 }
                      .filter { new String(Files.readAllBytes(it), 'UTF-8').contains(text) }
                      .toList()
        }
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError('never happened' as Object)
    }
}
