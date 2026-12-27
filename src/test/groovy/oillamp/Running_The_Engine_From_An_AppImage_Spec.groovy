package oillamp

import dev.lamp.LampClient
import spock.lang.Narrative
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.spi.ToolProvider

@Title('Running the engine from an AppImage')
@Narrative('''
An application that uses oillamp as a library, such as the Oillamp GUI / Genies, starts oillamp's
engine as a separate process. The engine uses the application's own Java runtime and jars. A lamp can
be left running when the application is closed, and its engine then still needs these files.

An AppImage is one file that holds a whole application. While the application is open, the contents of
that file are mounted as a folder. When the application is closed, the folder disappears. So for an
AppImage, oillamp copies the Java runtime and the jars into its cache, `$XDG_CACHE_HOME/oillamp`, and
starts the engine from the copy. An application installed as a package, such as a `.deb`, needs no copy.

Each scenario starts a small application as a real process, with a Java runtime of its own. The
application asks oillamp which lamps are running, with `LampClient.local()` and `CliCommand.List`, and
oillamp starts a real engine to answer that. The engine asks `podman`. The `podman` here is a small
script that answers "none", and writes down which Java and which jars the engine that called it was
started with. An ordinary folder takes the place of the mounted AppImage.
''')
@Subject(LampClient)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Running_The_Engine_From_An_AppImage_Spec extends Specification {

    static final String ANSWERED = 'the engine answered: 0 lamps are running'

    @Shared @TempDir Path parts
    @TempDir Path tmp
    final List<Process> started = []

    /** Makes what all the applications here consist of: a small Java runtime, the application's class, and the jars. */
    def setupSpec() {
        var source = Files.writeString(parts.resolve('Application.java'), '''
            import dev.cli.CliCommand;
            import dev.lamp.LampClient;

            /** Asks oillamp which lamps are running, once for each line of its input. */
            public class Application {
                public static void main(String[] arguments) {
                    var input = new java.util.Scanner(System.in);
                    while (input.hasNextLine()) {
                        input.nextLine();
                        try {
                            var lamps = LampClient.local().run(new CliCommand.List());
                            System.out.println("the engine answered: " + lamps.size() + " lamps are running");
                        } catch (Exception problem) {
                            System.out.println(problem.getMessage());
                        }
                    }
                }
            }
        ''')
        var classpath = System.getProperty('java.class.path').split(File.pathSeparator).collect { Path.of(it) }.findAll { Files.exists(it) }
        var folders = classpath.findAll { Files.isDirectory(it) && it.fileName.toString() == 'main' }
        run('javac', '-proc:none', '-cp', classpath.join(File.pathSeparator), '-d', parts.resolve('classes').toString(), source.toString())
        run('jar', '--create', '--file', parts.resolve('oillamp.jar').toString(),
            *[*folders, parts.resolve('classes')].collectMany { ['-C', it.toString(), '.'] })
        classpath.findAll { it.fileName.toString() ==~ /(jackson|sprouts|slf4j-api|jspecify).*\.jar/ }
                 .each { Files.copy(it, Files.createDirectories(parts.resolve('libraries')).resolve(it.fileName)) }
        run('jlink', '--add-modules', 'java.base,java.net.http,java.sql,jdk.httpserver,jdk.unsupported', '--output', parts.resolve('runtime').toString())
    }

    def cleanup() {
        started.each { it.destroyForcibly().waitFor() }
    }

    def 'The engine\'s files are still there after the AppImage is no longer mounted'() {
        reportInfo """
            Let's consider a user who opens the Oillamp GUI / Genies from an AppImage, lights a lamp,
            and closes the window but leaves the lamp running. The mounted folder then disappears.
            The lamp's engine keeps running, and still needs its Java runtime and its jars, because
            Java reads a class from its jar only when the class is first used.

            Here, an ordinary folder takes the place of the mounted one, and `podman` does not answer
            the engine until that folder is deleted.
        """
        given: 'an open AppImage, whose engine is waiting for the answer of `podman`'
            var mounted = mount('version 1')
            var application = open(mounted, podmanWaits: true)
            application.askWhichLampsAreRunning()
            var engine = application.engine()

        expect: 'the engine was started from a copy in the cache: its Java and all its jars are there'
            engine.files.every { it.startsWith(cache()) }

        when: 'the mounted folder disappears, and only then `podman` answers'
            mounted.toFile().deleteDir()
            application.letPodmanAnswer()

        then: 'the engine finishes its work'
            application.answer() == ANSWERED
    }

    def 'A new version runs its own engine, even if it replaced the AppImage while the old version was open'() {
        reportInfo """
            Let's consider a user who has version 1 open, and downloads version 2 to the same file.
            Version 1 stays mounted until it is closed. If the user now lights a lamp in version 1,
            oillamp copies version 1's files, although the AppImage file is version 2 already.

            If oillamp named the copy after the AppImage file, version 2 would later find that copy
            under its own name, and start its engine with version 1's files. So the name of a copy
            depends on the files that are in it.
        """
        given: 'version 1 has started an engine, so there is a copy of version 1 in the cache'
            var first = open(mount('version 1'))
            first.askWhichLampsAreRunning()
            assert first.answer() == ANSWERED

        when: 'version 2, whose AppImage file has the same path, starts an engine'
            var second = open(mount('version 2'))
            second.askWhichLampsAreRunning()

        then: 'that engine runs from a copy of its own, which contains version 2'
            second.answer() == ANSWERED
            second.engine().copy != first.engine().copy
            versionIn(second.engine().copy) == 'version 2'
    }

    def 'The copy of an earlier version is deleted once it was not used for a day, unless an engine still runs from it'() {
        reportInfo """
            Each copy of the Oillamp GUI / Genies takes about 100 MB. So when a new version makes its
            copy, oillamp deletes the copies of earlier versions. But a lamp can run for days, and its
            engine needs its files until it ends. So a copy that an engine runs from is kept.

            The cache is a symbolic link here, as for a user who keeps it on another disk. Linux says
            of a running engine only where its files really are, which is not the path in the cache.
        """
        given: 'a cache that is a symbolic link to another folder'
            Files.createSymbolicLink(tmp.resolve('cache'), Files.createDirectories(tmp.resolve('other disk')))

        and: 'the copies of version 1 and version 2, whose engines have ended'
            var applications = ['version 1', 'version 2'].collect { open(mount(it)) }
            applications.each { it.askWhichLampsAreRunning() }
            assert applications.every { it.answer() == ANSWERED }
            var copies = applications.collect { it.engine().copy }

        and: 'an engine that still runs from the copy of version 1'
            var third = open(mount('version 3'))
            var first = open(tmp.resolve('mount of version 1'), podmanWaits: true)
            first.askWhichLampsAreRunning()
            assert first.engine().copy == copies[0]

        and: 'both copies were last used two days ago'
            copies.each { Files.setLastModifiedTime(it, FileTime.from(Instant.now() - Duration.ofDays(2))) }

        when: 'version 3 starts an engine'
            third.askWhichLampsAreRunning()
            assert third.answer() == ANSWERED

        then: 'the copy of version 1 is still there, and the copy of version 2 is deleted'
            Files.exists(copies[0])
            !Files.exists(copies[1])

        when: '`podman` answers the engine of version 1'
            first.letPodmanAnswer()

        then: 'that engine finishes its work'
            first.answer() == ANSWERED
    }

    def 'The copy of an earlier version is kept if an engine was started from it within the last day'() {
        reportInfo """
            Let's consider a user who keeps two versions of an application, and opened version 1 a
            moment ago. No engine runs from the copy of version 1 yet, but one may be about to start.
            If version 2 deleted that copy now, the engine of version 1 could not start. So each time
            an engine is started from a copy, oillamp sets the time of the copy's folder to now, and
            it deletes only copies whose time is more than a day old.
        """
        given: 'version 1, whose copy was made two days ago'
            var first = open(mount('version 1'))
            first.askWhichLampsAreRunning()
            assert first.answer() == ANSWERED
            var copy = first.engine().copy
            Files.setLastModifiedTime(copy, FileTime.from(Instant.now() - Duration.ofDays(2)))

        and: 'version 1 has just started another engine from that copy, which has ended'
            first.askWhichLampsAreRunning()
            assert first.answer() == ANSWERED

        when: 'version 2 starts an engine, and so makes its own copy'
            var second = open(mount('version 2'))
            second.askWhichLampsAreRunning()
            assert second.answer() == ANSWERED

        then: 'the copy of version 1 is still there'
            second.engine().copy != copy
            Files.exists(copy)
    }

    def 'An engine can be started although the classpath names a jar that was never there'() {
        reportInfo """
            Let's consider an application whose start script puts `optional-driver.jar` on the
            classpath, a jar that this user never installed. Java ignores a jar that does not exist,
            so the application opens and works. Oillamp starts the engine with the same classpath,
            and the engine works too.

            But oillamp also has to notice when an upgrade has deleted its files while the application
            was open. If it took any missing jar for the sign of an upgrade, it would refuse to start
            the engine, and tell the user to close the application and open it again. That could never
            help, since `optional-driver.jar` would still be missing. So oillamp checks only the jar
            that contains its own classes.

            This is the same for an installed application and for an AppImage. An AppImage's engine
            is started from a copy, and the missing jar does not prevent that copy.
        """
        given: 'an open application with `optional-driver.jar` on its classpath, which does not exist'
            var folder = mount('version 1')
            var application = open(folder, isAppImage: isAppImage, alsoOnTheClasspath: folder.resolve('drivers/optional-driver.jar'))

        when: 'it asks which lamps are running'
            application.askWhichLampsAreRunning()

        then: 'the engine starts and answers'
            application.answer() == ANSWERED

        and: 'for the AppImage, it was started from a copy in the cache'
            !isAppImage || application.engine().files.every { it.startsWith(cache()) }

        where:
            isAppImage << [false, true]
    }

    def 'When an upgrade removed oillamp\'s jar while the program was open, oillamp says to open the program again'() {
        reportInfo """
            Let's consider a user who has the Oillamp GUI / Genies open, installed from a `.deb`,
            while the computer installs a new version of it. The jar of the new version has another
            name, and the jar of the old version is deleted. The window stays open, but Java cannot
            start an engine from a deleted jar. Its own message would only be that it cannot find the
            main class. So oillamp does not try, and says what happened and what the user can do.
        """
        given: 'an open application that was installed as a package, and whose engine works'
            var folder = mount('version 1')
            var application = open(folder, isAppImage: false)
            application.askWhichLampsAreRunning()
            assert application.answer() == ANSWERED

        when: 'an upgrade deletes the jar with oillamp\'s classes, and the application asks again'
            Files.delete(folder.resolve('lib/app/oillamp.jar'))
            application.askWhichLampsAreRunning()

        then: 'the answer says what happened, what to do, and which file is gone'
            var answer = application.answer()
            answer.contains('was updated or removed while it was open. Close it and open it again.')
            answer.contains('oillamp.jar is gone')
    }

    def 'From an AppImage that does not keep its Java and jars in the folder `lib`, the engine runs without a copy'() {
        reportInfo """
            Oillamp copies the folders `lib` and `libexec` of an AppImage. For the Oillamp GUI /
            Genies, these contain everything an engine needs. Another application may arrange its
            files differently: many AppImages have them in `usr/lib`. A copy of `lib` alone would then
            lack the Java runtime or the jars, and the engine could not start from it.

            So oillamp makes no copy then, and starts the engine from the mounted folder. Such an
            engine works, but only for as long as the application is open.
        """
        given: 'an open AppImage with its Java runtime in the folder `runtime` and its jars in the folder `jars`'
            var mounted = mount('version 1', runtime, jars)
            var application = open(mounted, runtime: runtime, jars: jars)

        when: 'it asks which lamps are running'
            application.askWhichLampsAreRunning()

        then: 'the engine starts from the mounted folder, and answers'
            application.answer() == ANSWERED
            application.engine().files.every { it.startsWith(mounted) }

        where:
            runtime           | jars
            'usr/lib/runtime' | 'usr/lib/app'
            'lib/runtime'     | 'app'
    }

    def 'The engine\'s files are copied too when the AppImage is mounted in a folder that is reached through a symbolic link'() {
        reportInfo """
            An AppImage is mounted in the folder for temporary files, which is `/tmp` unless the
            variable `TMPDIR` names another. Let's consider a user whose `TMPDIR` is `/scratch`, a
            symbolic link to `/disk2/scratch`. The variable `APPDIR` then says that the AppImage is
            mounted in `/scratch`, while Java says that its runtime is in `/disk2/scratch`. Both are
            the same folder. If oillamp did not recognise that, it would make no copy, and the engine
            would lose its files when the application is closed.

            The classpath can have either path too. That depends on the start script of the application.
        """
        given: 'an AppImage that was opened through a symbolic link to its mounted folder'
            var mounted = mount('version 1')
            var link = Files.createSymbolicLink(tmp.resolve('link'), mounted)
            var application = open(link, jars: (classpathHasTheLink ? link : mounted).resolve('lib/app'))

        when: 'it asks which lamps are running'
            application.askWhichLampsAreRunning()

        then: 'the engine answers, and was started from a copy in the cache'
            application.answer() == ANSWERED
            application.engine().files.every { it.startsWith(cache()) }

        where:
            classpathHasTheLink << [true, false]
    }

    def 'The engine\'s files are copied too when the classpath names them through another folder, as in `bin/../lib/app/oillamp.jar`'() {
        reportInfo """
            The start script of an application is often in the folder `bin`, and names the jars from
            there: `bin/../lib/app/oillamp.jar`. That is the same file as `lib/app/oillamp.jar`.
            Oillamp copies the folder `lib`, but not the folder `bin`. If it took this jar for a file
            in `bin`, it would make no copy, and the engine would lose its files when the application
            is closed.
        """
        given: 'an open AppImage whose classpath names its jars through the folder `bin`'
            var mounted = mount('version 1')
            Files.createDirectories(mounted.resolve('bin'))
            var application = open(mounted, jars: 'bin/../lib/app')

        when: 'it asks which lamps are running'
            application.askWhichLampsAreRunning()

        then: 'the engine answers, and was started from a copy in the cache'
            application.answer() == ANSWERED
            application.engine().files.every { it.startsWith(cache()) }
    }

    def 'The engine\'s files are copied too when the classpath is written relative to the mounted folder'() {
        reportInfo """
            A start script can go to the mounted folder first, and then name the jars from there:
            `lib/app/oillamp.jar`. The engine is started in the same folder, so it would find these
            jars, but in the mounted folder, and would lose them when the application is closed. So
            oillamp has to recognise a relative path as one that leads into the mounted folder.
        """
        given: 'an open AppImage that was started in its mounted folder, with a relative classpath'
            var application = open(mount('version 1'), relativeClasspath: true)

        when: 'it asks which lamps are running'
            application.askWhichLampsAreRunning()

        then: 'the engine answers, and was started from a copy in the cache'
            application.answer() == ANSWERED
            application.engine().files.every { it.startsWith(cache()) }
    }

    /** Oillamp's cache, by its real path. */
    private Path cache() { tmp.resolve('cache/oillamp').toRealPath() }

    private static String versionIn(Path copy) { Files.readString(copy.resolve('lib/app/version.txt')) }

    /** The folder with the files of an application: its Java in `runtime`, and oillamp's jar with those it needs in `jars`. */
    private Path mount(String version, String runtime = 'lib/runtime', String jars = 'lib/app') {
        var mounted = tmp.resolve("mount of $version")
        Files.createDirectories(mounted.resolve(runtime).parent)
        // Hard links, since a real copy for every scenario takes longer.
        assert ['cp', '-rl', parts.resolve('runtime').toString(), mounted.resolve(runtime).toString()].execute().waitFor() == 0
        var folder = Files.createDirectories(mounted.resolve(jars))
        Files.copy(parts.resolve('oillamp.jar'), folder.resolve('oillamp.jar'))
        Files.list(parts.resolve('libraries')).withCloseable { all -> all.each { Files.copy(it, folder.resolve(it.fileName)) } }
        Files.writeString(folder.resolve('version.txt'), version)
        mounted
    }

    /** Opens the application in `folder`, as its start script would. */
    private Application open(Map<String, Object> how = [:], Path folder) {
        var jars = folder.resolve((how.jars ?: 'lib/app').toString())
        var classpath = Files.list(jars).withCloseable { it.toList() }.findAll { it.toString().endsWith('.jar') }
        if (how.alsoOnTheClasspath) classpath << (how.alsoOnTheClasspath as Path)
        if (how.relativeClasspath) classpath = classpath.collect { folder.relativize(it) }
        var notes = Files.createTempDirectory(tmp, 'application')
        var podman = Files.writeString(Files.createDirectories(notes.resolve('bin')).resolve('podman'), '''#!/bin/sh
            |tr '\\0' '\\n' < /proc/$PPID/cmdline > "$NOTES/engine.part" && mv "$NOTES/engine.part" "$NOTES/engine"
            |while [ -e "$NOTES/wait" ]; do sleep 0.05; done
            |echo '[]'
            |'''.stripMargin())
        podman.toFile().setExecutable(true)
        if (how.podmanWaits) Files.createFile(notes.resolve('wait'))
        var java = folder.resolve((how.runtime ?: 'lib/runtime') as String).resolve('bin/java')
        var builder = new ProcessBuilder(java.toString(), '-cp', classpath.join(File.pathSeparator), 'Application')
                .directory(folder.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT)
        var environment = builder.environment()
        environment.PATH = "${podman.parent}:${environment.PATH}".toString()
        environment.NOTES = notes.toString()
        environment.XDG_CACHE_HOME = tmp.resolve('cache').toString()
        environment.keySet().removeAll(['APPDIR', 'APPIMAGE'])
        if (how.isAppImage != false) { // An AppImage finds in these where it is mounted, and where its own file is.
            environment.APPDIR = folder.toString()
            environment.APPIMAGE = tmp.resolve('Application.AppImage').toString()
        }
        var process = builder.start()
        started << process
        new Application(process, notes)
    }

    private static void run(String tool, String... arguments) {
        assert ToolProvider.findFirst(tool).get().run(System.out, System.err, arguments) == 0
    }

    /** An open application, and what its `podman` wrote down about the engine. */
    private static class Application {
        private final Process process
        private final BufferedReader output
        private final Path notes

        Application(Process process, Path notes) {
            this.process = process
            this.output = process.inputReader()
            this.notes = notes
        }

        void askWhichLampsAreRunning() {
            process.outputWriter().with { write('ask\n'); flush() }
        }

        /**
         * What the application says, once the engine has answered or could not be started. It is read
         * on another thread, since reading a process's output cannot be interrupted by `@Timeout`.
         */
        String answer() { CompletableFuture.supplyAsync { output.readLine() }.get(60, TimeUnit.SECONDS) }

        void letPodmanAnswer() { Files.delete(notes.resolve('wait')) }

        /** The engine that last called `podman`, once it has. */
        Engine engine() {
            while (!Files.exists(notes.resolve('engine'))) Thread.sleep(20)
            var command = Files.readAllLines(notes.resolve('engine'))
            new Engine([command.first(), *command[command.indexOf('-cp') + 1].split(File.pathSeparator)].collect { Path.of(it) })
        }
    }

    /** An engine's process: the Java and the jars it was started with, Java first. */
    private static class Engine {
        final List<Path> files

        Engine(List<Path> files) { this.files = files }

        /** The folder in the cache that the engine runs from. */
        Path getCopy() {
            var java = files.first()
            java.root.resolve(java.subpath(0, java.findIndexOf { it.toString().startsWith('appimage-') } + 1))
        }
    }
}
