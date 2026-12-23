package oillamp

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.yaml.YamlSlurper
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path

@Title('The sandbox image')
@Narrative('''
Static checks of the files the sandbox image is built from, in `src/main/resources/image`.

These files are shipped as resources and run only inside a container, so a typo in one of them
shows as a container that dies during startup, with a message nobody sees. Building the image to
find that out takes minutes. These scenarios take milliseconds, and find what can be found without
a container: a script that does not parse, a file the Containerfile copies that nobody wrote, a
reference to something a design decision removed.

They cannot check that the image works; the spikes do that.
''')
class The_Sandbox_Image_Spec extends Specification {

    static final Path IMAGE = Path.of('src/main/resources/image')

    @TempDir
    Path temp

    def 'Every shell script in the image parses: #script.fileName'() {
        reportInfo """
            `bash -n` is the cheapest check there is, and it finds the mistake that happens when
            someone edits a 150-line entrypoint: a quote left open, or a missing `fi`, twenty lines
            from where it was typed. Inside a container, that shows as process 1 exiting at once,
            which the host reports as "the sandbox did not become ready", which is true, but does
            not say what is wrong.
        """
        expect: 'the script exists, and `bash -n` finds no syntax error in it'
            script.toFile().exists()
            var check = Spike.run('bash', '-n', script.toString())
            assert check.ok, "shell syntax error in $script:\n${check.describe()}"

        where:
            script << [
                IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'),
                IMAGE.resolve('rootfs/usr/local/bin/lamp'),
                IMAGE.resolve('build/install-node.sh'),
                IMAGE.resolve('build/install-agent-tools.sh'),
                IMAGE.resolve('build/install-sdkman.sh'),
                IMAGE.resolve('build/install-searxng.sh'),
                IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh'),
            ]
    }

