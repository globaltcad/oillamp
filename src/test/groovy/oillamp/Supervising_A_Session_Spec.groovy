package oillamp

import dev.cli.LampSessionStatus
import dev.cli.LampWebPort

import dev.cli.LampExitStatus
import dev.cli.LampEvent
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.net.InetSocketAddress
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

@Title('Supervising a session')
@Narrative('''
A whole session, run by the supervisor: the `oillamp at` process that starts the sandbox, opens
the windows, watches the sandbox while the session runs, and removes everything when it ends.

These scenarios run a whole session. The container is simulated, but nothing else is: the relays
bind real Unix sockets, the simulated terminal really connects through the primary relay and then
closes, and the simulated user ends the session through its real control socket, as
`oillamp stop` does. The supervisor's whole job happens between processes, so a test that replaced
the sockets with stand-ins would test only the stand-ins.
''')
@Subject(OilLamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Supervising_A_Session_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def 'A session opens two new windows, and leaves the terminal oillamp was started from alone'() {
        reportInfo """
            The terminal someone typed `oillamp at` into goes on printing what the session does,
            so it is where they look to find out what happened. A session that took that terminal
            over for the sandbox's shell would hide what they want to read. The user asked for
            this explicitly.

            So there are two windows, both new: one with the shell, one with the desktop. Neither
            of them is the terminal oillamp was started from.
        """
        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session ran, and ended with success'
            outcome.status() == LampExitStatus.SUCCESS

        and: 'two windows were opened, and oillamp said which was which'
            var windows = outcome.events().findAll { it instanceof LampEvent.WindowOpened }
            windows.size() == 2
            windows.any { it.what().contains('terminal') }
            windows.any { it.what().contains('viewer') }

        and: 'the shell window is a new window of the desktop\'s terminal program, ptyxis'
            var terminal = windows.find { it.what().contains('terminal') }.argv().toList()
            terminal.first() == 'ptyxis'
            terminal.contains('--new-window')

        and: 'it reaches the sandbox through the socket kept for that one window, and starts in `~/workspace`'
            terminal.any { it.contains('UNIX-CONNECT:') && it.contains('ssh-primary.sock') }
            terminal.any { it.contains('cd ~/workspace') }

        and: 'the viewer is pointed at the VNC socket, with no TCP port anywhere'
            var viewer = windows.find { it.what().contains('viewer') }.argv().toList()
            viewer.first() == 'vncviewer'
            viewer.last().endsWith('/sockets/infra/vnc.sock')
    }

    def 'Closing the shell window leaves the session running; it ends when the user says so'() {
        reportInfo """
            The shell window is one way into the session, not the session itself. Someone who
            closes it may want a new shell, or none for a while, and should not lose the sandbox
            for it. The session ends on Ctrl-C in the terminal oillamp was started from, when that
            terminal closes, or on `oillamp stop`. When it ends, everything the session created
            must go, the container, the sockets and the session file, or the next `oillamp at` on
            this lamp finds a name taken and a lock held, and cannot say why.

            The simulated shell window connects through the real relay and closes; the simulated
            user then runs `oillamp stop`. Nothing about the shutdown is simulated.
        """
        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'oillamp exits with success, since this is how a session is meant to end'
            outcome.status() == LampExitStatus.SUCCESS

        and: 'the window closing was reported, with how to open another shell, and ended nothing'
            var events = outcome.events().toList()
            var closed = events.findIndexOf { it instanceof LampEvent.Info
                                              && it.text().contains('the shell window closed') }
            closed >= 0
            events[closed].text().contains('the session keeps running')
            events[closed].text().contains('oillamp shell ')

        and: 'the session ended only when it was asked to, and says so in the closing summary'
            var summaryAt = events.findIndexOf { it instanceof LampEvent.Summary
                                                 && it.title().startsWith('session ') }
            summaryAt > closed
            events[summaryAt].lines().toList().any { it.contains('asked to stop by') }

        and: 'the container was asked to stop, with time to finalise the recording, and is gone'
            outcome.console().contains('stopping the sandbox — up to 15s')
            outcome.console().contains('(removed)')
            var sessionFile = host.lampPath().resolve('.oillamp/session.json')
            !java.nio.file.Files.exists(sessionFile)
    }

    def 'The summary "your session is up" says what runs, where it is, and every way to end it'() {
        reportInfo """
            Two windows have just appeared, and a container runs that the user cannot see into.
            The summary "your session is up" says what is going on, including two things that are
            easy to miss: that the agent can see exactly one directory of the lamp, and that there
            are three ways to end the session.
        """
        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'it printed the summary "your session is up"'
            var briefing = outcome.events().find { it instanceof LampEvent.Summary
                                                   && it.title() == 'your session is up' }
            briefing != null

        and: 'the summary gives the desktop\'s size, and the commands that open more shell and viewer windows'
            var lines = briefing.lines().toList().join('\n')
            lines.contains('1920x1080')
            lines.contains('oillamp view ')
            lines.contains('oillamp shell ')

        and: 'it names the one directory of the lamp the agent can see, and says it sees nothing else'
            lines.contains('agent-lamp-')
            lines.contains('and nothing else of this lamp')

        and: 'it says that this terminal goes on reporting, and the ways to end the session'
            lines.contains('keeps reporting the sandbox')
            lines.contains('Ctrl-C')
            lines.contains('oillamp stop ')
    }

    def 'When the desktop viewer will not open, oillamp warns, and the session goes on without it'() {
        reportInfo """
            The viewer is the window, `vncviewer`, that shows the sandbox's desktop. Its life does
            not depend on the session's, and this is why: a session with no view of the desktop
            still works. The shell works, the agent runs, the recording is made. Ending the session
            would throw that away over a window the user can open again with `oillamp view`.
        """
        given: 'a machine whose viewer refuses to start'
            host.machine { it.windowRefusing('vncviewer') }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session still ran, and still ended with success'
            outcome.status() == LampExitStatus.SUCCESS

        and: 'oillamp warned the user, with the command that failed'
            outcome.reported('OIL-VIEW-001')
            outcome.warnings().any { it.code().value() == 'OIL-VIEW-001' }

        and: 'the shell window was opened all the same'
            outcome.events().findAll { it instanceof LampEvent.WindowOpened }
                   .any { it.what().contains('terminal') }
    }

    def 'When the shell\'s terminal window will not open, oillamp ends the session'() {
        reportInfo """
            Oillamp opens the agent's shell in a new window of a terminal program, here ptyxis. A
            terminal that cannot open almost always means that the terminal setting is wrong, and
            it would be wrong in every session. So oillamp ends the session and reports
            `OIL-TERM-003`, with the exact command that would not start, so that the user fixes
            the setting now, rather than work around a missing window in every session.
        """
        given: 'a machine whose terminal emulator refuses to start'
            host.machine { it.windowRefusing('ptyxis') }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session failed, with `SESSION_FAILED` rather than a general error'
            outcome.status() == LampExitStatus.SESSION_FAILED

        and: 'the reason names the terminal, and quotes what was run'
            outcome.reported('OIL-TERM-003')
            outcome.errors().any { problem ->
                problem.evidence().any { it.toString().contains('ptyxis') }
            }

        and: 'the sandbox was not left behind'
            var sessionFile = host.lampPath().resolve('.oillamp/session.json')
            !java.nio.file.Files.exists(sessionFile)
    }

    def 'Oillamp gives up on a terminal window that opens but never connects, and frees the lamp'() {
        reportInfo """
            Let's consider a terminal program that starts, and shows its window, while the ssh
            inside it fails on something of its own. Nothing is wrong with the sandbox or with
            oillamp, and the session would wait for a shell that never comes, holding the lamp's
            lock all the while, so that no other session could start on the lamp.

            So oillamp waits at most `timeouts.terminal_connect_seconds`, and then reports
            `OIL-TERM-002`. That rule needs time to pass, so this scenario runs on a clock that
            moves.
        """
        given: 'a terminal that opens and never reaches the sandbox, and a terminal timeout of one second'
            host.machine { it.terminalThatNeverConnects().clockRuns()
                                .windowsStayOpenFor(Duration.ofSeconds(10)) }
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [timeouts]
                terminal_connect_seconds = 2
            """.stripIndent())

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'oillamp gives up, rather than wait, and says what it waited for'
            outcome.status() == LampExitStatus.SESSION_FAILED
            outcome.reported('OIL-TERM-002')

        and: 'the lamp is free again: a second `oillamp at` is not refused as busy'
            var second = host.oillamp.run('at', host.lampPath().toString())
            second.status() != LampExitStatus.LAMP_BUSY
    }

    def '`oillamp at` calls a lamp busy without naming a session, while its lock is held and it has no `session.json`'() {
        reportInfo """
            Let's consider a lamp whose lock, the operating-system lock on `.oillamp/lock`, is
            held while no session is open on it. A session takes the lock before it starts the
            sandbox, and keeps it after it has closed, while it saves the lamp; `oillamp save`
            takes it while it saves. Only an open session writes `.oillamp/session.json`, with
            its supervisor's pid and the time it started.

            A second `oillamp at` in such a moment is refused with `OIL-LOCK-001` and exit code 4,
            as when a session runs. But no session is there for the problem to name, nor one to
            view, open a shell in or stop. So the problem is titled "Lamp is busy", says neither
            "supervisor pid" nor "an earlier time", offers no command, and tells the user to wait
            until whatever holds the lamp is done.

            The engine runs in this scenario's JVM, so the scenario holds the lock from that JVM
            too, on a channel of its own; `oillamp at` cannot take a lock the JVM already holds,
            just as it cannot take one another process holds.
        """
        given: 'a lamp on which one `oillamp at` session ran and ended, which leaves `.oillamp/lock` and no `session.json`'
            assert host.oillamp.run('at', host.lampPath().toString()).status() == LampExitStatus.SUCCESS
            assert !Files.exists(host.lampPath().resolve('.oillamp/session.json'))

        and: 'the lamp\'s lock, held by the scenario'
            var channel = FileChannel.open(host.lampPath().resolve('.oillamp/lock'),
                                           StandardOpenOption.READ, StandardOpenOption.WRITE)
            var held = channel.lock()

        when: '`oillamp at` starts a session on the lamp'
            var refused = host.oillamp.run('at', host.lampPath().toString())
            var problem = refused.events().find { it instanceof LampEvent.Failure }?.problem()

        then: 'it is refused as busy, with `OIL-LOCK-001` and exit code 4'
            refused.status() == LampExitStatus.LAMP_BUSY
            problem.code().value() == 'OIL-LOCK-001'

        and: 'the problem is titled "Lamp is busy", and names no session'
            problem.title() == 'Lamp is busy'
            !problem.whatHappened().contains('supervisor pid')
            !problem.whatHappened().contains('an earlier time')

        and: 'its one fix is to wait until whatever holds the lamp is done, with no command'
            problem.fixes()*.description() == ['wait until it is done, then try again; a first start that builds '
                                               + 'the sandbox image can take many minutes']
            problem.fixes()*.command() == [Optional.empty()]

        when: 'the scenario lets go of the lock, and `oillamp at` starts a session again'
            held.release()
            channel.close()
            var again = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session runs, and ends with success'
            again.status() == LampExitStatus.SUCCESS

        cleanup:
            channel?.close()
    }

    def '`oillamp at --no-viewer` opens the shell window and nothing else'() {
        reportInfo """
            For someone who runs an agent on a machine they are not sitting at, or who does not
            want a desktop window in the way. The session is otherwise the same: the viewer is how
            the user watches, not part of how the session works.
        """
        given: 'windows that stay open for less than half a second'
            host.machine { it.windowsStayOpenFor(Duration.ofMillis(400)) }

        when: '`oillamp at --no-viewer` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString(), '--no-viewer')

        then: 'the session ended with success, and opened one window: the shell\'s'
            outcome.status() == LampExitStatus.SUCCESS
            var windows = outcome.events().findAll { it instanceof LampEvent.WindowOpened }
            windows.size() == 1
            windows.first().what().contains('terminal')
    }

    def 'The terminal oillamp was started from goes on reporting the health of the sandbox'() {
        reportInfo """
            Checking the sockets only at the start is not enough: a desktop that died an hour into
            a session would look fine to any check that does less than connect. The user asked
            for this too.

            So while the session runs, it keeps connecting to all three sockets, the desktop, the
            shell and the egress proxy, and says so in the terminal it was started from.
            Connecting is the only check that tells a server from a file with the right name,
            which is also why oillamp reports `OIL-SANDBOX-004` at the start when a socket file is
            there, but nothing answers on it.
        """
        given: 'a session that stays up long enough to report on itself'
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(4)) }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session ended with success'
            outcome.status() == LampExitStatus.SUCCESS

        and: 'it went on checking that all three sockets still answer'
            outcome.console().contains('desktop, shell and network all still answering')

        and: 'and reported how long the session had been up, and where to ask for more'
            outcome.console().contains('oillamp status ')
    }

    def 'A sandbox that dies during a session ends it, says so, and leaves nothing behind'() {
        reportInfo """
            The container's first process stops the sandbox when a part the human depends on
            dies: the compositor, the desktop server, the recorder or a network bridge. Otherwise
            the user would go on typing into a shell attached to a desktop nobody can see. The
            supervisor notices within seconds, ends the session with its own exit status, names
            the sandbox's exit code, and still removes everything the session made.
        """
        given: 'a sandbox that exits a second after it started, while the shell is still open'
            host.machine {
                it.windowsStayOpenFor(Duration.ofSeconds(60))
                  .sandboxDiesAfter(Duration.ofSeconds(1))
            }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session ends as failed, not as a normal stop'
            outcome.status() == LampExitStatus.SESSION_FAILED

        and: 'the summary says why, with the sandbox\'s own exit code'
            outcome.console().contains('the sandbox container exited (code 70)')

        and: 'the container and the session\'s files were still removed'
            outcome.console().contains('(removed)')
            !java.nio.file.Files.exists(host.lampPath().resolve('.oillamp/session.json'))
    }

    def 'A bug that breaks the session\'s event loop still ends the session, and removes the sandbox'() {
        reportInfo """
            One thread of oillamp's, the event loop, decides when a session ends. If a bug made it
            fail, nothing would stop the sandbox, and oillamp would then wait many minutes on its
            way out for a loop that was gone. So a failing event loop is reported as a bug, and
            the session is shut down at once, as for any other ending.

            Here the bug is in a listener, code that receives oillamp's events as they happen, as
            a program built on oillamp listens to the session. The listener fails the moment the
            session is up, and it is called on the event loop's thread.
        """
        given: 'a listener that fails once, when the session is up'
            var failed = new java.util.concurrent.atomic.AtomicBoolean()
            var oillamp = host.oillamp.observedBy { event ->
                if (event instanceof LampEvent.SessionStateChanged && event.status().state() == 'running'
                        && failed.compareAndSet(false, true))
                    throw new IllegalStateException('the listener broke')
            }

        when: '`oillamp at` runs a session with that listener'
            var outcome = oillamp.run('at', host.lampPath().toString())

        then: 'the bug is reported as one'
            outcome.status() == LampExitStatus.ERROR
            outcome.reported('OIL-INTERNAL-001')
            outcome.console().contains('the listener broke')

        and: 'the session ended the way every session does, and says why'
            outcome.console().contains('oillamp itself failed')
            outcome.console().contains('(removed)')
            outcome.events().any { it instanceof LampEvent.SessionStateChanged && it.status().state() == 'stopped' }
            !java.nio.file.Files.exists(host.lampPath().resolve('.oillamp/session.json'))
    }

    def 'Oillamp refuses a second connection to the shell window\'s socket, and the session goes on'() {
        reportInfo """
            The socket the shell window connects through accepts exactly one connection per
            session, because that connection is what tells oillamp the user's shell is up. The
            socket is outside anything the sandbox can see, so a second connection is a mistake on
            the host, such as a copied ssh command. Oillamp refuses it with the warning
            `OIL-SSH-002`, which points to `oillamp shell`, and the session goes on.
        """
        given: 'a session whose shell window stays open'
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', host.lampPath().toString()) }
            waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }

        when: 'something else connects to the shell window\'s socket'
            var primary = java.nio.file.Files.list(host.runtime.resolve('oillamp')).toList().first()
                                                 .resolve('run/ssh-primary.sock')
            java.nio.channels.SocketChannel.open(java.net.UnixDomainSocketAddress.of(primary)).close()

        then: 'oillamp refuses it with a warning that names `oillamp shell`'
            waitUntil { reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-SSH-002' } }
            reported.find { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-SSH-002' }
                    .problem().toString().contains('oillamp shell')

        and: 'the session is still running'
            session.alive

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            session?.join(20_000)
    }

    def 'oillamp publishes opencode\'s port as a link on this machine, and a connection to it reaches the web server in the sandbox'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` has no `[web]` section, so that it publishes
            opencode's port 4096. Inside the sandbox, a bridge serves that port on the Unix socket
            `web-opencode.sock` in the lamp's socket directory. On this machine, the session listens
            on a TCP port of the loopback address 127.0.0.1, picked anew each session so that two
            lamps never ask for the same one, and copies each connection to that socket.

            When the session is up, oillamp reports the link as `LampEvent.WebPublished`, which the
            terminal prints and an application receives: `http://<lamp id>.localhost:<port>/`.
            Browsers send every `*.localhost` name to the loopback address, and a host name of its
            own gives each lamp's pages their own cookies. The same port is in the session's state,
            `LampSessionStatus.webPorts`, for an application that joins later.

            In this scenario the container is simulated, so a small server in the scenario stands
            in for the sandbox's bridge on `web-opencode.sock`. It answers "pong" to "ping". The
            scenario connects to the published port as a browser would, and the bytes must go
            through in both directions.
        """
        given: 'a session for a lamp without `[web]`, whose shell window stays open'
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', lamp.toString()) }
            waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }

        and: 'a stand-in for the sandbox\'s bridge on `web-opencode.sock`, which answers "pong" to "ping"'
            var runtimeOfTheLamp = java.nio.file.Files.list(host.runtime.resolve('oillamp')).toList().first()
            var agentId = runtimeOfTheLamp.fileName.toString()
            var bridge = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)
            bridge.bind(java.net.UnixDomainSocketAddress.of(runtimeOfTheLamp.resolve('sockets/infra/web-opencode.sock')))
            var heard = new java.util.concurrent.CompletableFuture<String>()
            Thread.start {
                try (var channel = bridge.accept()) {
                    heard.complete(new String(java.nio.channels.Channels.newInputStream(channel).readAllBytes(), 'UTF-8'))
                    channel.write(java.nio.ByteBuffer.wrap('pong'.getBytes('UTF-8')))
                }
            }

        when: 'oillamp reports the published port'
            var event = reported.find { it instanceof LampEvent.WebPublished } as LampEvent.WebPublished
            var published = event.port()

        then: 'it is `opencode`, port 4096 in the sandbox, with a link to `<lamp id>.localhost` on the port oillamp listens on'
            published.name() == 'opencode'
            published.sandboxPort() == 4096
            published.link() == URI.create("http://${agentId}.localhost:${published.hostPort()}/")

        and: 'it says the lamp listed it, rather than the agent opening it, and names no program, since nothing needs to listen there yet'
            !event.openedByTheAgent()
            published.program() == ''

        and: 'the session\'s state lists the same port, for an application that joins later'
            waitUntil { reported.any { it instanceof LampEvent.SessionStateChanged && it.status().webPorts().contains(published) } }

        when: 'a client connects to 127.0.0.1 on that port, as a browser would, sends "ping" and finishes sending'
            var client = java.nio.channels.SocketChannel.open(new InetSocketAddress('127.0.0.1', published.hostPort()))
            client.write(java.nio.ByteBuffer.wrap('ping'.getBytes('UTF-8')))
            client.shutdownOutput()
            var answer = new String(java.nio.channels.Channels.newInputStream(client).readAllBytes(), 'UTF-8')
            client.close()

        then: 'the stand-in heard "ping", and the client got "pong" back'
            heard.get(10, TimeUnit.SECONDS) == 'ping'
            answer == 'pong'

        cleanup:
            bridge?.close()
            host.oillamp.run('stop', lamp.toString())
            session?.join(20_000)
    }

    def '`--spawn-opencode-web` prints a sign-in link and respects startup window flags: #extraOptions'() {
        reportInfo '''
            Oillamp asks OpenCode for a one-time sign-in code and builds a link from the host
            address of the published `opencode` port. Oillamp prints the link in the terminal
            that ran `oillamp at` and keeps the code out of the session events that
            `oillamp follow` receives.

            With no window flags, Oillamp opens the shell and desktop viewer and tries the browser opener.
            With `--no-shell --no-viewer`, it tries only the browser opener, even with no terminal
            emulator and no `tigervnc-viewer` package. With `--no-windows`, it prints the link
            without opening any windows. The simulated browser opener fails, so `OIL-WEB-003`
            shows which starts attempted to open the browser.
        '''
        given: 'a lamp that publishes sandbox port `5174` as `opencode`, a simulated OpenCode server that returns a sign-in code, and an `xdg-open` command that fails to launch'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[web]\npublish = "listed"\nports = { opencode = 5174 }\n')
            var shell = "--user agent --workdir /home/agent/workspace --env HOME=/home/agent --env OPENCODE_PASSWORD oillamp-${AGENT_ID} " +
                    'bash -c . /etc/profile.d/oillamp.sh; exec opencode "$@" opencode '
            host.machine {
                it.generatedAgentId(AGENT_ID).windowsStayOpenFor(Duration.ofSeconds(60))
                  .commandSucceeding("podman exec ${shell}--version", 'opencode v2.4.3')
                  .commandSucceeding("podman exec --detach ${shell}serve --hostname 127.0.0.1 --port 5174", '')
                  .commandFailing('podman exec --detach', 125, 'unexpected command')
                  .commandSucceeding("podman exec ${shell}api --server http://127.0.0.1:5174 POST /api/pair", '{"code":"sample-code"}')
                  .windowRefusing('xdg-open')
                if (extraOptions.contains('--no-shell')) it.withoutTerminals().withoutPackages('tigervnc-viewer')
                it
            }
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var result = new java.util.concurrent.CompletableFuture<OilLamp.Outcome>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }

        when: 'the user runs `oillamp at <dir> --spawn-opencode-web --no-install` with the listed window flags, then stops the session after the browser attempt, if any'
            var args = ['at', lamp.toString(), '--spawn-opencode-web', '--no-install'] + extraOptions
            var session = Thread.start { result.complete(oillamp.run(args as String[])) }
            waitUntil { result.isDone() || reported.any { it instanceof LampEvent.Ok && it.text().startsWith('OpenCode is ready') } }
            if (result.isDone()) throw new AssertionError(result.get().console() as Object)
            if (opensBrowser) waitUntil { reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-WEB-003' } }
            host.oillamp.run('stop', lamp.toString())
            var outcome = result.get(20, TimeUnit.SECONDS)

        then: 'Oillamp prints the sign-in URL at the host address for sandbox port `5174` and omits the code from session events'
            var port = (reported.find { it instanceof LampEvent.WebPublished } as LampEvent.WebPublished).port()
            port.sandboxPort() == 5174
            outcome.console().contains(port.link().resolve('/auth/connect/sample-code').toString())
            !reported.any { it.toJson().contains('sample-code') }

        and: 'the session exits successfully; `OIL-WEB-003` marks a browser attempt, and Oillamp reports two windows by default or none when both the shell and viewer are suppressed'
            outcome.reported('OIL-WEB-003') == opensBrowser
            reported.count { it instanceof LampEvent.WindowOpened } == otherWindows
            outcome.succeeded()

        cleanup:
            if (session?.alive) {
                host.oillamp.run('stop', lamp.toString())
                session.join(20_000)
            }

        where:
            extraOptions                 | opensBrowser | otherWindows
            []                           | true         | 2
            ['--no-windows']             | false        | 0
            ['--no-shell', '--no-viewer'] | true         | 0
    }

    def '`oillamp at <dir> --no-shell` opens the desktop viewer without a terminal emulator'() {
        reportInfo '''
            A user who wants to watch the sandbox desktop can use `--no-shell` to keep the
            desktop viewer and skip the startup shell window. Oillamp brings the session up
            without a terminal emulator and prints how to attach a shell later.
        '''
        given: 'a host with a graphical session but no terminal emulator'
            host.machine { it.withoutTerminals().windowsStayOpenFor(Duration.ofSeconds(60)) }
            var lamp = host.lampPath()
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var result = new java.util.concurrent.CompletableFuture<OilLamp.Outcome>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }

        when: 'the user runs `oillamp at <dir> --no-shell`, waits for the startup summary, and runs `oillamp stop <dir>`'
            var session = Thread.start { result.complete(oillamp.run('at', lamp.toString(), '--no-shell')) }
            waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }
            host.oillamp.run('stop', lamp.toString())
            var outcome = result.get(20, TimeUnit.SECONDS)

        then: 'the session exits successfully, Oillamp opens only the desktop viewer, and the console shows `oillamp shell <dir>` for attaching later'
            outcome.succeeded()
            reported.findAll { it instanceof LampEvent.WindowOpened }*.what() == ['the desktop viewer']
            outcome.console().contains('none — attach with `oillamp shell ' + lamp + '`')

        cleanup:
            if (session?.alive) {
                host.oillamp.run('stop', lamp.toString())
                session.join(20_000)
            }
    }

    def '`[open_on_start]` says what `oillamp at` opens, and an option decides otherwise for one session: #settings with #options'() {
        reportInfo '''
            A user who works with OpenCode in the browser does not want to type the same options at
            every start, so `[open_on_start]` in `oillamp.toml` says whether the shell window, the
            desktop viewer and OpenCode open. An option typed with `oillamp at` wins over the
            setting for its own part and leaves the other parts as the file says.

            `--no-windows` closes all of them for one session. OpenCode is still started when the
            file asks for it, and its link printed, but no browser opens. The simulated browser
            opener fails, so `OIL-WEB-003` shows which starts tried to open the browser.
        '''
        given: 'a lamp with the settings, and a simulated OpenCode that returns a sign-in code'
            var lamp = host.lampPath()
            host.givenConfig(lamp, "schema_version = 1\nopen_on_start = { ${settings} }\n")
            var shell = "--user agent --workdir /home/agent/workspace --env HOME=/home/agent --env OPENCODE_PASSWORD oillamp-${AGENT_ID} " +
                    'bash -c . /etc/profile.d/oillamp.sh; exec opencode "$@" opencode '
            host.machine {
                it.generatedAgentId(AGENT_ID).windowsStayOpenFor(Duration.ofSeconds(60))
                  .commandSucceeding("podman exec ${shell}--version", 'opencode v2.4.3')
                  .commandSucceeding("podman exec --detach ${shell}serve --hostname 127.0.0.1 --port 4096", '')
                  .commandSucceeding("podman exec ${shell}api --server http://127.0.0.1:4096 POST /api/pair", '{"code":"sample-code"}')
                  .windowRefusing('xdg-open')
            }
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var result = new java.util.concurrent.CompletableFuture<OilLamp.Outcome>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }

        when: 'the user runs `oillamp at <dir>` with the options, and stops the session once everything has opened'
            var args = ['at', lamp.toString()] + options
            var session = Thread.start { result.complete(oillamp.run(args as String[])) }
            waitUntil { result.isDone() || reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }
            if (link) waitUntil { result.isDone() || reported.any { it instanceof LampEvent.Ok && it.text().startsWith('OpenCode is ready') } }
            if (browser) waitUntil { result.isDone() || reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-WEB-003' } }
            host.oillamp.run('stop', lamp.toString())
            var outcome = result.get(20, TimeUnit.SECONDS)

        then: 'exactly the expected windows opened'
            outcome.succeeded()
            reported.count { it instanceof LampEvent.WindowOpened && it.what() == 'the desktop viewer' } == (viewer ? 1 : 0)
            reported.count { it instanceof LampEvent.WindowOpened } == windows

        and: 'OpenCode\'s link was printed, and a browser tried, only where expected'
            outcome.console().contains('/auth/connect/sample-code') == link
            outcome.reported('OIL-WEB-003') == browser

        cleanup:
            if (session?.alive) {
                host.oillamp.run('stop', lamp.toString())
                session.join(20_000)
            }

        where:
            settings                                           | options                                   || windows | viewer | link  | browser
            'shell = false, viewer = false, opencode_web = true' | []                                        || 0       | false  | true  | true
            'shell = false, viewer = false, opencode_web = true' | ['--spawn-viewer']                        || 1       | true   | true  | true
            'shell = false, viewer = false, opencode_web = true' | ['--spawn-shell', '--no-opencode-web']    || 1       | false  | false | false
            'shell = false, viewer = false, opencode_web = true' | ['--no-windows']                          || 0       | false  | true  | false
            'viewer = false'                                    | []                                        || 1       | false  | false | false
            'opencode_web = true'                               | ['--no-shell']                            || 1       | true   | true  | true
    }

    def 'A lamp whose `[open_on_start]` asks for OpenCode without publishing its port is refused, and `--no-opencode-web` starts it'() {
        reportInfo '''
            Nobody typed `--spawn-opencode-web` here, so a message about that option would puzzle
            the user. Oillamp names the setting that asks for OpenCode, and the option that starts
            the lamp without it.
        '''
        given: 'a lamp that asks for OpenCode at its start and publishes no web ports'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[open_on_start]\nopencode_web = true\n[web]\npublish = "off"\n')

        when: 'the user runs `oillamp at <dir> --no-windows`'
            var outcome = host.oillamp.run('at', lamp.toString(), '--no-windows')

        then: 'Oillamp fails with `OIL-WEB-001`, and names the setting and the way out'
            !outcome.succeeded()
            outcome.reported('OIL-WEB-001')
            outcome.console().contains('opencode_web = true under [open_on_start]')
            outcome.console().contains('--no-opencode-web')

        when: 'the user previews the lamp with `--no-opencode-web`'
            var without = host.oillamp.run('at', lamp.toString(), '--no-windows', '--no-opencode-web', '--dry-run')

        then: 'nothing stands in its way'
            without.succeeded()
    }

    def '`oillamp at <dir> --spawn-opencode-web` fails when web publishing is off'() {
        reportInfo '''
            The browser reaches OpenCode inside the lamp through a published port. When the
            lamp sets `web.publish = "off"`, Oillamp rejects `--spawn-opencode-web` and points
            the user to `web.ports` before starting a container.
        '''
        given: 'a lamp whose `oillamp.toml` sets `web.publish` to `"off"`'
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[web]\npublish = "off"\n')

        when: 'the user runs `oillamp at <dir> --spawn-opencode-web --no-windows`'
            var outcome = host.oillamp.run('at', lamp.toString(), '--spawn-opencode-web', '--no-windows')

        then: 'Oillamp fails with `OIL-WEB-001`, mentions `web.ports`, and reports no container start step'
            !outcome.succeeded()
            outcome.reported('OIL-WEB-001')
            outcome.console().contains('web.ports')
            !outcome.stepKinds().contains('RunContainer')
    }

    def '`--dry-run` previews OpenCode web startup without opening a session'() {
        reportInfo '''
            When the user previews a new lamp with `--spawn-opencode-web`, Oillamp describes
            starting OpenCode 2, printing a one-time sign-in link, and opening the link in
            the default browser. Oillamp prints no sign-in URL and creates no lamp directory.
        '''
        when: 'the user runs `oillamp at <dir> --spawn-opencode-web --dry-run` for a new lamp'
            var lamp = host.lampPath()
            var outcome = host.oillamp.run('at', lamp.toString(), '--spawn-opencode-web', '--dry-run')

        then: 'Oillamp prints the OpenCode startup plan, with no sign-in URL, session opened event, window opened event, or lamp directory'
            outcome.succeeded()
            outcome.console().contains('would start OpenCode 2, print a one-time sign-in link, and open it in the default browser')
            !outcome.console().contains('/auth/connect/')
            !outcome.events().any { it instanceof LampEvent.SessionOpened || it instanceof LampEvent.WindowOpened }
            java.nio.file.Files.notExists(lamp)
    }

    def 'When nothing in the sandbox takes a connection to a published web server, oillamp says once how to start it'() {
        reportInfo """
            Let's consider a lamp that publishes opencode's port 4096, and a person who opens its
            link before opencode's web interface runs in the sandbox, or after the bridge for it
            has stopped. A browser then opens one connection after another and gets nothing. The
            person must learn what to do: start the server in the sandbox, with
            `opencode serve --port 4096`. Removing the sandbox, the advice for a sandbox that does
            not answer at all, would be wrong here.

            So oillamp reports the warning `OIL-NET-013`, which names `opencode serve --port 4096`.
            Browsers retry, so it is reported once, and again only after a connection got through.
            In this scenario nothing serves the sandbox's `web-opencode.sock`, and two connections
            to the published port fail.
        """
        given: 'a session for a lamp without `[web]`, with nothing behind the sandbox\'s `web-opencode.sock`'
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', lamp.toString()) }
            waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }
            var published = reported.find { it instanceof LampEvent.WebPublished }.port()

        when: 'a browser connects to the published port twice'
            2.times {
                var client = java.nio.channels.SocketChannel.open(new InetSocketAddress('127.0.0.1', published.hostPort()))
                java.nio.channels.Channels.newInputStream(client).readAllBytes()
                client.close()
            }
            waitUntil { reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-013' } }
            Thread.sleep(500)

        then: 'oillamp warned with `OIL-NET-013` once, and the warning says to run `opencode serve --port 4096`'
            var warnings = reported.findAll { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-013' }
            warnings.size() == 1
            warnings.first().problem().toString().contains('opencode serve --port 4096')

        and: 'it gives no advice to remove the sandbox, and the session goes on'
            !warnings.first().problem().toString().contains('podman rm')
            session.alive

        cleanup:
            host.oillamp.run('stop', lamp.toString())
            session?.join(20_000)
    }

    /**
     * What the sandbox's `/proc/net/tcp` says in the scenarios about web servers the agent starts.
     * Three sockets: the agent (uid 1000) listening on 127.0.0.1:5173 (`0100007F:1435`); the infra
     * user (uid 1001) listening on every address, port 6000 (`00000000:1770`), as one of its bridges
     * would; and a connection of the agent's from port 5174 (state `01`, not listening).
     */
    static final String PROC_NET_TCP = """\
          sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
           0: 0100007F:1435 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41001 1 0000000000000000 100 0 0 10 0
           1: 00000000:1770 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1001        0 41002 1 0000000000000000 100 0 0 10 0
           2: 0100007F:1436 0100007F:9C40 01 00000000:00000000 00:00000000 00000000  1000        0 41003 1 0000000000000000 20 4 30 10 -1
        """.stripIndent()

    /** The lamp id the scenarios about web servers the agent starts give their lamp. */
    static final String AGENT_ID = 'k3v7x2ab'

    /**
     * Starts a session for a lamp with this `[web]`, whose sandbox's `/proc/net/tcp` is `procNetTcp`,
     * and where looking up the program on a port as the agent's user prints `program`; without
     * one, it prints nothing.
     */
    private Map startASessionWhoseAgentListens(String web, String procNetTcp = PROC_NET_TCP, String program = '') {
        host.machine {
            it.windowsStayOpenFor(Duration.ofSeconds(60))
              .generatedAgentId(AGENT_ID)
              .commandSucceeding("podman exec --user lamp oillamp-${AGENT_ID} cat /proc/net/tcp", procNetTcp)
              .commandSucceeding("podman exec --user 1000 oillamp-${AGENT_ID} sh -c", program)
        }
        var lamp = host.lampPath()
        host.givenConfig(lamp, 'schema_version = 1\n\n[web]\n' + web)
        var reported = new java.util.concurrent.CopyOnWriteArrayList<LampEvent>()
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        var session = Thread.start { oillamp.run('at', lamp.toString()) }
        waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }
        [lamp: lamp, reported: reported, session: session]
    }

    def 'With `web.publish = "any"`, oillamp publishes a web server the agent starts, and nothing of the infra user\'s'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "any"` under `[web]`, used as a
            personal assistant. The agent builds a small web site and starts its development server
            on 127.0.0.1, port 5173. The person should be able to open it in their browser without
            doing anything.

            Every two seconds the session reads the sandbox's `/proc/net/tcp` and `/proc/net/tcp6`,
            with `podman exec`. A port counts when its socket is listening, on the loopback or every
            address, and belongs to the agent's user, uid 1000 in the sandbox. That leaves out the
            infra user's sockets, such as the bridges of the proxy and the forwards, and a socket of
            the agent's that is a connection rather than a listener. A new port is published as
            `port-<number>`: the session starts a bridge on `web-port-5173.sock` in the sandbox, the
            same socat the sandbox starts for a listed port, listens on a loopback port of this
            machine, and reports `LampEvent.WebPublished`.

            Here the sandbox's `/proc/net/tcp` lists the agent's listener on 5173, a listener of the
            infra user (uid 1001) on 6000, and a connection of the agent's from 5174. A small server
            in the scenario stands in for the bridge on `web-port-5173.sock`, and answers "pong" to
            "ping".
        """
        given: 'a session for a lamp with `publish = "any"` and no ports of its own, whose agent listens on 5173'
            var started = startASessionWhoseAgentListens('publish = "any"\nports = {}\n')
            var reported = started.reported as List<LampEvent>

        and: 'a stand-in for the bridge on `web-port-5173.sock`, which answers "pong" to "ping"'
            var bridge = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)
            bridge.bind(java.net.UnixDomainSocketAddress.of(host.runtime.resolve("oillamp/${AGENT_ID}/sockets/infra/web-port-5173.sock")))
            Thread.start {
                try (var channel = bridge.accept()) {
                    java.nio.channels.Channels.newInputStream(channel).readAllBytes()
                    channel.write(java.nio.ByteBuffer.wrap('pong'.getBytes('UTF-8')))
                }
            }

        when: 'the session has looked into the sandbox a few times'
            waitUntil { reported.any { it instanceof LampEvent.WebPublished } }
            Thread.sleep(5_000)

        then: 'it published `port-5173`, port 5173 in the sandbox, and nothing else'
            var published = reported.findAll { it instanceof LampEvent.WebPublished }*.port()
            published*.name() == ['port-5173']
            published.first().sandboxPort() == 5173

        and: 'it says the agent opened it'
            reported.find { it instanceof LampEvent.WebPublished }.openedByTheAgent()

        and: 'the session\'s state lists it'
            reported.any { it instanceof LampEvent.SessionStateChanged && it.status().webPorts().contains(published.first()) }

        when: 'a client connects to its port on 127.0.0.1, sends "ping" and finishes sending'
            var client = java.nio.channels.SocketChannel.open(new InetSocketAddress('127.0.0.1', published.first().hostPort()))
            client.write(java.nio.ByteBuffer.wrap('ping'.getBytes('UTF-8')))
            client.shutdownOutput()
            var answer = new String(java.nio.channels.Channels.newInputStream(client).readAllBytes(), 'UTF-8')
            client.close()

        then: 'the answer came back from the stand-in in the sandbox'
            answer == 'pong'

        cleanup:
            bridge?.close()
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'oillamp never publishes port 2828, where `lamp fetch` drives its Firefox: a lamp that lists it is refused, and under `publish = "#publish"` the agent\'s listener there is never offered'() {
        reportInfo """
            Let's consider what happens on port 2828 inside the sandbox. `lamp fetch` runs entirely
            in the sandbox: its script, `lamp-fetch`, starts the sandbox's own headless Firefox and
            drives it over Marionette, Firefox's remote-control protocol, on 127.0.0.1:2828, for
            the seconds of a fetch. Firefox loads the page through the egress proxy, like
            everything else in the sandbox, and oillamp on the host plays no part in it.

            Nothing stops anything in the sandbox from listening on 2828; a server the agent
            started there would only collide with `lamp fetch`'s Firefox. What oillamp refuses is
            publishing 2828, that is, making it reachable from the person's browser through an
            oillamp link. While `lamp fetch`'s Firefox listens there, any page in that browser could
            send it Marionette commands and so remote-control it. Like 3128, the egress proxy, and
            3129, the way to the model service, 2828 is oillamp's own plumbing in the sandbox, not
            a web server for a person to open.

            So publishing it is refused both ways it could happen. A lamp whose `oillamp.toml` lists
            2828 in `web.ports` is refused by `oillamp config <dir> check` with `OIL-CONFIG-004`.
            And with `publish = "any"` or `"ask"`, the session never offers a listener on 2828,
            even though it belongs to the agent's user, as every port the session offers does. An
            offer is a `LampEvent.WebPublished` under `"any"` and a `LampEvent.WebPortAsked` under
            `"ask"`. Here the agent also listens on 5173, a development server's port, which the
            session does offer.
        """
        given: 'a lamp with `publish = "#publish"` that lists `fetch = 2828` in `web.ports`'
            var listing = host.lampPath('listing-2828')
            host.givenConfig(listing, "schema_version = 1\n\n[web]\npublish = \"$publish\"\nports = { fetch = 2828 }\n")

        when: '`oillamp config <dir> check` runs for it'
            var checked = host.oillamp.run('config', listing.toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `web.ports.fetch`, and says that `lamp fetch` drives its Firefox there'
            checked.status() == LampExitStatus.USAGE
            checked.reported('OIL-CONFIG-004')
            checked.console().contains('web.ports.fetch')
            checked.console().contains('`lamp fetch` drives its headless Firefox')

        when: 'a session runs for a lamp with `publish = "#publish"` and no listed ports, whose agent listens on 2828 and 5173'
            var tcp = PROC_NET_TCP.readLines().first() + '\n' +
                    '   0: 0100007F:0B0C 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41011 1 0000000000000000 100 0 0 10 0\n' +
                    '   1: 0100007F:1435 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41012 1 0000000000000000 100 0 0 10 0\n'
            var started = startASessionWhoseAgentListens("publish = \"$publish\"\nports = {}\n", tcp)
            var reported = started.reported as List<LampEvent>
            var offered = {
                reported.findResults { it instanceof LampEvent.WebPublished ? it.port().sandboxPort()
                                     : it instanceof LampEvent.WebPortAsked ? it.sandboxPort() : null } }

        and: 'the session has offered port 5173, and looked into the sandbox for a few seconds more'
            waitUntil { offered().contains(5173) }
            Thread.sleep(5_000)

        then: 'port 5173 was offered, and port 2828 never'
            offered().unique() == [5173]

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)

        where:
            publish << ['any', 'ask']
    }

    def 'With `web.publish = "any"`, oillamp publishes at most 16 ports the agent opens, and says so once when there are more'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "any"` under `[web]`, and an
            agent that runs a test suite which starts a web server per test, 17 of them, on the ports
            5001 to 5017. Each published port costs a port on this machine, a relay and a bridge in
            the sandbox, so a session publishes at most 16 ports that the agent opens. The 17th is
            not published. oillamp warns once with `OIL-NET-014`, which says that further ports are
            not published this session and that a port can be listed in `web.ports` instead. It
            does not warn again on each later look into the sandbox.
        """
        given: 'a session for a lamp with `publish = "any"` and no ports of its own, whose agent listens on 17 ports'
            var listeners = (5001..5017).withIndex().collect { int port, int i ->
                String.format('%4d: 0100007F:%04X 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 %d 1 0000000000000000 100 0 0 10 0', i, port, 42000 + i)
            }
            var started = startASessionWhoseAgentListens('publish = "any"\nports = {}\n',
                    '  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n' + listeners.join('\n') + '\n')
            var reported = started.reported as List<LampEvent>

        when: 'the session has looked into the sandbox several times'
            waitUntil { reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-014' } }
            Thread.sleep(5_000)

        then: '16 ports are published, the first 16, and not the 17th'
            var published = reported.findAll { it instanceof LampEvent.WebPublished }*.port()*.sandboxPort()
            published.size() == 16
            !published.contains(5017)

        and: 'oillamp warned once with `OIL-NET-014`, which points to `web.ports`'
            var warnings = reported.findAll { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-014' }
            warnings.size() == 1
            warnings.first().problem().toString().contains('web.ports')

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'With `web.publish = "ask"`, oillamp publishes a port the agent starts once the person says yes'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "ask"` under `[web]`. The
            agent starts a web server on 127.0.0.1, port 5173. Before anything is published, the
            person is asked, with `LampEvent.WebPortAsked`, whether to publish port 5173 to their
            browser. The question has an id, such as `question-1`, by which it is answered: an
            application that sends `Agent.Allow`, a person in a terminal with
            `oillamp agent <dir> allow <question>`. Only a yes publishes it, as `port-5173`.
        """
        given: 'a session for a lamp with `publish = "ask"` and no ports of its own, whose agent listens on 5173'
            var started = startASessionWhoseAgentListens('publish = "ask"\nports = {}\n')
            var reported = started.reported as List<LampEvent>

        when: 'the session asks the person'
            waitUntil { reported.any { it instanceof LampEvent.WebPortAsked } }
            var asked = reported.find { it instanceof LampEvent.WebPortAsked }

        then: 'the question is about port 5173, and nothing is published yet'
            asked.sandboxPort() == 5173
            asked.what().contains('publish port 5173')
            !reported.any { it instanceof LampEvent.WebPublished }

        when: 'the person answers yes, with `oillamp agent <dir> allow <question>` and the question\'s id'
            var answered = host.oillamp.run('agent', host.lampPath().toString(), 'allow', asked.question().value())

        then: 'the answer is taken, and the session publishes `port-5173`'
            answered.status() == LampExitStatus.SUCCESS
            waitUntil { reported.any { it instanceof LampEvent.WebPublished } }
            reported.find { it instanceof LampEvent.WebPublished }.port().name() == 'port-5173'

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'With `web.publish = "ask"`, the question names the program that listens on the port, and so do the published port and `oillamp status`'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "ask"` under `[web]`, and an
            agent that starts Python's web server on port 5173. "Publish port 5173?" alone does not
            tell the person what they would open. So when the session finds a new port, it looks
            up, once, which program listens there: it runs `ss -p` and reads the process's
            `/proc/<pid>/cmdline` in the sandbox with `podman exec --user 1000`, as the agent's
            user. The infra user, which reads `/proc/net/tcp`, may not see which process holds a
            socket of the agent's.

            The program's command line becomes `LampEvent.WebPortAsked.program()`, and the
            question, `what()`, names it in brackets. Once the person says yes, the published
            `LampWebPort` keeps it as `program()`, and `oillamp status` shows it after the link.

            In this scenario the container is simulated: the session's `podman exec --user 1000`
            prints `python3 -m http.server 5173`, as `tr` turns the NUL bytes between the
            arguments in `/proc/<pid>/cmdline` into spaces, with one after the last.
        """
        given: 'a session for a lamp with `publish = "ask"`, whose agent runs `python3 -m http.server 5173`'
            var started = startASessionWhoseAgentListens('publish = "ask"\nports = {}\n', PROC_NET_TCP,
                                                         'python3 -m http.server 5173 ')
            var reported = started.reported as List<LampEvent>

        when: 'the session asks the person'
            waitUntil { reported.any { it instanceof LampEvent.WebPortAsked } }
            var asked = reported.find { it instanceof LampEvent.WebPortAsked }

        then: 'the question names the program, and so does its `program()`'
            asked.program() == 'python3 -m http.server 5173'
            asked.what() == 'publish port 5173 (python3 -m http.server 5173) from the sandbox to this machine\'s browser'

        when: 'the person answers yes with `oillamp agent <dir> allow`, naming the question by its id'
            host.oillamp.run('agent', host.lampPath().toString(), 'allow', asked.question().value())
            waitUntil { reported.any { it instanceof LampEvent.WebPublished } }

        then: 'the published `port-5173` names the program too'
            var published = reported.find { it instanceof LampEvent.WebPublished }.port()
            published.name() == 'port-5173'
            published.program() == 'python3 -m http.server 5173'

        and: '`oillamp status` shows it after the port\'s link'
            host.oillamp.run('status', host.lampPath().toString()).console()
                    .contains("${published.link()} → port 5173 in the sandbox, python3 -m http.server 5173")

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'The agent chooses its program\'s command line, so oillamp shows it on one line without control characters, cut at 120 characters'() {
        reportInfo """
            The program that listens on a port is the agent's, and so is its command line: the
            agent can start a program whose arguments hold anything. That text reaches the person
            in a terminal and in an application's window, as `LampWebPort.program()` and in the
            question `LampEvent.WebPortAsked.what()`, which they answer by. An escape sequence
            could recolour or hide what follows it in a terminal, a line break could make one
            line look like two, and the right-to-left override (U+202E) would show the rest of
            the text backwards.

            So oillamp turns each of these into a space, and each run of spaces into one, and cuts
            the text at 120 characters, ending it with `…`. Here the lamp has `publish = "any"`,
            so the scenario reads the result from the published port, and the program's command
            line holds NUL bytes, escape sequences that colour `server.js` red, a line break, a
            right-to-left override, a tab, and 300 more characters.
        """
        given: 'a session for a lamp with `publish = "any"`, whose agent listens on 5173 with a hostile command line'
            var hostile = 'node\u0000\u001B[31mserver.js\u001B[0m\u0000--title\u0000ok\napprove?\u202Eexe.txt\t' + 'x' * 300
            var started = startASessionWhoseAgentListens('publish = "any"\nports = {}\n', PROC_NET_TCP, hostile)
            var reported = started.reported as List<LampEvent>

        when: 'the session publishes `port-5173`'
            waitUntil { reported.any { it instanceof LampEvent.WebPublished } }
            var program = reported.find { it instanceof LampEvent.WebPublished }.port().program()

        then: 'its program is one line of 120 characters: the words with single spaces between them, cut with `…`'
            program == ('node server.js --title ok approve? exe.txt ' + 'x' * 300).take(119) + '…'
            program.length() == 120

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'With `web.publish = "ask"`, a port the person refuses stays unpublished, and oillamp does not ask about it again'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "ask"` under `[web]`, and an
            agent whose web server on port 5173 keeps running. The person is asked once, and says
            no with `oillamp agent <dir> deny <question>`. The session looks into the sandbox
            every two seconds and finds the server there each time; asking again each time would
            turn the question into a nuisance the person can only silence by saying yes. So a no,
            like no answer within a minute, holds for the rest of the session: the port stays
            unpublished, and the person is not asked again.
        """
        given: 'a session for a lamp with `publish = "ask"`, whose agent listens on 5173'
            var started = startASessionWhoseAgentListens('publish = "ask"\nports = {}\n')
            var reported = started.reported as List<LampEvent>
            waitUntil { reported.any { it instanceof LampEvent.WebPortAsked } }
            var asked = reported.find { it instanceof LampEvent.WebPortAsked }

        when: 'the person answers no with `oillamp agent <dir> deny <question>`, and the session goes on looking into the sandbox for several seconds'
            var refused = host.oillamp.run('agent', host.lampPath().toString(), 'deny', asked.question().value())
            Thread.sleep(6_000)

        then: 'the answer is taken, nothing is published, and the person was asked only that once'
            refused.status() == LampExitStatus.SUCCESS
            !reported.any { it instanceof LampEvent.WebPublished }
            reported.count { it instanceof LampEvent.WebPortAsked } == 1

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    def 'With `web.publish = "listed"`, oillamp ignores a web server the agent starts on a port that is not listed'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` sets `publish = "listed"` under `[web]`, with no
            ports listed. The person decided which ports their browser may open, and listed none.
            When the agent starts a web server on 127.0.0.1, port 5173, oillamp neither publishes it
            nor asks about it.
        """
        given: 'a session for a lamp with `publish = "listed"` and `ports = {}`, whose agent listens on 5173'
            var started = startASessionWhoseAgentListens('publish = "listed"\nports = {}\n')
            var reported = started.reported as List<LampEvent>

        when: 'the session runs for several seconds'
            Thread.sleep(6_000)

        then: 'nothing is published, and the person is asked nothing'
            !reported.any { it instanceof LampEvent.WebPublished }
            !reported.any { it instanceof LampEvent.WebPortAsked }

        cleanup:
            host.oillamp.run('stop', host.lampPath().toString())
            (started?.session as Thread)?.join(20_000)
    }

    private static void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw new AssertionError("the session never got there: ${condition}" as Object)
    }

    def 'A second Ctrl-C during shutdown does not turn a clean session into a bug report'() {
        reportInfo """
            Found on real hardware. Shutting down takes a moment: the container has to stop, and,
            if recording is on, the recorder has to finish the file. When a terminal seems to
            hang, people press Ctrl-C again.

            `podman stop` is a child of oillamp, and so shares the process group of the terminal
            oillamp was started from, so that second Ctrl-C reached it. It died with no output at
            all, and oillamp reported `OIL-INTERNAL-001`, "this is a bug in oillamp, please
            report", for a session that had in fact been cleaned up, because `podman rm -f` then
            removed the container anyway.

            Two things changed. The cleanup commands now run shielded from the terminal's
            signals, so that a second Ctrl-C cannot reach them. And oillamp reports the end state,
            whether the container is gone, rather than what each command said of itself.
        """
        given: 'a `podman stop` that dies the way a signalled process does: non-zero, and silent'
            host.machine {
                it.commandFailing('podman stop', 130, '')
                  .windowsStayOpenFor(Duration.ofMillis(400))
            }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session still ends with success, because the container did go away'
            outcome.status() == LampExitStatus.SUCCESS

        and: 'nothing is reported as an internal error'
            !outcome.console().contains('OIL-INTERNAL-001')
            outcome.events().findAll { it instanceof LampEvent.Failure }.isEmpty()

        and: 'it says plainly what happened, without a colon followed by nothing'
            outcome.console().contains('the container had to be forced')
            !outcome.console().contains('did not stop cleanly: \n')
    }

    def 'Oillamp reports a container it truly cannot remove as `OIL-SANDBOX-005`, not as an internal error'() {
        reportInfo """
            At the end of a session, oillamp stops the container with `podman stop`, and removes
            it with `podman rm -f`. If neither works, the container is really still there, and the
            user must hear of it: it keeps its memory and processor reservations, and the next
            session on this lamp will find its name taken.

            It is still not a bug in oillamp, but in podman or on the machine, so it has its own
            code, and the command that clears it, rather than "please report this bug".
        """
        given: 'a podman that can neither stop nor remove the container'
            host.machine {
                it.commandFailing('podman stop', 125, 'Error: no such container')
                  .commandFailing('podman rm', 125, 'Error: container is in use')
                  .windowsStayOpenFor(Duration.ofMillis(400))
            }

        when: '`oillamp at` runs a session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the user is told, with `OIL-SANDBOX-005`, the code for a container left behind'
            outcome.console().contains('OIL-SANDBOX-005')
            !outcome.console().contains('OIL-INTERNAL-001')

        and: 'and given the one command that clears it'
            outcome.console().contains('podman rm -f ')
    }

    def 'A podman that is too busy to answer does not end a working session'() {
        reportInfo """
            The session learns that the sandbox has ended from `podman wait`, which it starts once
            and which answers when the container ends. Podman can fail instead of answering, for
            example while another lamp's image is being built and podman's database is locked.
            An earlier session took any failed answer to mean "the sandbox has died", and shut
            down, taking the user's shell with it.

            Now only a clear answer ends the session: the container's exit code, or podman saying
            that the container no longer exists. When `podman wait` fails, the session starts it
            again every two seconds, the user is warned once, with `OIL-SANDBOX-006`, and the
            session goes on.
        """
        given: 'a podman whose `podman wait` fails every time while the session runs'
            host.machine {
                it.commandFailing('podman wait', 125,
                                  'Error: timed out waiting for the database lock')
                  .windowsStayOpenFor(Duration.ofSeconds(6))
            }

        when: 'the session runs until the user closes the terminal'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'it ended because the terminal closed, not because the sandbox was thought dead'
            outcome.status() == LampExitStatus.SUCCESS
            outcome.console().contains('ended because')
            !outcome.console().contains('the sandbox stopped')

        and: 'the user was told once that podman was not answering, with its own words'
            outcome.problems().count { it.code().value() == 'OIL-SANDBOX-006' } == 1
            outcome.console().contains('timed out waiting for the database lock')
    }
}
