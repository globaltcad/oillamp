package oillamp

import dev.cli.LampExitStatus
import dev.oillamp.OilLamp
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

@Title('Cleaning up old sandbox images')
@Narrative('''
Every sandbox starts from an **image**: a Debian system with a desktop and the agent's tools, which
podman keeps on the disk. An image takes up to 2.8 GB. oillamp builds a new one when a lamp's
`[image]` settings change, when the user runs `oillamp update`, and when a new oillamp brings new
image files. Without cleaning up, the images from before would fill the disk.

An old image cannot simply be deleted when a lamp moves to a new one, because **lamps with the same
settings share an image**. So oillamp records which lamps use which image, in one file for all the
user's lamps:

```
 ~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json

   sandbox:1111…   used by  ~/lamps/north, ~/lamps/south
   sandbox:2222…   used by  ~/lamps/east
   sandbox:3333…   used by  no lamp                         → removed
```

After each successful start and each successful `oillamp update`, oillamp removes the recorded
images that no lamp needs. These rules decide:

- **An image belongs to the lamps that use it, and stays as long as one of them does.** A lamp uses
  the image it last started from, or was last updated to. How long ago that was does not matter.
- **A lamp stops using an image in two ways only:** it starts from another one or is updated to
  another one, or `oillamp remove` deletes the lamp.
- **A lamp that is not where it was still counts**, because it may have been moved, or be on a disk
  that is not attached. oillamp tells the user about its image instead of removing it.
- **A copy of a lamp is a lamp of its own.** What happens to the copy does not take the image from
  the original, even if the original was moved.
- **The newest image always stays**, because the next new lamp will most likely use it.
- **An image that is not in the record is never removed.** An older oillamp built it, and nothing
  says which lamps need it. oillamp names it to the user instead. The same holds for an image that
  was there before a lamp was first recorded for it: other lamps may use it too.
- **podman has the last word.** It refuses to remove an image that a container uses.

Removing an image never loses work: the agent's home is in the lamp's directory, not in the image.
A lamp whose image is gone only takes longer to start once.

Podman is simulated here. It keeps the names of the images it "builds", and builds nothing.
''')
@Subject(OilLamp)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Cleaning_Up_Old_Images_Spec extends Specification {

    static final String OLD_IMAGE = 'localhost/oillamp/sandbox:00000000000000aa'

    @TempDir Path tmp
    ScenarioHost host
    Path north
    Path south

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').podmanKeepsImages().clockAt(Instant.parse('2026-10-01T09:00:00Z')) }
        north = host.lampPath('north')
        south = host.lampPath('south')
    }

    def 'An image that two lamps share is removed only after both have moved to another one'() {
        reportInfo """
            Lamps with the same settings share one image. Here both lamps start with the default
            settings, and then each in turn gets the package `jq`, which needs another image. When
            the first lamp moves on, the second still needs the old image: removing it would cost
            the second lamp a build of many minutes at its next start. Only when the second lamp
            has moved on too is the old image of no use to anyone.
        """
        given: 'the lamps "north" and "south" have run with the default settings, from the same image'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            host.machine { it.generatedAgentId('southabc') }
            assert host.oillamp.run('at', south.toString()).status() == LampExitStatus.SUCCESS
            assert host.images.size() == 1
            var shared = host.images.first()

        when: '"north" gets the package `jq`, and is started'
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var northStart = host.oillamp.run('at', north.toString())

        then: 'it runs from a new image, and the old one stays for "south"'
            northStart.status() == LampExitStatus.SUCCESS
            host.images.size() == 2
            host.images.contains(shared)

        when: '"south" gets `jq` as well, and is started'
            installJq(south)
            var southStart = host.oillamp.run('at', south.toString())

        then: 'both lamps share the new image, and the old one is removed, with a line that says why'
            southStart.status() == LampExitStatus.SUCCESS
            host.images.size() == 1
            !host.images.contains(shared)
            southStart.console().contains("removing $shared: no lamp uses it any more")
    }

    def '`oillamp update` removes the image it replaces, even when the settings changed since that image was built'() {
        reportInfo """
            An update gives the lamp an image of its own, and the one before it is then of no use.
            oillamp must find that one in its record. It cannot work out its name from the lamp's
            settings, because the name is a hash of the settings the image was built with, and
            the user may have changed them since, as here.
        """
        given: 'a lamp that was started, so it has an image'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS

        and: 'that was updated, a day later, so it has another'
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            assert host.oillamp.run('update', north.toString()).status() == LampExitStatus.SUCCESS
            assert host.images.size() == 1
            var replaced = host.images.first()

        when: '`jq` is added to its packages, and the lamp is updated without a start in between'
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-03T09:00:00Z')) }
            var update = host.oillamp.run('update', north.toString())

        then: 'only the image of this update is left'
            update.status() == LampExitStatus.SUCCESS
            host.images.size() == 1
            !host.images.contains(replaced)
            update.console().contains("removing $replaced")
    }

    def 'After a start or an update that failed, the image the lamp had stays, whatever other lamps do'() {
        reportInfo """
            A new image is not worth much before a sandbox has started from it. If the build
            fails, or the sandbox does not come up, the user may undo the change to the settings
            and start again. That must not take a new build. So until a start or an update has
            succeeded, the lamp counts for the image it had as well as for the new one. Other lamps
            that start in the meantime clean up too, and must leave both alone.
        """
        given: 'the lamp "north" has run, and a day later "south", which has another image'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var working = host.images.first()
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS

        when: '"north" gets the package `curl`, and its sandbox does not start from the new image'
            var settings = Files.readString(north.resolve('oillamp.toml'))
            Files.writeString(north.resolve('oillamp.toml'),
                    settings.replace('# extra_apt_packages = []', 'extra_apt_packages = ["curl"]'))
            host.machine { it.clockAt(Instant.parse('2026-10-03T09:00:00Z'))
                              .commandFailing('podman run', 125, 'Error: no space left on device') }
            var failed = host.oillamp.run('at', north.toString())

        then: 'the start fails, and the image it had is still there'
            failed.status() == LampExitStatus.ERROR
            host.images.contains(working)

        when: 'an update of "north" is tried, and its build fails'
            host.machine { it.commandFailing('podman build', 1, 'npm could not be reached') }
            var update = host.oillamp.run('update', north.toString())

        then: 'the image is still there'
            update.status() == LampExitStatus.ERROR
            host.images.contains(working)

        when: '"south" is started, which cleans up'
            host.machine { it.answeringNormally('podman run').answeringNormally('podman build') }
            var other = host.oillamp.run('at', south.toString())

        then: 'that leaves the image alone too'
            other.status() == LampExitStatus.SUCCESS
            host.images.contains(working)

        when: 'the user takes `curl` out again, and starts "north"'
            Files.writeString(north.resolve('oillamp.toml'), settings)
            var start = host.oillamp.run('at', north.toString())

        then: 'it runs, and nothing had to be built'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')
    }

    def 'A lamp is recorded under its image before the image is built'() {
        reportInfo """
            Building an image takes minutes, and other lamps may start meanwhile and clean up.
            If a lamp were only recorded once it runs, its image would for a moment be on the
            disk with no lamp that needs it, and another start could remove it just before the
            sandbox starts from it.
        """
        given: 'a podman that takes 3 seconds to build an image'
            host.machine { it.imageBuildTakes(Duration.ofSeconds(3)) }

        when: 'a lamp is started, and its image is still being built'
            var engine = host.oillamp
            var start = Thread.start { engine.run('at', north.toString()) }
            waitUntil { Files.exists(recordFile()) }

        then: 'the record already names the lamp, although there is no image yet'
            Files.readString(recordFile()).contains(north.toString())
            host.images.isEmpty()

        cleanup:
            start?.join(20_000)
    }

    def 'Removing the only lamp keeps its image, so that the next lamp starts without a build'() {
        reportInfo """
            People delete a lamp and make a new one to start afresh. If deleting the last lamp
            also deleted the image, the new lamp would take as long as the very first one. So
            `oillamp remove` deletes no image. It says that no lamp uses the image any more, and
            gives the command that removes it now, for a user who is done with oillamp and wants
            the disk space back.
        """
        given: 'a lamp that has run'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var image = host.images.first()

        when: '`oillamp remove --yes` deletes it'
            var removal = host.oillamp.run('remove', north.toString(), '--yes')

        then: 'its image is kept, and the user learns how to remove it'
            removal.status() == LampExitStatus.SUCCESS
            host.images == [image] as Set
            removal.console().contains("podman rmi $image")

        when: 'a new lamp is started'
            var start = host.oillamp.run('at', south.toString())

        then: 'it uses that image, and builds none'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')
            host.images == [image] as Set
    }

    def 'The newest image stays even when no lamp uses it'() {
        reportInfo """
            A new lamp most likely has the settings of the lamp made last, and so its image. If
            that image went as soon as another lamp is started, the new lamp would have to wait
            for a build. So the newest image stays, and only the older ones are cleaned up.
        """
        given: 'three lamps, started on three days, each with an image of its own'
            var made = [:]
            [['northabc', 'jq'], ['southabc', 'curl'], ['westabcd', 'git']].eachWithIndex { lamp, day ->
                var (id, tool) = lamp
                var before = host.images
                host.machine { it.generatedAgentId(id).clockAt(Instant.parse("2026-10-0${day + 1}T09:00:00Z")) }
                host.givenConfig(host.lampPath(id), """schema_version = 1\n[image]\nextra_apt_packages = ["$tool"]\n""")
                assert host.oillamp.run('at', host.lampPath(id).toString(), '--init').status() == LampExitStatus.SUCCESS
                made[id] = (host.images - before).first()
            }

        and: 'the second and the third are removed'
            assert host.oillamp.run('remove', host.lampPath('southabc').toString(),
                    host.lampPath('westabcd').toString(), '--yes').status() == LampExitStatus.SUCCESS

        when: 'the first is started again'
            var start = host.oillamp.run('at', host.lampPath('northabc').toString())

        then: 'its own image and the newest are left, and the one between them is removed'
            start.status() == LampExitStatus.SUCCESS
            host.images == [made['northabc'], made['westabcd']] as Set
    }

    def 'After `oillamp remove`, the image of the lamp is removed at the next start of another lamp, #how'() {
        reportInfo """
            `oillamp remove` is how a user says that a lamp is to go, and so its image may go too.
            Many try `rm -rf` first. That deletes the lamp's identity and then fails, because
            some files belong to the sandbox's own users. `oillamp remove` finishes the job, and
            must take the lamp out of the record even though its id can no longer be read.
        """
        given: 'the lamp "north" has run, and a day later "south", which has another image'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS

        when: '"north" is removed'
            if (how.contains('half')) Files.delete(north.resolve('.oillamp/lamp.json'))
            var removal = host.oillamp.run('remove', north.toString(), '--yes')

        then: 'its image is still there'
            removal.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)

        when: '"south" is started again'
            var start = host.oillamp.run('at', south.toString())

        then: 'the image of "north" is removed, and that of "south" stays'
            start.status() == LampExitStatus.SUCCESS
            host.images.size() == 1
            !host.images.contains(imageOfNorth)
            start.console().contains("removing $imageOfNorth: no lamp uses it any more")

        where:
            how << ['when the lamp was whole', 'when it was already half deleted by hand']
    }

    def 'A lamp that was moved keeps its image, and is recorded in its new place when it starts there'() {
        reportInfo """
            A lamp is a directory, and a user may rename or move it like any other. oillamp learns
            of that only when the lamp is started in its new place. Until then its image must
            stay, even though the recorded directory is gone, or another lamp is in it by now.
            Once the lamp has started in the new place, it is one lamp again: it does not keep
            an image twice.
        """
        given: 'the lamp "north" has run'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        and: 'the user has moved it'
            var moved = host.lampPath('moved')
            Files.move(north, moved)

        when: 'another lamp is started twice, with another image, #where'
            var other = where.contains('old place') ? north : south
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(other, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', other.toString(), '--init').status() == LampExitStatus.SUCCESS
            assert host.oillamp.run('at', other.toString()).status() == LampExitStatus.SUCCESS

        then: 'the image of the moved lamp is still there'
            host.images.size() == 2
            host.images.contains(imageOfNorth)

        when: 'the moved lamp is started'
            var start = host.oillamp.run('at', moved.toString())

        then: 'it runs, and nothing had to be built'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')

        and: 'the record names it in its new place, and no longer in the old one'
            lampsRecordedFor(imageOfNorth) == [moved.toString()]

        when: 'it gets the package `jq` too, and is started'
            installJq(moved)
            var next = host.oillamp.run('at', moved.toString())

        then: 'nothing keeps its old image any more'
            next.status() == LampExitStatus.SUCCESS
            !host.images.contains(imageOfNorth)

        where:
            where << ['somewhere else', 'in the old place of the moved lamp']
    }

    def 'A copy of a lamp does not take the image from the original'() {
        reportInfo """
            A copied lamp directory has the same id as the original. When the copy moves on to
            another image, oillamp must not take it for the original in a new place: the original
            is still where it was, and needs the old image.
        """
        given: 'a lamp that has run, and a copy of it'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var image = host.images.first()
            var copy = host.lampPath('copy')
            assert new ProcessBuilder('cp', '-r', north.toString(), copy.toString()).start().waitFor() == 0

        when: 'the copy gets the package `jq`, and is started'
            installJq(copy)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var start = host.oillamp.run('at', copy.toString())

        then: 'it has a new image, and the original keeps the old one'
            start.status() == LampExitStatus.SUCCESS
            host.images.size() == 2
            lampsRecordedFor(image) == [north.toString()]

        when: 'the copy is removed, and the original is started'
            assert host.oillamp.run('remove', copy.toString(), '--yes').status() == LampExitStatus.SUCCESS
            var original = host.oillamp.run('at', north.toString())

        then: 'nothing had to be built'
            original.status() == LampExitStatus.SUCCESS
            !original.stepKinds().contains('BuildImage')
    }

    def 'A renamed lamp keeps its image when #what'() {
        reportInfo """
            A user may copy a lamp as a backup, and then rename the original. The backup and the
            original have the same lamp id, because the id is in a file that was copied along. And
            the original is no longer in the directory the record names. So when the user then
            starts or removes the backup, it looks as if the backup were the original in a new
            place.

            oillamp must not fall for that: the original still exists under its new name and needs
            its image, although it has not been started there yet. oillamp tells a rename from
            a copy by the directory's identity in the file system, its device and inode number.
            A renamed directory keeps them, and a copy has others.
        """
        given: 'the lamp "north" has run'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        and: 'the user copies "north" to "backup", and renames "north" to "renamed"'
            var backup = host.lampPath('backup')
            var renamed = host.lampPath('renamed')
            assert new ProcessBuilder('cp', '-a', north.toString(), backup.toString()).start().waitFor() == 0
            Files.move(north, renamed)

        when: 'the user #what'
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            if (what.contains('removed'))
                assert host.oillamp.run('remove', backup.toString(), '--yes').status() == LampExitStatus.SUCCESS
            else {
                installJq(backup)
                assert host.oillamp.run('at', backup.toString()).status() == LampExitStatus.SUCCESS
            }

        and: 'the lamp "south" is started with a newer image of its own, which removes images no lamp needs'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-03T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["curl"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS

        then: 'the image of "north" is still there'
            host.images.contains(imageOfNorth)

        when: 'the user starts the original under its new name'
            var start = host.oillamp.run('at', renamed.toString())

        then: 'it runs, and no image had to be built'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')

        where:
            what << ['its backup copy is started with another image', 'its backup copy is removed']
    }

    def 'The old image of a moved lamp is removed once the lamp uses another one, also when #what'() {
        reportInfo """
            A lamp that was started in a new place is recorded there, and its entry for the old
            place goes. Otherwise the old entry would keep the image forever, since no lamp
            will ever start in the old place again.

            That must not depend on what is left around the old place. If the lamp was the only
            one in its folder, the folder is empty after the move. If the user renamed the whole
            folder, it does not exist any more. Both look like a disk that is not attached,
            but the lamp has just been started, so oillamp knows where it is.
        """
        given: 'the lamp "north" is the only one in the folder "projects", and has run'
            var projects = Files.createDirectories(host.home.resolve('projects'))
            assert host.oillamp.run('at', projects.resolve('north').toString()).status() == LampExitStatus.SUCCESS
            var firstImage = host.images.first()

        and: 'the user moves it, so that #what'
            var archive = host.home.resolve('archive')
            if (what.contains('empty')) {
                Files.createDirectories(archive)
                Files.move(projects.resolve('north'), archive.resolve('north'))
            } else Files.move(projects, archive)
            var moved = archive.resolve('north')

        when: 'the lamp is started in its new place'
            assert host.oillamp.run('at', moved.toString()).status() == LampExitStatus.SUCCESS

        then: 'the record names only the new place'
            lampsRecordedFor(firstImage) == [moved.toString()]

        when: 'the lamp gets the package `jq`, and is started from the new image that needs'
            installJq(moved)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var start = host.oillamp.run('at', moved.toString())

        then: 'the first image is removed'
            start.status() == LampExitStatus.SUCCESS
            !host.images.contains(firstImage)

        where:
            what << ['its old folder is left empty', 'its old folder no longer exists']
    }

    def 'Removing a damaged lamp does not take the image from the lamp that was in its directory before'() {
        reportInfo """
            `oillamp remove` also removes a lamp whose `lamp.json` is lost, and with it the lamp's
            id. All that is left to find such a lamp in the record is its directory. But the
            record may name an earlier lamp for the same path: one the user has moved
            away since, and not started in its new place yet. That lamp still needs its image.
        """
        given: 'the lamp "north" has run, and the user has moved it to "moved"'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()
            var moved = host.lampPath('moved')
            Files.move(north, moved)

        and: 'a second lamp, with another image, has run in the old directory of "north", and lost its `lamp.json`'
            host.machine { it.generatedAgentId('otherabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(north, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', north.toString(), '--init').status() == LampExitStatus.SUCCESS
            Files.delete(north.resolve('.oillamp/lamp.json'))

        when: 'the user removes the damaged lamp'
            var removal = host.oillamp.run('remove', north.toString(), '--yes')

        then: 'the record still names the moved lamp for its image'
            removal.status() == LampExitStatus.SUCCESS
            lampsRecordedFor(imageOfNorth) == [north.toString()]

        when: 'the lamp "south" is started with an image of its own, and then the moved lamp'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-03T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["curl"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS
            var start = host.oillamp.run('at', moved.toString())

        then: 'the moved lamp runs, and no image had to be built'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')
    }

    def '`oillamp remove` does not suggest removing an image that another lamp uses'() {
        reportInfo """
            When `oillamp remove` deletes the last lamp of an image, it prints the `podman rmi`
            command that removes the image. While another lamp shares the image, following
            that advice would cost the other lamp a build, so the command must not appear.
        """
        given: 'the lamps "north" and "south" have run from the same image'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            host.machine { it.generatedAgentId('southabc') }
            assert host.oillamp.run('at', south.toString()).status() == LampExitStatus.SUCCESS
            assert host.images.size() == 1

        when: '"north" is removed'
            var first = host.oillamp.run('remove', north.toString(), '--yes')

        then: 'oillamp prints no `podman rmi` command, since "south" still uses the image'
            first.status() == LampExitStatus.SUCCESS
            !first.console().contains('podman rmi')

        when: '"south" is removed as well'
            var last = host.oillamp.run('remove', south.toString(), '--yes')

        then: 'oillamp prints the command for the image, which no lamp uses now'
            last.status() == LampExitStatus.SUCCESS
            last.console().contains("podman rmi ${host.images.first()}")
    }

    def 'After a lamp was deleted by hand, oillamp keeps its image and tells the user how to remove it, also when #what'() {
        reportInfo """
            If a lamp's directory is gone, the lamp was deleted by hand, or moved, or it is on a
            disk that is not attached. oillamp cannot tell which, and does not guess, because in
            the last two cases the lamp still needs its image. So it keeps the image, and says so
            with `OIL-IMAGE-006`: which image, where the lamp was, and what to do in each case.
            As with other old images, it says so only after building one.
        """
        given: 'the lamp "north" in the folder "projects" has run'
            var projects = Files.createDirectories(host.home.resolve('projects'))
            var north = projects.resolve('north')
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        and: 'the user has deleted it by hand, and #what'
            if (what.contains('other files')) Files.createFile(projects.resolve('notes.txt'))
            assert (what.contains('folder is deleted') ? projects : north).toFile().deleteDir()

        when: 'the lamp "south" is started, which builds another image'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            var build = host.oillamp.run('at', south.toString(), '--init')

        then: 'the image is still there, and the user learns about it'
            build.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)
            build.reported('OIL-IMAGE-006')
            build.console().contains(north.toString())
            build.console().contains("podman rmi $imageOfNorth")
            build.console().contains('disk')

        when: '"south" is started again, and builds nothing'
            var next = host.oillamp.run('at', south.toString())

        then: 'the image is kept, and nothing is said about it'
            next.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)
            !next.reported('OIL-IMAGE-006')

        when: 'the user removes the image, and updates "south", which builds an image'
            host.machine { it.podmanNoLongerHasImage(imageOfNorth) }
            var update = host.oillamp.run('update', south.toString())

        then: 'there is nothing left to say'
            update.status() == LampExitStatus.SUCCESS
            !update.reported('OIL-IMAGE-006')

        where:
            what << ['its folder has other files in it', 'its folder is left empty', 'its folder is deleted too']
    }

    def 'After `rm -rf` deleted a lamp only in part, oillamp points to `oillamp remove`, which frees the image'() {
        reportInfo """
            `rm -rf` cannot delete a lamp completely: some files under `.oillamp` belong to the
            sandbox's own users. It deletes everything else, `lamp.json` included, so the lamp
            is lost, but its directory is still there. A user who leaves it at that would keep
            the lamp's image without knowing.

            So `OIL-IMAGE-006` names such a directory too, with the command that finishes the job:
            `oillamp remove`. The suggested command has no `--yes`, so it first lists what it would
            delete, in case the lamp was damaged rather than deleted. Once the rest of the lamp is
            removed, oillamp removes the image by itself.
        """
        given: 'the lamp "north" has run'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        and: '`rm -rf` has deleted all of it except the directory `.oillamp`, which has lost its `lamp.json`'
            north.toFile().listFiles().findAll { it.name != '.oillamp' }.each {
                assert it.directory ? it.deleteDir() : it.delete()
            }
            Files.delete(north.resolve('.oillamp/lamp.json'))

        when: 'the lamp "south" is started, which builds another image'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            var build = host.oillamp.run('at', south.toString(), '--init')

        then: 'the image of "north" is still there, and `OIL-IMAGE-006` names the `oillamp remove` command'
            build.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)
            build.reported('OIL-IMAGE-006')
            build.console().contains("oillamp remove $north")
            !build.console().contains("oillamp remove $north --yes")

        when: 'the user runs that command, confirms it with `--yes`, and starts "south" again'
            assert host.oillamp.run('remove', north.toString(), '--yes').status() == LampExitStatus.SUCCESS
            var next = host.oillamp.run('at', south.toString())

        then: 'the image of "north" is removed'
            next.status() == LampExitStatus.SUCCESS
            !host.images.contains(imageOfNorth)
    }

    def 'The image of a lamp that oillamp cannot look for is kept, #why'() {
        reportInfo """
            Lamps may be on an external disk. While it is not attached, the lamp's directory is
            missing, and so is the directory it is in; or that one is empty, if it is where the
            disk gets attached. Or the directory is there, but the user may not enter it at the
            moment. In each case the lamp may come back, so its image stays.

            A disk that is not attached looks just like a lamp that was deleted. So oillamp reports
            `OIL-IMAGE-006`, which says that there is nothing to do if the lamp's disk is not
            attached. If the directory may not be entered, oillamp knows that something is
            there, and reports nothing.
        """
        given: 'the lamp "north" is on an external disk, and has run'
            var lamps = Files.createDirectories(tmp.resolve('media/disk/lamps'))
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', lamps.resolve('north').toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        and: 'the lamp is out of reach'
            if (why.contains('disk')) Files.move(lamps, tmp.resolve('detached'))
            if (why.contains('empty')) Files.createDirectory(lamps)
            if (why.contains('entered')) Files.setPosixFilePermissions(lamps, PosixFilePermissions.fromString('rw-------'))

        when: 'the lamp "south" is started, with another image'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            var start = host.oillamp.run('at', south.toString(), '--init')

        then: 'the image of "north" is still there'
            start.status() == LampExitStatus.SUCCESS
            host.images.size() == 2
            host.images.contains(imageOfNorth)

        and: '`OIL-IMAGE-006` appears only for a disk that is not attached, and says what to do then'
            start.reported('OIL-IMAGE-006') == why.contains('disk')
            start.console().contains('if their disk is not attached') == why.contains('disk')

        cleanup:
            if (Files.exists(lamps)) Files.setPosixFilePermissions(lamps, PosixFilePermissions.fromString('rwx------'))

        where:
            why << ['because its disk is not attached', 'because its disk is not attached, which leaves an empty directory',
                    'because its directory may not be entered']
    }

    def 'A lamp keeps its image however long it is not used'() {
        reportInfo """
            A lamp and its image belong together, like an application and its files. Someone who
            comes back to a lamp after months expects it to start as it always did, also without
            a network. So time alone never removes an image, whatever other lamps do meanwhile.
        """
        given: 'the lamp "north" ran in October 2026'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var imageOfNorth = host.images.first()

        when: 'three years later the lamp "south" is started, with another image, and then updated'
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2029-10-01T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS
            var update = host.oillamp.run('update', south.toString())

        then: 'the image of "north" is still there'
            update.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)

        when: '"north" is started again'
            var comeback = host.oillamp.run('at', north.toString())

        then: 'it runs, and nothing had to be built'
            comeback.status() == LampExitStatus.SUCCESS
            !comeback.stepKinds().contains('BuildImage')
    }

    def 'An image that a container uses is not removed, even if the record names no lamp for it'() {
        reportInfo """
            An oillamp from before the record, such as one inside another application, starts
            lamps without recording them. So an image may be in use although the record names no
            lamp for it. oillamp never forces podman, so podman refuses to remove such an image.
            That is as it should be, so oillamp does not report it as a problem, and tries again
            at a later start.
        """
        given: 'a session for "north" is running'
            host.machine { it.generatedAgentId('northabc').windowsStayOpenFor(Duration.ofSeconds(60)) }
            var engine = host.oillamp
            var session = Thread.start { engine.run('at', north.toString()) }
            waitUntil { host.oillamp.run('status', north.toString()).status() == LampExitStatus.SUCCESS }
            var imageOfNorth = host.images.first()

        and: 'the record lists its image, but not the lamp'
            waitUntil { !lampsRecordedFor(imageOfNorth).isEmpty() }
            var record = new JsonSlurper().parse(recordFile())
            record.images[0].lamps = []
            Files.writeString(recordFile(), JsonOutput.toJson(record))

        when: 'the lamp "south" is started, with another image'
            host.machine { it.windowsStayOpenFor(Duration.ofMillis(250)) }
            host.machine { it.generatedAgentId('southabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            var start = host.oillamp.run('at', south.toString(), '--init')

        then: 'the image of "north" is still there, and the user is told why, without a warning'
            start.status() == LampExitStatus.SUCCESS
            host.images.contains(imageOfNorth)
            !start.reported('OIL-IMAGE-005')
            start.console().contains("a container still uses $imageOfNorth, so it stays for now")

        cleanup:
            host.oillamp.run('stop', north.toString())
            session?.join(20_000)
    }

    def 'An image that is not in the record is never removed; each build of a new image names it, with the command that removes it'() {
        reportInfo """
            An oillamp from before the record leaves images that nobody has recorded. Lamps that
            have not been started since may still use them, and oillamp cannot know which. So it
            leaves them to the user, and says so with `OIL-IMAGE-003`: which images these are,
            and how to remove them. It says it only after building an image, when the disk has just
            become fuller. At every start, the warning would soon be ignored.
        """
        given: 'an image that an earlier oillamp built, and the lamp "south", which has run'
            host.machine { it.podmanHasImage(OLD_IMAGE, Instant.parse('2026-08-01T09:00:00Z')).generatedAgentId('southabc') }
            host.givenConfig(south, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', south.toString(), '--init').status() == LampExitStatus.SUCCESS
            var imageOfSouth = (host.images - OLD_IMAGE).first()

        when: 'the lamp "north" is started, which builds another image'
            host.machine { it.generatedAgentId('northabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var first = host.oillamp.run('at', north.toString())

        then: 'the old image is still there, and `OIL-IMAGE-003` says how to remove it'
            first.status() == LampExitStatus.SUCCESS
            host.images.contains(OLD_IMAGE)
            first.reported('OIL-IMAGE-003')
            first.console().contains("podman rmi $OLD_IMAGE")

        when: '"south" is removed, and "north" is started again, from the image that is there now'
            assert host.oillamp.run('remove', south.toString(), '--yes').status() == LampExitStatus.SUCCESS
            var second = host.oillamp.run('at', north.toString())

        then: 'the image of "south" is cleaned up, but the old one is left, and nothing is said about it'
            second.status() == LampExitStatus.SUCCESS
            !host.images.contains(imageOfSouth)
            host.images.contains(OLD_IMAGE)
            !second.reported('OIL-IMAGE-003')

        when: 'the user removes the old image, and updates the lamp, which builds an image'
            host.machine { it.podmanNoLongerHasImage(OLD_IMAGE) }
            var update = host.oillamp.run('update', north.toString())

        then: 'there is nothing left to warn about'
            update.status() == LampExitStatus.SUCCESS
            !update.reported('OIL-IMAGE-003')
    }

    def 'An image that was there before oillamp recorded its lamps is not removed, since unknown lamps may use it'() {
        reportInfo """
            The record can be younger than the images. After an upgrade from an oillamp that kept
            no record, there is none yet. And when the record is damaged, `OIL-IMAGE-004` advises
            to delete it, and oillamp starts a new one.

            Then only the lamps started since are in the new record. If such a lamp uses an image
            that was already there, other lamps may use that image too, without oillamp knowing. So
            when the recorded lamps have all moved on, oillamp does not remove the image. It leaves
            the decision to the user, and names the image in `OIL-IMAGE-003` after a build.
        """
        given: 'the lamps "north" and "south" have run from the same image'
            host.machine { it.generatedAgentId('northabc') }
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            host.machine { it.generatedAgentId('southabc') }
            assert host.oillamp.run('at', south.toString()).status() == LampExitStatus.SUCCESS
            assert host.images.size() == 1
            var shared = host.images.first()

        and: 'the record is deleted, and only "north" has been started since'
            Files.delete(recordFile())
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            assert lampsRecordedFor(shared) == [north.toString()]

        when: '"north" gets the package `jq`, and is started, which builds another image'
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var build = host.oillamp.run('at', north.toString())

        then: 'the shared image is still there, and `OIL-IMAGE-003` says how to remove it'
            build.status() == LampExitStatus.SUCCESS
            host.images.contains(shared)
            build.reported('OIL-IMAGE-003')
            build.console().contains("podman rmi $shared")

        when: '"south" is started, for the first time since the record was deleted'
            var start = host.oillamp.run('at', south.toString())

        then: 'it runs, and no image had to be built'
            start.status() == LampExitStatus.SUCCESS
            !start.stepKinds().contains('BuildImage')
    }

    def 'An image an earlier oillamp left is removed automatically again once the user removed it and a lamp built it anew'() {
        reportInfo """
            oillamp does not remove an image that was there before its record, because unknown lamps
            may use it. Once the user has removed the image, that no longer holds. If a
            lamp then builds the image again, it is an image like any other: oillamp built it,
            and removes it when its lamps have moved on.
        """
        given: 'the lamp "north" has run, and has been started again after the record was deleted'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var image = host.images.first()
            Files.delete(recordFile())
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS

        and: 'the user has removed the image from podman, and the next start of "north" has built it again'
            host.machine { it.podmanNoLongerHasImage(image) }
            assert host.oillamp.run('at', north.toString()).stepKinds().contains('BuildImage')
            assert host.images == [image] as Set

        when: '"north" gets the package `jq`, and is started from the new image that needs'
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var start = host.oillamp.run('at', north.toString())

        then: 'the image from before is removed'
            start.status() == LampExitStatus.SUCCESS
            !host.images.contains(image)
    }

    def 'The image of an update from before the record is removed by the next update'() {
        reportInfo """
            `oillamp update` gives a lamp an image that no other lamp uses, because the lamp's id
            is part of what the image is built from. So for this image, oillamp needs no record to
            know that it can go once the lamp is updated again. An oillamp from before the record
            removed it too, and a user who upgrades should not be worse off.
        """
        given: 'a lamp that was updated by an oillamp that kept no record'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            assert host.oillamp.run('update', north.toString()).status() == LampExitStatus.SUCCESS
            var replaced = host.images.first()
            Files.delete(recordFile())

        when: 'the lamp is updated again'
            host.machine { it.clockAt(Instant.parse('2026-10-03T09:00:00Z')) }
            var update = host.oillamp.run('update', north.toString())

        then: 'the image of the update before is removed'
            update.status() == LampExitStatus.SUCCESS
            host.images.size() == 1
            !host.images.contains(replaced)
    }

    def 'A record that cannot be read stops no lamp, but no image is removed until it is repaired'() {
        reportInfo """
            The record is only there to save disk space, so trouble with it must never keep a
            sandbox from starting. But without it oillamp cannot tell which images are needed. It
            then removes none, and says so once, with `OIL-IMAGE-004`. It also leaves the file as it
            is: a newer oillamp may have written it, in a form this one does not know. If the user
            deletes the file, oillamp starts a new record.
        """
        given: 'a lamp that has run'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var firstImage = host.images.first()

        and: 'a record that this oillamp cannot read: #content'
            Files.writeString(recordFile(), content)

        when: 'the lamp gets the package `jq`, and is started'
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            var start = host.oillamp.run('at', north.toString())

        then: 'it starts, with one warning, which names the file'
            start.status() == LampExitStatus.SUCCESS
            start.console().count('OIL-IMAGE-004') == 1
            start.console().contains(recordFile().toString())

        and: 'no image was removed, and the file is unchanged'
            host.images.size() == 2
            host.images.contains(firstImage)
            Files.readString(recordFile()) == content

        when: 'the user deletes the file, and starts the lamp again'
            Files.delete(recordFile())
            var next = host.oillamp.run('at', north.toString())

        then: 'there is a new record, and no warning'
            next.status() == LampExitStatus.SUCCESS
            !next.reported('OIL-IMAGE-004')
            Files.exists(recordFile())

        where:
            content << ['{ "images": [ half a file', '{ "schemaVersion": 2, "images": [] }\n', '',
                        """{ "schemaVersion": 1, "images": [ { "image": "$OLD_IMAGE", "lamps": [] },
                                                              { "image": "$OLD_IMAGE", "lamps": [] } ] }""".toString()]
    }

    def 'While the record cannot be written, no image is removed'() {
        reportInfo """
            The disk may be full, or the directory of the record may not be writable. If oillamp
            removed images then, the record would go on listing them. So it first records what the
            lamp uses now, and removes images only if that worked. The lamp runs either way.
        """
        given: 'the lamp "south" has run and was removed, so no lamp needs its image'
            host.machine { it.generatedAgentId('southabc') }
            assert host.oillamp.run('at', south.toString()).status() == LampExitStatus.SUCCESS
            var unneeded = host.images.first()

        and: 'the lamp "north" has run from a newer image'
            host.machine { it.generatedAgentId('northabc').clockAt(Instant.parse('2026-10-02T09:00:00Z')) }
            host.givenConfig(north, 'schema_version = 1\n[image]\nextra_apt_packages = ["jq"]\n')
            assert host.oillamp.run('at', north.toString(), '--init').status() == LampExitStatus.SUCCESS
            assert host.oillamp.run('remove', south.toString(), '--yes').status() == LampExitStatus.SUCCESS

        and: 'the directory of the record is read-only'
            Files.setPosixFilePermissions(recordFile().parent, PosixFilePermissions.fromString('r-x------'))

        when: '"north" is started again'
            var start = host.oillamp.run('at', north.toString())

        then: 'it runs, `OIL-IMAGE-004` is reported once, and the unneeded image is still there'
            start.status() == LampExitStatus.SUCCESS
            start.console().count('OIL-IMAGE-004') == 1
            host.images.contains(unneeded)

        cleanup:
            Files.setPosixFilePermissions(recordFile().parent, PosixFilePermissions.fromString('rwx------'))
    }

    def 'A session can be used while oillamp is still removing old images'() {
        reportInfo """
            Removing an image of several gigabytes can take a while, and so can waiting for another
            oillamp process that is removing one. The lamp runs by then, and the user wants to
            work with it. So oillamp removes images in the background, and does not make the
            session wait. Until the session answers, `oillamp status` would say that the lamp
            is not running, and `oillamp stop` would take its sandbox for the remains of a crash.
        """
        given: 'a lamp that has run, and then got the package `jq`, so its first image is no longer needed'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var unneeded = host.images.first()
            installJq(north)

        and: 'a podman that takes 8 seconds to remove an image'
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z'))
                              .imageRemovalTakes(Duration.ofSeconds(8))
                              .windowsStayOpenFor(Duration.ofSeconds(60)) }

        when: 'the lamp is started, and `oillamp status` finds its session'
            var engine = host.oillamp
            LampExitStatus ended = null
            var session = Thread.start { ended = engine.run('at', north.toString()).status() }
            waitUntil { host.oillamp.run('status', north.toString()).status() == LampExitStatus.SUCCESS }

        then: 'podman has not finished removing the first image'
            host.images.contains(unneeded)

        when: 'podman has removed the image, and the user stops the session'
            waitUntil { !host.images.contains(unneeded) }
            var stop = host.oillamp.run('stop', north.toString())
            session.join(20_000)

        then: 'the session was still running until then, and ends normally'
            stop.console().contains('the session is shutting down')
            ended == LampExitStatus.SUCCESS

        cleanup:
            host.oillamp.run('stop', north.toString())
            session?.join(20_000)
    }

    def 'Removing several lamps while the record cannot be read gives one warning, not one for each lamp'() {
        reportInfo """
            `oillamp remove` takes several lamps at once. A record that cannot be read is one
            problem, however many lamps are removed, and it keeps none of them from being removed.
        """
        given: 'two lamps, and a damaged record'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            assert host.oillamp.run('at', south.toString()).status() == LampExitStatus.SUCCESS
            Files.writeString(recordFile(), 'damaged')

        when: 'both are removed with one command'
            var removal = host.oillamp.run('remove', north.toString(), south.toString(), '--yes')

        then: 'both are gone, and the damaged record is reported once'
            removal.status() == LampExitStatus.SUCCESS
            !Files.exists(north)
            !Files.exists(south)
            removal.console().count('OIL-IMAGE-004') == 1
    }

    def 'When podman fails to remove an image, oillamp warns, and tries again at the next start'() {
        reportInfo """
            Removing an image can fail for reasons that have nothing to do with the lamp, such as
            a fault in podman's storage. The session has started by then, and must go on. The user
            sees podman's own message. The image stays in the record, so the next start tries again.
        """
        given: 'a lamp that has run, and then got the package `jq`, so its first image is no longer needed'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var unneeded = host.images.first()
            installJq(north)

        when: 'it is started, and podman cannot remove images'
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z'))
                              .commandFailing('podman image rm', 125, 'Error: layer is locked') }
            var start = host.oillamp.run('at', north.toString())

        then: 'the session runs all the same, and the user sees what podman said'
            start.status() == LampExitStatus.SUCCESS
            start.reported('OIL-IMAGE-005')
            start.console().contains('layer is locked')
            host.images.contains(unneeded)

        when: 'it is started again, and podman works'
            host.machine { it.answeringNormally('podman image rm') }
            var next = host.oillamp.run('at', north.toString())

        then: 'the image is removed'
            next.status() == LampExitStatus.SUCCESS
            !host.images.contains(unneeded)
    }

    def 'The record says what it is for, and names each image with the lamps that use it'() {
        reportInfo """
            A user who finds the file should understand it without looking anything up. So it
            starts with a sentence about itself. For each image it lists the lamps by their
            directory and their id.

            The file is in the user's state directory: `~/.local/state`, or where
            `XDG_STATE_HOME` points. Only the user can read it, since it tells where their lamps
            are.
        """
        given: 'the user keeps state in a directory of their own'
            var state = tmp.resolve('my-state')
            host.machine { it.generatedAgentId('northabc').environmentVariable('XDG_STATE_HOME', state.toString()) }

        when: 'a lamp is started'
            var start = host.oillamp.run('at', north.toString())

        then: 'the record is there, readable by its owner only'
            start.status() == LampExitStatus.SUCCESS
            var file = state.resolve('oillamp/which-lamps-use-which-sandbox-images.json')
            Files.getPosixFilePermissions(file)*.toString() as Set == ['OWNER_READ', 'OWNER_WRITE'] as Set

        and: 'it explains itself, and names the image and the lamp'
            var record = new JsonSlurper().parse(file)
            record.about.contains('oillamp')
            record.images*.image == [host.images.first()]
            record.images[0].lamps*.directory == [north.toString()]
            record.images[0].lamps*.agentId == ['northabc']
    }

    def '`--dry-run` neither records nor removes anything'() {
        reportInfo """
            `--dry-run` shows what a command would do, and changes nothing. That includes the
            record: a lamp that was only looked at does not use an image.
        """
        given: 'a lamp that has run, and then got the package `jq`'
            assert host.oillamp.run('at', north.toString()).status() == LampExitStatus.SUCCESS
            var images = host.images
            var record = Files.readString(recordFile())
            installJq(north)
            host.machine { it.clockAt(Instant.parse('2026-10-02T09:00:00Z')) }

        when: 'a start, an update and a removal are each tried with `--dry-run`'
            var tried = [host.oillamp.run('at', north.toString(), '--dry-run'),
                         host.oillamp.run('update', north.toString(), '--dry-run'),
                         host.oillamp.run('remove', north.toString(), '--dry-run')]

        then: 'the images and the record are as they were'
            tried*.status().every { it == LampExitStatus.SUCCESS }
            host.images == images
            Files.readString(recordFile()) == record
    }

    def 'A start waits while another oillamp process is changing the record'() {
        reportInfo """
            All lamps of a user share one record. Each change reads the file, changes it and writes
            it back. If two processes did so at the same moment, one could overwrite what the other
            wrote, and the forgotten lamp could lose its image. So a process locks
            `which-lamps-use-which-sandbox-images.lock`, beside the record, while it changes the
            record or removes images, and others wait.
        """
        given: 'another process has locked the record'
            Files.createDirectories(recordFile().parent)
            var channel = FileChannel.open(recordFile().resolveSibling('which-lamps-use-which-sandbox-images.lock'),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            var lock = channel.lock()

        when: 'a lamp is started, and has had 3 seconds'
            var engine = host.oillamp
            LampExitStatus status = null
            var start = Thread.start { status = engine.run('at', north.toString()).status() }
            Thread.sleep(3_000)

        then: 'it has not touched the record'
            start.alive
            !Files.exists(recordFile())

        when: 'the other process is done'
            lock.release()
            channel.close()
            start.join(30_000)

        then: 'the lamp runs, and is recorded'
            status == LampExitStatus.SUCCESS
            Files.readString(recordFile()).contains(north.toString())

        cleanup:
            channel?.close()
            start?.join(30_000)
    }

    def 'Lamps started at the same moment are all recorded'() {
        reportInfo """
            An application may start several lamps at once, even the first ones on this machine,
            when neither the directory of the lamps nor that of the record is there yet. The
            starts then make the same directories and change the same record. None of them may
            fail over that, and none may be missing from the record.
        """
        given: 'six lamps, each with an engine of its own'
            var ids = ['lampaaaa', 'lampbbbb', 'lampcccc', 'lampdddd', 'lampeeee', 'lampffff']
            var engines = ids.collectEntries { id ->
                host.machine { it.generatedAgentId(id) }
                [host.lampPath(id), host.oillamp]
            }

        when: 'all are started at once'
            var results = new java.util.concurrent.ConcurrentHashMap<Path, Object>()
            engines.collect { lamp, engine ->
                Thread.start { results[lamp] = engine.run('at', lamp.toString()) }
            }.each { it.join() }

        then: 'every one of them ran without a warning about the record, and is in it'
            results.size() == 6
            results.values().every { it.status() == LampExitStatus.SUCCESS && !it.reported('OIL-IMAGE-004') }
            var record = new JsonSlurper().parse(recordFile())
            record.images*.lamps.flatten()*.directory as Set == engines.keySet()*.toString() as Set
    }

    private static void installJq(Path lamp) {
        var config = lamp.resolve('oillamp.toml')
        Files.writeString(config, Files.readString(config).replace('# extra_apt_packages = []', 'extra_apt_packages = ["jq"]'))
    }

    private List<String> lampsRecordedFor(String image) {
        new JsonSlurper().parse(recordFile()).images.find { it.image == image }.lamps*.directory
    }

    private Path recordFile() { host.home.resolve('.local/state/oillamp/which-lamps-use-which-sandbox-images.json') }

    private static void waitUntil(Closure<Boolean> condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        while (!condition()) {
            assert System.nanoTime() < deadline : 'it did not happen within 30 seconds'
            Thread.sleep(50)
        }
    }
}