    def 'Everything the Containerfile copies exists'() {
        given: 'the Containerfile'
            var containerfile = Files.readString(IMAGE.resolve('Containerfile'))

        expect: 'the two trees it copies are present'
            Files.isDirectory(IMAGE.resolve('rootfs'))
            Files.isDirectory(IMAGE.resolve('build'))
            containerfile.contains('COPY rootfs/ /')
            containerfile.contains('COPY build/ /tmp/oillamp-build/')

        and: 'and the files it then runs or chmods are in them'
            Files.isExecutable(IMAGE.resolve('build/install-node.sh'))
            Files.isExecutable(IMAGE.resolve('build/install-agent-tools.sh'))
            Files.isExecutable(IMAGE.resolve('build/install-sdkman.sh'))
            Files.isExecutable(IMAGE.resolve('build/install-searxng.sh'))
            Files.exists(IMAGE.resolve('rootfs/etc/searxng/settings.yml'))
            Files.exists(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            Files.exists(IMAGE.resolve('rootfs/usr/local/bin/lamp'))
            Files.exists(IMAGE.resolve('rootfs/usr/local/lib/oillamp/lamp-dock'))
    }

    def 'The image carries no trace of the Java desktop helper that a shell script replaced'() {
        reportInfo """
            An earlier design had a Java desktop helper, `oillamp-rfb` or `lamp-helper`. The
            `lamp` shell script replaced it: the agent can drive the desktop with the ordinary
            Wayland tools, and a script it can read is better than a program it cannot. This
            scenario makes sure that nothing of the old helper is left in the image's files.
        """
        expect: 'no file in the image mentions either, text or otherwise'
            allImageFiles.every { file ->
                // Bytes rather than readString: the image carries a PNG, and decoding that as
                // text throws. Searching the raw bytes also catches a reference embedded in
                // something that is not a text file at all.
                !containsAscii(file, 'lamp-helper') && !containsAscii(file, 'oillamp-rfb')
            }
    }

    /** True when the file's bytes contain this ASCII sequence, whatever kind of file it is. */
    private static boolean containsAscii(Path file, String needle) {
        var haystack = Files.readAllBytes(file)
        var target = needle.getBytes('US-ASCII')
        for (int start = 0; start <= haystack.length - target.length; start++) {
            var matched = true
            for (int i = 0; i < target.length; i++)
                if (haystack[start + i] != target[i]) { matched = false; break }
            if (matched) return true
        }
        false
    }

    def 'The compositor\'s configuration binds no key to running a command'() {
        reportInfo """
            sway runs as `lamp`, the user that owns the recording and the VNC server, and the
            agent can type into the desktop. A single `bindsym … exec …` would therefore give the
            agent a way to run commands as `lamp`, and to end the recording unnoticed, which is
            the one guarantee the human relies on.

            The configuration says this in a comment; this scenario enforces it.

            `kill` is allowed, for the user's Ctrl+Super+Q. In sway it does not end a process: it
            asks the focused window to close, as its close button would. Every window belongs to
            a program the agent started, which the agent can close anyway.
        """
        when: 'the key bindings are read from sway\'s configuration'
            var config = Files.readString(IMAGE.resolve('rootfs/etc/oillamp/sway/config'))
            var bindings = config.readLines()
                    .findAll { it.trim().startsWith('bindsym') }

        then: 'there are bindings, or this scenario is checking nothing'
            !bindings.isEmpty()

        and: 'not one of them runs anything'
            bindings.every { line ->
                !(line =~ /\b(exec|exit|reload)\b/)
            }
    }

    def 'The dock runs as the agent, so that its buttons run nothing the agent could not run itself'() {
        reportInfo """
            Every button on the dock runs a command the agent wrote, whenever the user clicks it.
            Started as the agent, that is no more than the agent can already do. Started as
            `lamp`, the user that owns the recording, one click would let the agent's text end
            the recording. So the entrypoint must start it as the agent and never as `lamp`.
        """
        when: 'the entrypoint\'s lines that start the dock are read'
            var entrypoint = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            var dockLines = entrypoint.readLines().findAll { it.contains('lamp-dock') || it.contains(' dock ') }

        then: 'the entrypoint starts the dock as the agent, and never as `lamp`'
            entrypoint.contains('drop agent 077 dock ')
            dockLines.every { !it.contains('drop lamp') }
    }

    def 'The entrypoint serves each published web port on a socket the host can reach, as the infra user, and clears old ones first'() {
        reportInfo """
            Let's consider a lamp that publishes opencode's port 4096 to the person's browser.
            `runtime.env` names the port in `OILLAMP_WEB`, as `opencode:4096`. For each entry the
            entrypoint starts socat as the infra user `lamp`, never as the agent: it listens on
            `/oillamp/sockets/infra/web-<name>.sock` and connects each connection to
            `127.0.0.1:<port>`, where the agent's server listens. The agent cannot replace or
            remove a socket in that directory, so it cannot put something of its own in the
            bridge's place.

            The host reaches the socket as it reaches the desktop's `vnc.sock` beside it: the
            directory belongs to the infra user and anyone may enter it, and the socket must be
            writable by everyone, `mode=666`, because to the infra user the host user is an
            outsider. The lamp's `.oillamp` directory on the host, mode 0700, keeps every other
            user of the machine out.

            The socket directory outlives the container, so the entrypoint first removes every
            `web-*.sock` an earlier session left. A file left for a port the lamp no longer lists
            would otherwise look as if that port were still served.

            A web bridge is a helper, not a critical process. If it stops, only its link stops
            working, so the session goes on, and the line the bridge leaves in the sandbox's log
            says that it stopped. The proxy and model bridges stay critical: without them the
            agent has no network and no model, and the session ends.
        """
        when: 'the entrypoint is read, and in it the loop that starts the web bridges'
            var entrypoint = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            var loop = entrypoint.substring(entrypoint.indexOf('for published in $OILLAMP_WEB'))
            var bridge = loop.substring(0, loop.indexOf('\ndone'))

        then: 'it starts one bridge per entry of `OILLAMP_WEB`, as `lamp`, from `web-<name>.sock` to `127.0.0.1:<port>`, at mode 666'
            entrypoint.contains('for published in $OILLAMP_WEB; do')
            bridge.contains('drop lamp 077 "web-$name" ')
            bridge.contains('"UNIX-LISTEN:/oillamp/sockets/infra/web-${name}.sock,fork,unlink-early,mode=666"')
            bridge.contains('"TCP:127.0.0.1:${port}"')

        and: 'each web bridge is a helper, whose stopping is logged and does not end the session, while the proxy bridge stays critical'
            bridge.contains('HELPER_PIDS+=("$LAST_PID")')
            !bridge.contains('BRIDGE_PIDS')
            bridge.contains('the web bridge stopped')
            entrypoint.contains('CRITICAL=("$SWAY_PID" "$VNC_PID" "${BRIDGE_PIDS[@]}")')
            entrypoint.substring(entrypoint.indexOf('drop lamp 077 proxy socat')).readLines().take(3).any { it.contains('BRIDGE_PIDS+=') }

        and: 'it removes the `web-*.sock` files of earlier sessions before it starts anything'
            entrypoint.indexOf('/oillamp/sockets/infra/web-*.sock') < entrypoint.indexOf('for published in $OILLAMP_WEB')
    }

    def 'If the dock cannot be installed, the image still builds, and only the dock is missing'() {
        reportInfo """
            The dock is a convenience on top of the desktop, ssh and the recording. If Debian ever
            stops shipping one of its GTK packages, the image must still build, and the dock
            reports that it cannot run instead of being started again every few seconds.
        """
        when: 'the Containerfile, the entrypoint and the dock are read'
            var containerfile = Files.readString(IMAGE.resolve('Containerfile'))
            var entrypoint = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            var dock = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/lamp-dock'))

        then: 'the packages are installed on their own, and a failure only says so'
            containerfile.contains('gir1.2-gtklayershell-0.1 \\\n      || echo "GTK for Python unavailable')

        and: 'the dock says it cannot run, and the entrypoint then stops starting it'
            dock.contains('CANNOT_RUN = 78')
            entrypoint.contains('[ "$status" = 78 ] && exit 0')
    }

    def 'The agent is allowed on the X11 display, so that Swing applications can open windows'() {
        reportInfo """
            X11 applications such as Java Swing draw through Xwayland, which sway starts as the
            infra user `lamp`. Xwayland only accepts its own user, so the agent was refused with
            "Authorization required" until the entrypoint started granting it access.

            Three things have to hold together. sway must start Xwayland at once and keep it
            running, because a new Xwayland forgets the grant. The entrypoint must grant it. And
            the image must contain `xhost`, the program that grants it.
        """
        when: 'sway\'s configuration, the entrypoint and the Containerfile are read'
            var sway = Files.readString(IMAGE.resolve('rootfs/etc/oillamp/sway/config'))
            var entrypoint = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            var containerfile = Files.readString(IMAGE.resolve('Containerfile'))

        then: 'Xwayland starts with sway and stays running'
            sway.readLines().any { it.trim() == 'xwayland force' }

        and: 'the entrypoint lets the agent user connect'
            entrypoint.contains('xhost +si:localuser:agent')
            entrypoint.contains('install -d -o root -g root -m 1777 /tmp/.X11-unix')

        and: 'the image contains xhost'
            containerfile.contains('x11-xserver-utils')
    }

    def 'The sandbox\'s sshd is configured so that an ssh connection cannot become a tunnel out'() {
        reportInfo """
            Every outbound connection from the sandbox goes through the egress proxy. With
            forwarding left on, ssh into the sandbox would be a way past it: `ssh -L` would reach
            anything the container can reach, and the proxy would never see it. These five options
            are what make the network policy hold.
        """
        when: '`sshd_config` is read'
            var sshd = Files.readString(IMAGE.resolve('rootfs/etc/oillamp/sshd_config'))

        then: 'it sets each forwarding option to `no`'
            forbidden.each { option ->
                assert sshd.contains("$option no"), "sshd_config must set `$option no`"
            }

        and: 'and password login is off, since the only credential is the per-lamp key'
            sshd.contains('PasswordAuthentication no')
            sshd.contains('PubkeyAuthentication yes')

        where:
            forbidden = ['AllowTcpForwarding', 'AllowStreamLocalForwarding',
                         'AllowAgentForwarding', 'X11Forwarding', 'PermitTunnel']
    }

    def 'The agent\'s shell is told where the proxy is, in every form a tool might read'() {
        reportInfo """
            There is no DNS in the sandbox. A tool that does not honour the proxy variables fails,
            so the tools that do must find them already set. They disagree about capitals, so
            the profile exports both spellings.
        """
        when: 'the profile, `/etc/profile.d/oillamp.sh`, is read'
            var profile = Files.readString(IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh'))

        then: 'it sets the proxy variables in capitals and in small letters'
            ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']
                    .every { profile.contains("export $it") || profile.contains("$it=") }

        and: 'and the JVM, which reads none of them, is told separately'
            profile.contains('JAVA_TOOL_OPTIONS')
            profile.contains('-Dhttps.proxyHost=127.0.0.1')
    }

    def 'Java in the agent\'s shell finds native libraries in `~/libs` and in the system directories'() {
        reportInfo """
            The agent's guide promises that `System.loadLibrary` finds libraries in `~/libs`, with
            no extra flags. Java must still find the ones installed with the system: the shell
            once set `-Djava.library.path=~/libs`, which replaced Java's list instead of adding to
            it. This scenario loads the real profile into bash, and asks a real JVM for its
            library path.
        """
        given: 'a home directory with a small Java program that prints its library path'
            var home = Files.createTempDirectory('oillamp-agent-home')
            var probe = home.resolve('LibraryPath.java')
            Files.writeString(probe, 'class LibraryPath { public static void main(String[] a) { ' +
                    'System.out.println(System.getProperty("java.library.path")); } }')
            var java = Path.of(System.getProperty('java.home'), 'bin', 'java').toString()

        when: 'a shell reads the profile and runs Java'
            var process = new ProcessBuilder('bash', '-c',
                    '. "$PROFILE" && exec "$JAVA" "$HOME/LibraryPath.java"')
            process.environment().putAll(HOME: home.toString(), JAVA: java, LD_LIBRARY_PATH: '',
                    PROFILE: IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh').toString())
            var started = process.redirectErrorStream(false).start()
            var paths = started.inputStream.text.trim().split(':') as List
            started.waitFor()

        then: 'the agent\'s own directory comes first, and the system directories are still there'
            paths.first() == home.resolve('libs').toString()
            paths.contains('/usr/lib')
    }

    def 'The agent harnesses are installed into the image, so that they are there from the first session'() {
        reportInfo """
            The harnesses are installed when the image is built, so the agent has them the moment
            it logs in, without waiting for downloads. They could also be installed later, through
            the egress proxy. That is why the build installs them, and why the default is not
            empty.

            The names a user writes in `oillamp.toml` are not package names, and the mapping
            between the two goes out of date: a project renames itself, a scope changes, and the
            sandbox ships without a harness, without an error. So the mapping is pinned here.
        """
        when: 'the installer script is read'
            var script = Files.readString(IMAGE.resolve('build/install-agent-tools.sh'))

        then: 'the two harnesses map to the packages that actually publish them'
            script.contains('@earendil-works/pi-coding-agent')
            script.contains('opencode) echo "@opencode/cli"')

        and: 'and the image asks for both by default, so a plain build is usable'
            Files.readString(IMAGE.resolve('Containerfile')).contains('ARG AGENT_TOOLS="opencode pi"')
    }

    def 'An ordinary image build goes on when a harness fails to install, but an explicit update fails'() {
        reportInfo """
            A harness is a convenience; the desktop, the shell, the recording and ssh are what the
            sandbox is for. Losing all of them because a package registry was briefly unreachable
            would be a bad trade, made without asking. The user asked for this explicitly.

            So ordinary builds report the failure and go on. An explicit update is different: it
            must fail, rather than claim that tools or a model catalog were updated when they
            were not.
        """
        when: 'the installer script is read'
            var script = Files.readString(IMAGE.resolve('build/install-agent-tools.sh'))

        then: 'the script succeeds by default but has a strict mode for updates'
            script.contains('exit 0')
            script.contains('${AGENT_TOOLS_STRICT:-false}')
            script.contains('exit 1')

        and: 'and each individual tool is attempted independently, not as one all-or-nothing step'
            script.contains('WARNING: could not install')
    }

    def 'Installing opencode leaves npm\'s cache empty, and removes the opencode builds only when the `opencode` command works without them'() {
        reportInfo """
            opencode 2 is one executable of about 270 MB. npm installs four builds of it on an x64
            Linux: with and without AVX2, for glibc and for musl. opencode's own install script
            then makes the build that runs on this machine the `opencode` command. After that, the
            four builds are never read again. They and npm's download cache once made the sandbox
            image 1.5 GB larger than it had to be.

            So `install-agent-tools.sh` empties npm's cache, and removes the builds if the
            `opencode` command is identical to one of them. If it is not, the command may be a
            launcher that looks for a build each time it starts, and the builds have to stay.

            The scenario runs the script with a stand-in for npm, which installs small files in
            place of the four builds.
        """
        given: 'a stand-in for npm that installs an `opencode` command and four builds, and keeps a cache'
            var modules = temp.resolve('node_modules')
            var cache = temp.resolve('npm-cache')
            var bin = Files.createDirectory(temp.resolve('bin'))
            [npm: """
                case "\$1" in
                    root) echo '$modules' ;;
                    cache) [ "\$2 \$3" = 'clean --force' ] && rm -rf '$cache' ;;
                    install)
                        mkdir -p '$cache' '$modules/@opencode/cli/bin'
                        for build in x64 x64-baseline x64-musl x64-baseline-musl; do
                            mkdir -p "$modules/@opencode/cli/node_modules/@opencode/cli-linux-\$build/bin"
                            echo "build \$build" > "$modules/@opencode/cli/node_modules/@opencode/cli-linux-\$build/bin/opencode"
                        done
                        echo '$command' > '$modules/@opencode/cli/bin/opencode.exe' ;;
                esac
            """, opencode: 'echo "opencode v2.6.7"', node: 'exit 0'].each { name, script ->
                Files.writeString(bin.resolve(name), '#!/bin/sh\n' + script).toFile().setExecutable(true)
            }

        and: 'a `PATH` with these and a few basic tools only, so that a harness installed on this machine is not found'
            ['dirname', 'grep', 'head', 'cut', 'cmp', 'rm', 'mkdir', 'chmod'].each { tool ->
                var real = ['/usr/bin', '/bin'].collect { Path.of(it, tool) }.find { Files.exists(it) }
                Files.createSymbolicLink(bin.resolve(tool), real)
            }

        when: '`install-agent-tools.sh` installs opencode'
            var install = new ProcessBuilder('bash', IMAGE.resolve('build/install-agent-tools.sh').toString(), 'opencode')
            install.environment().put('PATH', bin.toString())
            var process = install.redirectErrorStream(true).start()
            var output = process.inputStream.text
            process.waitFor()

        then: 'opencode is installed, and npm\'s cache is gone'
            output.contains('opencode version: 2.6.7')
            Files.readString(modules.resolve('@opencode/cli/bin/opencode.exe')).trim() == command
            !Files.exists(cache)

        and: 'the four builds are gone if the command is a copy of one, and all still there if it is not'
            (modules.resolve('@opencode/cli/node_modules/@opencode').toFile().list() as List).size() == buildsLeft

        where:
            command                            | buildsLeft
            'build x64'                        | 0
            'build x64-baseline'               | 0
            'a launcher that looks for builds' | 4
    }

    def 'Translations and package documentation are excluded before the image installs its first package'() {
        reportInfo """
            Debian's packages bring translations into every language and documentation, about
            180 MB that nothing in the sandbox reads: it runs in English. dpkg, which unpacks
            the packages, leaves out the paths its configuration excludes. It only does so for
            packages installed after the rules are written, so the Containerfile writes them first.
            Copyright files are kept, because licences ask for them to come with the software.
        """
        when: 'the Containerfile is read, without its comments'
            var steps = Files.readString(IMAGE.resolve('Containerfile')).readLines()
                    .findAll { !it.startsWith('#') }.join('\n')
            var firstInstall = steps.indexOf('apt-get install')

        then: 'the rules that exclude both come before the first `apt-get install`'
            steps.indexOf('path-exclude=/usr/share/locale/*') in 0..<firstInstall
            steps.indexOf('path-exclude=/usr/share/doc/*') in 0..<firstInstall

        and: 'the rule that keeps copyright files comes after the one it makes an exception to, as dpkg applies the last match'
            steps.indexOf('path-include=/usr/share/doc/*/copyright') > steps.indexOf('path-exclude=/usr/share/doc/*')
    }

    def 'The image puts the pi extension where a bind-mounted home cannot hide it'() {
        reportInfo """
            pi reads its extensions from its agent directory, which is in the agent's home, and
            that home is a bind mount from the lamp. So anything the image writes there at build
            time is hidden the moment the container starts.

            So the extension is built into `/usr/local/share`, and copied into the home once per
            session, and, like everything else about the tools, it may not stop the sandbox.
        """
        when: 'the installer script and the entrypoint are read'
            var installer = Files.readString(IMAGE.resolve('build/install-agent-tools.sh'))
            var entrypoint = Files.readString(
                    IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))

        then: 'the build installs it outside the home, using pi\'s own relocation variable'
            installer.contains('PI_CODING_AGENT_DIR')
            installer.contains('/usr/local/share/oillamp/pi')
            installer.contains('git:github.com/edenai/pi-edenai')

        and: 'and the entrypoint copies the whole agent directory across, not just an extensions dir'
            entrypoint.contains('seed_pi_agent_dir')
            entrypoint.contains('target="$HOME/.pi/agent"')

        and: 'never over anything the agent already has'
            entrypoint.contains('[ -e "$target/$name" ] && continue')

        and: 'refreshes an unchanged older pi-edenai clone from the image, so a persistent home gets its fixes'
            entrypoint.contains('pkg=git/github.com/edenai/pi-edenai')
            entrypoint.contains('git -C "$into" status --porcelain')
            entrypoint.contains('sort -V')
            entrypoint.contains('rm -rf "$into" && cp -a "$from" "$into"')

        and: 'and cannot take the session down with it'
            entrypoint.contains('seed_pi_agent_dir || true')
    }

    def 'Both harnesses reach Eden AI through oillamp\'s model relay, hold no key, and are offered only EU models'() {
        reportInfo """
            The harnesses, pi and opencode, never hold the model key. They send their requests to
            oillamp's model relay at an address inside the sandbox, `127.0.0.1:3129`, and oillamp
            adds the key on the host. The address is the same in every sandbox; where it leads is
            decided outside.

            pi's Eden AI extension reads its endpoint from `EDENAI_BASE_URL` and its key from
            `EDENAI_API_KEY`, which must not be empty, so the profile sets a placeholder. With
            `EDENAI_EU_ONLY` it offers only the models served in the EU. Oillamp decides on the
            host whether that applies, on for Eden AI and off for a model server of the user's
            own, and says so in `OILLAMP_MODEL_EU_ONLY`; it is on unless oillamp said otherwise.
            The profile sets all three after reading `runtime.env`.

            opencode has Eden AI built in, but pointed at the global endpoint, and with a model
            list mostly made of models the EU endpoint does not serve. The build writes a
            configuration file that points it at the relay instead, and the profile names that file
            in `OPENCODE_CONFIG`. The model list in it comes from the EU endpoint's own catalog,
            which needs no key, and only EU models are kept from it.

            Inside the container, a bridge run by the infrastructure user connects the relay's
            port to the socket on which oillamp listens.
        """
        when: 'the profile, the installer script and the opencode configuration writer are read'
            var profile = Files.readString(IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh'))
            var installer = Files.readString(IMAGE.resolve('build/install-agent-tools.sh'))
            var writer = Files.readString(IMAGE.resolve('build/write-opencode-config.mjs'))

        then: 'pi is told the relay and a placeholder key, after the session\'s own variables are read'
            profile.contains('export EDENAI_BASE_URL=http://127.0.0.1:${OILLAMP_MODEL_PORT:-3129}/v3')
            profile.contains('export EDENAI_API_KEY=held-by-oillamp-on-the-host')

        and: 'EU only unless oillamp said otherwise, as the profile\'s own line decides it in bash'
            var euLine = profile.lines().filter { it.contains('OILLAMP_MODEL_EU_ONLY') && !it.startsWith('#') }.findFirst().orElseThrow()
            euOnlyWith(euLine, null) == '1'
            euOnlyWith(euLine, '1') == '1'
            euOnlyWith(euLine, '0') == ''
            profile.indexOf('EDENAI_BASE_URL=') > profile.indexOf('runtime.env && set +a')
            profile.indexOf('EDENAI_API_KEY=held') > profile.indexOf('runtime.env && set +a')

        and: 'the relay\'s port leads to oillamp\'s socket on the host'
            var entrypoint = Files.readString(IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            entrypoint.contains('drop lamp 077 model socat "TCP-LISTEN:${OILLAMP_MODEL_PORT},bind=127.0.0.1,reuseaddr,fork"')
            entrypoint.contains('UNIX-CONNECT:/oillamp/sockets/host/model.sock')

        and: 'opencode is given its configuration, which the build writes'
            profile.contains('export OPENCODE_CONFIG=/usr/local/share/oillamp/opencode/opencode.json')
            installer.contains('OPENCODE_CONFIG_FILE=/usr/local/share/oillamp/opencode/opencode.json')
            installer.contains('write-opencode-config.mjs')

        and: 'that configuration sends opencode to the relay, and takes its models from the EU catalog'
            writer.contains('const RELAY_BASE_URL = "http://127.0.0.1:3129/v3"')
            writer.contains('baseURL: RELAY_BASE_URL')
            writer.contains('fetch(`${EU_BASE_URL}/models`')
            writer.contains('region?.code?.toLowerCase() === "eu"')

        and: 'and if it cannot be written, the build goes on'
            installer.contains('could not configure opencode')
    }

    def 'opencode\'s configuration has opencode load the skills the agent writes in `~/.genie/skills` and those oillamp pulled into `/oillamp/session/skills`'() {
        reportInfo """
            The agent keeps the skills it writes for itself in `~/.genie/skills`, one directory
            with a `SKILL.md` each. opencode looks for skills in directories of its own, such as
            `~/.config/opencode/skills`, and in the directories its configuration lists, where it
            expands a leading `~/` to the home directory: opencode 1 under `skills.paths`, opencode
            2 in `skills` itself. The build writes opencode's configuration into the image with
            `write-opencode-config.mjs`, and the profile names that file in `OPENCODE_CONFIG`. So
            that file lists `~/.genie/skills`, and `/oillamp/session/skills`, where the sandbox has
            the skills pulled from the lamp's `[[skills]]` repositories. The file is in the image, not in the agent's home,
            so every lamp has it from its next start on, and the agent cannot change it.
        """
        when: 'the opencode configuration writer is read'
            var writer = Files.readString(IMAGE.resolve('build/write-opencode-config.mjs'))

        then: 'the configuration it writes lists both directories, under `skills.paths` for opencode 1 and in `skills` for opencode 2'
            writer.contains('const GENIE_SKILLS = "~/.genie/skills";')
            writer.contains('const PULLED_SKILLS = "/oillamp/session/skills";')
            writer.contains('skills: { paths: [GENIE_SKILLS, PULLED_SKILLS] },')
            writer.contains('config.skills = [GENIE_SKILLS, PULLED_SKILLS];')
    }

    @Requires({ Spike.run('node', '--version').ok })
    def 'opencode\'s configuration limits each Eden AI model\'s answers to what the EU catalog gives that model, and to 8192 tokens where it gives nothing'() {
        reportInfo """
            Every answer of a model is limited in length, thinking included. opencode reads the
            limit of each model from `limit.output` in its configuration, and asks the model for
            at most that many tokens. An answer that reaches the limit stops in the middle, often
            while the agent writes a large file. (opencode 1 also had a cap of its own, 32000
            tokens, which it applied whatever `limit.output` said. opencode 2 has none.)

            The build writes opencode's configuration into the image with
            `write-opencode-config.mjs`. The script takes the models from the catalog of Eden AI's
            EU endpoint, `https://api.eu.edenai.run/v3/models`, whose entry for a model gives that
            model's own limit in `max_output_tokens`, and copies it into `limit.output`. Oillamp
            does not choose these limits itself: Eden publishes them, and they change as Eden adds
            and updates models. The catalog is read when the image is built, so a lamp gets new
            limits with `oillamp update`.

            Some entries give no `max_output_tokens`. For those models the script pins
            `limit.output` to 8192 tokens, the default of pi's Eden AI extension. A higher guess
            is not safe: a model asked for more tokens than it can give may refuse the request
            with 400 instead of giving a shorter answer, and then every request to that model
            fails.

            Here the script runs with Node.js, and `fetch` answers from a stand-in for Eden's
            catalog with three EU models: one whose entry gives 128000 tokens, one whose entry
            gives 4096, and one whose entry has no `max_output_tokens`. The script writes the
            configuration for opencode 2, whose models are under the provider `edenai-eu`.
        """
        given: 'a module that Node.js loads first, and that makes `fetch` answer with a catalog of three EU models'
            var model = { String id, Integer maxOutputTokens ->
                [id: id, regions: [[code: 'eu', name: 'Europe']], capabilities: [output_modalities: ['text']]] +
                        (maxOutputTokens == null ? [:] : [max_output_tokens: maxOutputTokens])
            }
            var catalog = JsonOutput.toJson([data: [
                    model('example/gives-128000', 128000),
                    model('example/gives-4096', 4096),
                    model('example/gives-none', null),
            ]])
            var standIn = temp.resolve('stand-in-catalog.mjs')
            Files.writeString(standIn, "globalThis.fetch = async () => new Response(${JsonOutput.toJson(catalog)});\n")

        when: '`write-opencode-config.mjs` writes opencode\'s configuration from that catalog'
            var configuration = temp.resolve('opencode.json')
            var run = Spike.run('node', '--import', standIn.toUri().toString(),
                    IMAGE.resolve('build/write-opencode-config.mjs').toString(), configuration.toString())
            assert run.ok, run.describe()
            var models = new JsonSlurper().parse(configuration.toFile()).providers['edenai-eu'].models

        then: 'the configuration lists the three models'
            models.keySet() == ['example/gives-128000', 'example/gives-4096', 'example/gives-none'] as Set

        and: 'each model\'s `limit.output` is the `max_output_tokens` of its catalog entry, and 8192 for the entry without one'
            models['example/gives-128000'].limit.output == 128000
            models['example/gives-4096'].limit.output == 4096
            models['example/gives-none'].limit.output == 8192
    }

    @Requires({ Spike.run('node', '--version').ok })
    def 'opencode 2 is offered only the EU models, under oillamp\'s own provider `edenai-eu`, and its built-in provider `edenai` is turned off'() {
        reportInfo """
            opencode 2 brings a catalog of models of its own, and Eden AI is in it, under the
            built-in provider ID `edenai`. Most of those models are not served by Eden AI's EU
            endpoint. opencode 2 adds its catalog's models to any provider whose ID the catalog
            knows, and it ignores `whitelist`, with which opencode 1 kept them out. A model that
            only that catalog lists would reach the model relay, and Eden's EU endpoint would
            refuse it.

            So `write-opencode-config.mjs` puts the models of Eden's EU catalog under a provider
            ID that opencode's catalog does not know, `edenai-eu`, and adds the policy statement
            `provider.use` `edenai` `deny`, which removes the built-in provider from opencode's
            model selection. The provider `edenai-eu` sends its requests to the model relay, with
            the placeholder key from `EDENAI_API_KEY`, and puts each answer's token limit into
            `max_tokens`, the field opencode 1 sent.

            Here the script runs with Node.js, for opencode 2, and `fetch` answers from a stand-in
            for Eden's catalog with two models: `example/served-in-eu`, whose entry lists the
            region `eu`, and `example/served-in-us`, whose entry lists only `us`.
        """
        given: 'a stand-in for Eden\'s catalog with one model served in the EU and one served only in the US'
            var catalog = [euModel('example/served-in-eu'), usModel('example/served-in-us')]

        when: '`write-opencode-config.mjs` writes the configuration for opencode 2'
            var configuration = writeOpencodeConfiguration(catalog, '2')

        then: 'the only provider is `edenai-eu`, and it lists only the EU model'
            configuration.providers.keySet() == ['edenai-eu'] as Set
            var provider = configuration.providers['edenai-eu']
            provider.models.keySet() == ['example/served-in-eu'] as Set

        and: 'it sends requests to the relay, with the key from `EDENAI_API_KEY` and the limit in `max_tokens`'
            provider.settings.baseURL == 'http://127.0.0.1:3129/v3'
            provider.env == ['EDENAI_API_KEY']
            provider.compatibility.maxTokensField == 'max_tokens'

        and: 'a policy turns the built-in provider `edenai` off'
            configuration.policies == [[action: 'provider.use', resource: 'edenai', effect: 'deny']]
    }

    @Requires({ Spike.run('node', '--version').ok })
    def 'opencode 2 offers the reasoning efforts that Eden\'s catalog names for a model, and no choice where it names none'() {
        reportInfo """
            Many models can think before they answer, and take a request's `reasoning_effort`,
            such as `low` or `high`, to say how much. In opencode, the user picks the effort next
            to the model. opencode 2 offers a choice for a model of a configured provider only
            when the model's `capabilities.reasoning` lists the efforts in `effort`. With
            `supported` alone, it offers none.

            Which efforts a model accepts differs from model to model, and Eden's catalog names
            them in `reasoning.supported_efforts`. `write-opencode-config.mjs` copies that list.
            Some models can reason, but their entry names no efforts. For those it lists none,
            because Eden may refuse a request with an effort the model does not know.

            Here the script runs with Node.js, for opencode 2, and `fetch` answers from a stand-in
            for Eden's catalog with three EU models: one that reasons with the efforts `low`,
            `high` and `max`, one that reasons and names no efforts, and one that does not reason.
        """
        given: 'a stand-in for Eden\'s catalog with the three models'
            var reasons = [capabilities: [output_modalities: ['text'], supports_reasoning: true]]
            var catalog = [
                    euModel('example/names-efforts') + reasons + [reasoning: [supported_efforts: ['low', 'high', 'max']]],
                    euModel('example/names-no-efforts') + reasons + [reasoning: [supported_efforts: null]],
                    euModel('example/does-not-reason'),
            ]

        when: '`write-opencode-config.mjs` writes the configuration for opencode 2'
            var models = writeOpencodeConfiguration(catalog, '2').providers['edenai-eu'].models

        then: 'the first model lists the efforts of its catalog entry'
            models['example/names-efforts'].capabilities.reasoning == [supported: true, effort: ['low', 'high', 'max']]

        and: 'the second is marked as reasoning, without efforts, and the third as not reasoning'
            models['example/names-no-efforts'].capabilities.reasoning == [supported: true]
            models['example/does-not-reason'].capabilities.reasoning == [supported: false]
    }

    @Requires({ Spike.run('node', '--version').ok })
    def 'opencode 2 in the sandbox does not update itself, so `oillamp update` decides its version'() {
        reportInfo """
            A lamp chooses its opencode with `agent_tools.versions.opencode`, and `oillamp update`
            installs that version into a new image. opencode 2 can update itself, and would put
            the newer copy where the agent can write, in its home, where it outlasts the session and
            is found before the image's copy. Then the lamp's setting and `oillamp update` would
            no longer decide which opencode the agent runs. So the configuration sets `update` to
            `disable`.

            Here `write-opencode-config.mjs` runs with Node.js, for opencode 2, with a stand-in
            for Eden's catalog that lists one EU model.
        """
        when: '`write-opencode-config.mjs` writes the configuration for opencode 2'
            var configuration = writeOpencodeConfiguration([euModel('example/served-in-eu')], '2')

        then: 'its `update` is `disable`'
            configuration.update == 'disable'
    }

    @Requires({ Spike.run('node', '--version').ok })
    def 'For a lamp that pins opencode 1, the configuration has the shape opencode 1 reads: the provider `edenai`, with a `whitelist` of the EU models'() {
        reportInfo """
            A lamp made before opencode 2 may pin an opencode 1 release in
            `agent_tools.versions.opencode`, and opencode 1 does not read the configuration
            opencode 2 reads. The installer passes `write-opencode-config.mjs` the major version
            of the opencode it installed, and for opencode 1 the script writes the shape opencode
            1 reads: the built-in provider `edenai`, pointed at the model relay with
            `options.baseURL`, its models from Eden's EU catalog, and a `whitelist` with their IDs,
            which keeps opencode 1's own catalog models out of the list.

            Here the script runs with Node.js, for opencode 1, and `fetch` answers from a stand-in
            for Eden's catalog with two models: `example/served-in-eu`, whose entry lists the
            region `eu`, and `example/served-in-us`, whose entry lists only `us`.
        """
        given: 'a stand-in for Eden\'s catalog with one model served in the EU and one served only in the US'
            var catalog = [euModel('example/served-in-eu'), usModel('example/served-in-us')]

        when: '`write-opencode-config.mjs` writes the configuration for opencode 1'
            var configuration = writeOpencodeConfiguration(catalog, '1')

        then: 'it has the provider `edenai` under `provider`, pointed at the relay, and no `providers`'
            configuration.provider.keySet() == ['edenai'] as Set
            configuration.provider.edenai.options.baseURL == 'http://127.0.0.1:3129/v3'
            configuration.providers == null

        and: 'the provider lists only the EU model, and so does its `whitelist`'
            configuration.provider.edenai.models.keySet() == ['example/served-in-eu'] as Set
            configuration.provider.edenai.whitelist == ['example/served-in-eu']
    }

    def 'The image installs SDKMAN where it can be written to, which is not where it is built'() {
        reportInfo """
            SDKMAN is how a JVM project gets the JDK, Groovy or Gradle it asks for, and it is the
            only way to get one here: there is no sudo, no apt, and the root filesystem is
            read-only.

            The read-only filesystem is also why SDKMAN cannot be used from `/usr/local`. It writes
            while it works, candidates, caches and a lock file, so the copy that is used must be
            somewhere writable. The agent's home is writable and outlives the session, so a JDK
            installed in one session is still there in the next.

            The copy is made as `agent`, not as root. `/home/agent` is a bind mount from the lamp,
            and uid 1000 inside the container is the human outside it, while root inside is a
            subordinate id whose files they would find hard to delete afterwards.
        """
        when: 'the installer script, the entrypoint and the profile are read'
            var installer = Files.readString(IMAGE.resolve('build/install-sdkman.sh'))
            var entrypoint = Files.readString(
                    IMAGE.resolve('rootfs/usr/local/lib/oillamp/entrypoint'))
            var profile = Files.readString(IMAGE.resolve('rootfs/etc/profile.d/oillamp.sh'))

        then: 'the build puts it outside the home, where a bind mount cannot hide it'
            installer.contains('SDKMAN_DIR=/usr/local/share/oillamp/sdkman')

        and: 'and does not let the installer edit a shell profile of its own choosing'
            installer.contains('rcupdate=false')

        and: 'prompts are turned off, because an agent over ssh cannot answer one'
            installer.contains('sdkman_auto_answer=true')

        and: 'and nothing about it can fail the build'
            installer.contains('exit 0')
            installer.readLines().any { it.startsWith('main ||') }

        then: 'the entrypoint copies it into the home as the agent, once'
            entrypoint.contains('seed_sdkman')
            entrypoint.contains('setpriv --reuid=agent --regid=agent')
            entrypoint.contains('cp -a "$source" /home/agent/.sdkman')

        and: 'leaving an existing one alone, candidates and all'
            entrypoint.contains('[ -e /home/agent/.sdkman ] && return 0')

        and: 'and cannot take the session down with it'
            entrypoint.contains('seed_sdkman || true')

        then: 'the login shell sources the copy in the home, not the one in the image'
            profile.contains('export SDKMAN_DIR="$HOME/.sdkman"')
            profile.contains('. "$SDKMAN_DIR/bin/sdkman-init.sh"')

        and: 'guarded, because sdkman-init.sh is bash and /bin/sh here is not'
            profile.contains('[ -n "${BASH_VERSION:-}" ]')
    }

    def 'Only the JDK install in the Containerfile enables the Adoptium APT repository'() {
        reportInfo '''
            Downloading Adoptium's signing key fails the build step it is in when Adoptium is
            unreachable. The shell and desktop use Debian packages, so the Containerfile must
            leave Adoptium disabled until the toolchain needs the JDK. With
            `WITH_TOOLCHAIN=false`, the build skips the JDK and its repository setup.
        '''
        when: 'the scenario reads the Containerfile and joins the continued lines of each `RUN` instruction'
            var instructions = Files.readString(IMAGE.resolve('Containerfile')).replace('\\\n', ' ').readLines()
            var jdkInstall = instructions.find { it.startsWith('RUN ') && it.contains('${JDK_PACKAGE}') }

        then: 'the signing-key download and repository setup are in the same `WITH_TOOLCHAIN` branch as the JDK install'
            instructions.findAll { it.startsWith('RUN ') && it.contains('api/gpg/key/public') } == [jdkInstall]
            instructions.findAll { it.startsWith('RUN ') && it.contains('adoptium.list') } == [jdkInstall]
            jdkInstall.startsWith('RUN if [ "${WITH_TOOLCHAIN}" = "true" ]; then')

        and: 'the branch enables Adoptium before it refreshes the package indices and installs the JDK afterward'
            jdkInstall.indexOf('adoptium.list') < jdkInstall.indexOf('apt-get update')
            jdkInstall.indexOf('apt-get update') < jdkInstall.indexOf('${JDK_PACKAGE}')
    }

    def '`install-node.sh` rejects Node 20 when the image requests Node 24, and accepts `lts` and `current`'() {
        reportInfo '''
            NodeSource's setup script can exit zero after failing to configure its package repository.
            `apt-get install nodejs` can then succeed using Debian's package. The image build must
            reject that result if it does not provide the requested Node major version.
            `image.node_version` may also name one of NodeSource's lines, `lts` or `current`. No
            version number can be checked for those, so the installer accepts what it installed.
        '''
        given: 'a stubbed NodeSource setup and APT install that both exit zero, and `node --version` reporting a version'
            var bin = Files.createDirectory(temp.resolve('bin'))
            [curl: '''
                while [ "$#" -gt 0 ] && [ "$1" != -o ]; do shift; done
                [ "$#" -ge 2 ] || exit 1
                printf 'exit 0\\n' > "$2"
            ''', 'apt-get': 'exit 0', node: "printf '%s\\n' '${installed}'", rm: '''
                # Do not touch the host's APT lists.
                case "$2" in "$TMPDIR"/*) /bin/rm "$@" ;; esac
            '''].each { name, script ->
                Files.writeString(bin.resolve(name), '#!/bin/sh\n' + script).toFile().setExecutable(true)
            }

        when: '`install-node.sh` requests a Node version'
            var install = new ProcessBuilder('bash', IMAGE.resolve('build/install-node.sh').toString(), requested)
            install.environment().put('PATH', bin.toString() + ':/usr/bin:/bin')
            install.environment().put('TMPDIR', temp.toString())
            var process = install.redirectErrorStream(true).start()
            var output = process.inputStream.text
            var status = process.waitFor()

        then: 'the installer rejects only a different major, naming the expected and installed versions'
            status == expectedStatus
            output.contains(expectedOutput)

        where:
            requested | installed  | expectedStatus | expectedOutput
            '24'      | 'v24.2.0'  | 0              | 'v24.2.0'
            '24'      | 'v20.19.2' | 1              | 'expected Node.js 24, got v20.19.2'
            'lts'     | 'v24.2.0'  | 0              | 'v24.2.0'
            'current' | 'v25.1.0'  | 0              | 'v25.1.0'
    }

    def 'The image installs SearXNG, for `lamp search`, with the toolchain, at the commit `SEARXNG_COMMIT` pins'() {
        reportInfo """
            `lamp search` asks SearXNG, a meta search engine, which the image build installs into
            `/opt/searxng` with `build/install-searxng.sh`. SearXNG's engines are scrapers, which
            its developers fix whenever a search site changes its pages, so the version matters:
            the Containerfile pins one commit in the build argument `SEARXNG_COMMIT`, and moving
            that pin is how a lamp gets newer fixes. The install is part of the developer
            toolchain, which an image built with `WITH_TOOLCHAIN=false`, as the spikes build it,
            leaves out.
        """
        when: 'the Containerfile is read'
            var lines = Files.readString(IMAGE.resolve('Containerfile')).readLines()

        then: '`SEARXNG_COMMIT` names one commit, by its 40 hexadecimal digits'
            lines.any { it ==~ /ARG SEARXNG_COMMIT=[0-9a-f]{40}/ }

        and: 'the line that runs `install-searxng.sh` with that commit is inside `if [ "${WITH_TOOLCHAIN}" = "true" ]`'
            var install = lines.findIndexOf { it.trim() == '/tmp/oillamp-build/install-searxng.sh "${SEARXNG_COMMIT}" ; \\' }
            install > 0
            lines[install - 1] == 'RUN if [ "${WITH_TOOLCHAIN}" = "true" ]; then \\'
    }

    def 'When SearXNG cannot be installed, the image still builds, without SearXNG and so without search'() {
        reportInfo """
            Search is one tool among many in the sandbox. If GitHub or the Python package index
            cannot be reached while the image is built, the build must go on, as it does when
            SDKMAN or a harness fails to install, rather than leave the user with no sandbox at
            all. `install-searxng.sh` then warns, removes what it had installed, and exits with 0.
            Without `/opt/searxng`, `lamp search` says that SearXNG is not installed in this image.

            The scenario runs the script with `SEARXNG_DIR` pointing at a temporary directory
            instead of `/opt/searxng`, and `SEARXNG_REPOSITORY` at a directory that is not a git
            repository, so that the first step, fetching SearXNG's source, fails.
        """
        given: 'a directory to install into, and a repository that does not exist'
            var directory = temp.resolve('searxng')
            var nowhere = temp.resolve('not-a-repository')

        when: '`install-searxng.sh` is run'
            var install = new ProcessBuilder('bash', IMAGE.resolve('build/install-searxng.sh').toString(),
                    '219b63b207c98b85471de5abab773e76432f1961')
            install.environment().putAll(SEARXNG_DIR: directory.toString(), SEARXNG_REPOSITORY: nowhere.toString())
            var process = install.redirectErrorStream(true).start()
            var output = process.inputStream.text
            process.waitFor()

        then: 'it exits with 0, and warns that the sandbox has no `lamp search`'
            process.exitValue() == 0
            output.contains('WARNING: SearXNG did not install — the sandbox has no lamp search')

        and: 'it leaves no directory behind'
            !Files.exists(directory)
    }

    def 'SearXNG\'s settings in the image: a Unix socket, JSON answers, no limiter, every request through the proxy, and no Google'() {
        reportInfo """
            SearXNG is made for public instances, and its settings, `etc/searxng/settings.yml` in
            the image, change that for one local user, the agent:

            - It listens on the Unix socket `/run/agent/searxng/searxng.sock`, not on a port.
              oillamp offers each port the agent listens on to the user, to open in their
              browser, and would offer SearXNG's at the first search.
            - It answers in JSON, which `lamp search` reads. SearXNG's default is HTML only.
            - Its limiter, which turns away bots, is off, and so is valkey, the database the
              limiter needs. Here the bot is the only user.
            - Every request to an engine goes through oillamp's proxy on `127.0.0.1:3128`. The
              sandbox has no DNS, and the lamp's network policy applies to searches as to any
              other request.
            - Google is not among the engines: it answers automated searches with captchas.
            - No `secret_key` is written in the file, where every image would share it. SearXNG
              refuses to run with its default key, so `lamp search` passes a new one at each start.
        """
        when: 'the settings are read'
            var settings = new YamlSlurper().parse(IMAGE.resolve('rootfs/etc/searxng/settings.yml'))

        then: 'SearXNG listens on the socket `/run/agent/searxng/searxng.sock`'
            settings.server.bind_address == 'unix:///run/agent/searxng/searxng.sock'

        and: 'it answers in JSON'
            'json' in settings.search.formats

        and: 'the limiter and valkey are off'
            settings.server.limiter == false
            settings.valkey.url == false

        and: 'every request goes through the proxy on `127.0.0.1:3128`'
            settings.outgoing.proxies == ['all://': ['http://127.0.0.1:3128']]

        and: 'it keeps some of SearXNG\'s engines, and Google is not among them'
            List<String> engines = settings.use_default_settings.engines.keep_only
            !engines.isEmpty()
            engines.every { !it.contains('google') }

        and: 'there is no `secret_key`'
            !settings.server.containsKey('secret_key')
    }

    def 'The Firefox of `lamp fetch` sends every request through the proxy, none of its own, and keeps downloads in its profile'() {
        reportInfo """
            `lamp fetch` starts a Firefox with a temporary profile, whose `user.js` begins with the
            preferences in `/usr/local/lib/oillamp/lamp-fetch-prefs.js`. There is no DNS in the
            sandbox, so the proxy must be set by hand (`network.proxy.type` 1; `lamp fetch` adds
            its address). And left to itself, Firefox asks servers of its own for updates,
            telemetry, safe-browsing lists and the like: requests the agent never made, which would
            go through the proxy under the lamp's network policy and look like the agent's. In a
            real session, the network log showed only the pages' own hosts. This scenario checks
            that the preferences which stop those requests are there, each with the value that
            stops it, and that images are not loaded, which saves time and requests. It also
            checks two preferences `lamp fetch` relies on: JSON is shown as its text, not in
            Firefox's JSON viewer, and a URL Firefox downloads goes, without a question, into the
            directory `lamp fetch` names in `browser.download.dir`, inside the profile, never into
            the agent's `~/Downloads`.
        """
        when: 'the preferences are read, as `name: value`'
            var prefs = Files.readAllLines(IMAGE.resolve('rootfs/usr/local/lib/oillamp/lamp-fetch-prefs.js'))
                    .findResults { (it =~ /^user_pref\("([^"]+)", (.+)\);$/).with { it.matches() ? [it.group(1), it.group(2)] : null } }
                    .collectEntries()

        then: 'the proxy is set by hand'
            prefs['network.proxy.type'] == '1'

        and: 'updates, telemetry, safe browsing, captive-portal checks and prefetching are off'
            prefs['app.update.disabledForTesting'] == 'true'
            prefs['toolkit.telemetry.enabled'] == 'false'
            prefs['datareporting.healthreport.uploadEnabled'] == 'false'
            prefs['browser.safebrowsing.malware.enabled'] == 'false'
            prefs['browser.safebrowsing.phishing.enabled'] == 'false'
            prefs['network.captive-portal-service.enabled'] == 'false'
            prefs['network.prefetch-next'] == 'false'

        and: 'images are not loaded'
            prefs['permissions.default.image'] == '2'

        and: 'JSON is shown as text, and downloads go into the directory in `browser.download.dir`, unasked'
            prefs['devtools.jsonview.enabled'] == 'false'
            prefs['browser.download.folderList'] == '2'
            prefs['browser.download.useDownloadDir'] == 'true'
            prefs['browser.download.always_ask_before_handling_new_types'] == 'false'
    }

    def '`lamp fetch`\'s Firefox listens for Marionette on port 2828 unless told otherwise, the port oillamp never offers'() {
        reportInfo """
            oillamp offers each port the agent listens on to the person (`[web] publish = "any"` or
            `"ask"`), except its own ports and port 2828, where `lamp fetch`'s headless Firefox
            listens for Marionette during a fetch (see `Supervising_A_Session_Spec`). The two
            numbers live in two places: oillamp's code, and lamp-fetch's default, which
            `LAMP_MARIONETTE_PORT` overrides only in tests. This scenario pins lamp-fetch's
            default, so that a change on one side cannot leave the other offering Firefox's port.
        """
        when: 'lamp-fetch\'s line that sets the Marionette port is read'
            var line = Files.readAllLines(IMAGE.resolve('rootfs/usr/local/lib/oillamp/lamp-fetch'))
                    .find { it.startsWith('MARIONETTE_PORT = ') }

        then: 'its default is 2828'
            line == 'MARIONETTE_PORT = int(os.environ.get("LAMP_MARIONETTE_PORT", "2828"))'
    }

    def 'The image has what `lamp fetch` needs: Firefox and pdftotext with the toolchain, and its program'() {
        reportInfo """
            `lamp fetch` reads pages with the image's Firefox, `firefox-esr`, and PDFs with
            `pdftotext`, from the Debian package `poppler-utils`. Both are installed with the
            developer toolchain, in the same `apt-get install` as Firefox, so an image built with
            `WITH_TOOLCHAIN=false` has neither. The program itself,
            `/usr/local/lib/oillamp/lamp-fetch`, comes from `rootfs/` and is made executable with
            the other helpers.
        """
        when: 'the Containerfile is read'
            var containerfile = Files.readString(IMAGE.resolve('Containerfile'))

        then: 'Firefox and poppler-utils are installed together, with the toolchain'
            containerfile.contains('        firefox-esr libatk-wrapper-java poppler-utils \\')

        and: '`lamp-fetch` is made executable'
            containerfile.contains('/usr/local/lib/oillamp/lamp-fetch /usr/local/bin/lamp')
            Files.isExecutable(IMAGE.resolve('rootfs/usr/local/lib/oillamp/lamp-fetch'))
    }

    private static List<Path> getAllImageFiles() {
        Files.walk(IMAGE).filter { Files.isRegularFile(it) }.toList()
    }

    /** What EDENAI_EU_ONLY is after running `line` in bash with OILLAMP_MODEL_EU_ONLY set to `value`. */
    private static String euOnlyWith(String line, String value) {
        var bash = new ProcessBuilder('bash', '-c', line + '\nprintf %s "${EDENAI_EU_ONLY:-}"')
        bash.environment().remove('EDENAI_EU_ONLY')
        if (value != null) bash.environment().put('OILLAMP_MODEL_EU_ONLY', value)
        else bash.environment().remove('OILLAMP_MODEL_EU_ONLY')
        var process = bash.start()
        var out = process.inputStream.text
        process.waitFor()
        out
    }

    /** An entry of Eden's model catalog for a text model served in the EU. */
    private static Map euModel(String id) {
        [id: id, regions: [[code: 'eu', name: 'Europe']], capabilities: [output_modalities: ['text']]]
    }

    /** An entry of Eden's model catalog for a text model served only in the US. */
    private static Map usModel(String id) {
        [id: id, regions: [[code: 'us', name: 'United States']], capabilities: [output_modalities: ['text']]]
    }

    /**
     * Runs `write-opencode-config.mjs` for the given opencode major version, with `fetch` answering
     * from a stand-in that lists `models` as Eden's catalog, and returns the configuration it wrote.
     */
    private Object writeOpencodeConfiguration(List<Map> models, String major) {
        var standIn = temp.resolve('stand-in-catalog-' + UUID.randomUUID() + '.mjs')
        Files.writeString(standIn, "globalThis.fetch = async () => new Response(${JsonOutput.toJson(JsonOutput.toJson([data: models]))});\n")
        var configuration = temp.resolve('opencode-' + UUID.randomUUID() + '.json')
        var run = Spike.run('node', '--import', standIn.toUri().toString(),
                IMAGE.resolve('build/write-opencode-config.mjs').toString(), configuration.toString(), major)
        assert run.ok, run.describe()
        new JsonSlurper().parse(configuration.toFile())
    }
}
