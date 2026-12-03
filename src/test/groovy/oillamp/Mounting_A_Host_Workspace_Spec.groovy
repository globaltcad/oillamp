package oillamp

import dev.lamp.Lamp
import dev.lamp.LampEvent
import dev.lamp.LampExitStatus
import dev.oillamp.Machine
import dev.oillamp.OilLamp
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime

@Title('Mounting a host workspace')
@Subject(OilLamp)
class Mounting_A_Host_Workspace_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Path lamp
    Path setting

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').environmentVariable('PWD', tmp.toString()) }
        lamp = host.lampPath()
        setting = lamp.resolve('.oillamp/workspace-source')
    }

    def 'Plain `oillamp at` reuses the host workspace saved on the first start'() {
        reportInfo """
            The user points a new lamp at existing work with `--mount-workspace-to`. Oillamp
            resolves the relative path from the caller's working directory and saves the absolute
            path for that lamp. The tests run against simulated Podman: they check the bind mount
            in each `podman run` command, rather than reading files from inside a container.
        """
        given: 'a new lamp and a host directory named `shared work` containing `project.txt`'
            var source = Files.createDirectory(tmp.resolve('shared work'))
            var file = Files.writeString(source.resolve('project.txt'), 'existing work')
            var permissions = Files.getPosixFilePermissions(source)

        when: 'the user runs `oillamp at` with `--mount-workspace-to "shared work"` and then runs plain `oillamp at`'
            var first = start('--mount-workspace-to', 'shared work')
            var later = start()

        then: 'both starts succeed with the same bind mount at `/home/agent/workspace`; the lamp saves the resolved source and creates a local mount point'
            first.status() == LampExitStatus.SUCCESS
            later.status() == LampExitStatus.SUCCESS
            mounts(first, source)
            mounts(later, source)
            Files.readString(setting) == source.toRealPath().toString()
            Files.isDirectory(localWorkspace())

        and: '`project.txt` keeps its contents and the host directory keeps its permission bits'
            Files.readString(file) == 'existing work'
            Files.getPosixFilePermissions(source) == permissions
    }

    def '`oillamp at` keeps the saved workspace setting when a source symlink resolves to the same directory'() {
        reportInfo """
            Oillamp compares resolved paths when the user supplies `--mount-workspace-to` again.
            The scenario records the modification time of `.oillamp/workspace-source` so that
            rewriting the same path would still be detected.
        """
        given: 'a lamp that has saved `project` as its host workspace and a symbolic link named `alias` to that directory'
            var source = Files.createDirectory(tmp.resolve('project'))
            var alias = Files.createSymbolicLink(tmp.resolve('alias'), source)
            assert start('--mount-workspace-to', source.toString()).succeeded()
            Files.setLastModifiedTime(setting, FileTime.fromMillis(1))
            var stamp = Files.getLastModifiedTime(setting)

        when: 'the user passes the symbolic link in `--mount-workspace-to=<path>`'
            var outcome = start("--mount-workspace-to=$alias".toString())

        then: '`oillamp at` succeeds, passes the resolved directory to Podman, and keeps the saved path and its modification time'
            outcome.status() == LampExitStatus.SUCCESS
            mounts(outcome, source)
            Files.readString(setting) == source.toRealPath().toString()
            Files.getLastModifiedTime(setting) == stamp
    }

    def '`oillamp at` can replace a saved host workspace even when the original host directory contains work'() {
        reportInfo """
            Switching between host directories changes which directory Oillamp shares. The user
            can preview the new bind mount with `--dry-run` while the old source stays saved.
        """
        given: 'a lamp with a saved host workspace containing `project.txt` and a second host directory'
            var original = Files.createDirectory(tmp.resolve('original'))
            var work = Files.writeString(original.resolve('project.txt'), 'original work')
            var replacement = Files.createDirectory(tmp.resolve('replacement'))
            assert start('--mount-workspace-to', original.toString()).succeeded()

        when: 'the user previews the replacement with `--dry-run`, confirms the original source is still saved, then starts with the replacement and again without the option'
            var preview = start('--mount-workspace-to', replacement.toString(), '--dry-run')
            assert Files.readString(setting) == original.toRealPath().toString()
            var switched = start('--mount-workspace-to', replacement.toString())
            var later = start()

        then: 'the preview and both starts show the replacement in their `podman run` command; the lamp saves the replacement and the original `project.txt` keeps its contents'
            preview.succeeded()
            mounts(preview, replacement)
            switched.succeeded()
            mounts(switched, replacement)
            mounts(later, replacement)
            Files.readString(setting) == replacement.toRealPath().toString()
            Files.readString(work) == 'original work'
    }

    def 'Plain `oillamp at` refuses a missing saved workspace, and an explicit replacement lets the lamp start'() {
        reportInfo """
            Renaming a shared host directory leaves the lamp with a saved path that no longer
            exists. Oillamp requires a usable workspace source and accepts a replacement without
            needing to resolve the old path.
        """
        given: 'a lamp whose saved host workspace has been renamed, and an existing replacement directory'
            var original = Files.createDirectory(tmp.resolve('old'))
            var replacement = Files.createDirectory(tmp.resolve('new'))
            assert start('--mount-workspace-to', original.toString()).succeeded()
            Files.move(original, tmp.resolve('renamed'))

        when: 'the user tries plain `oillamp at`, supplies the replacement with `--mount-workspace-to`, then tries plain `oillamp at` again'
            var missing = start()
            var switched = start('--mount-workspace-to', replacement.toString())
            var later = start()

        then: 'the first attempt reports `OIL-LAMP-014` without starting a container; the explicit start succeeds and saves the replacement, and the next plain start shows the same bind mount in `podman run`'
            missing.reported('OIL-LAMP-014')
            !missing.stepKinds().contains('RunContainer')
            switched.status() == LampExitStatus.SUCCESS
            mounts(switched, replacement)
            mounts(later, replacement)
            Files.readString(setting) == replacement.toRealPath().toString()
    }

    def 'A failed start with a replacement workspace keeps the last working source: #failedCommand'() {
        reportInfo """
            The replacement directory passes workspace validation. Oillamp saves its path only
            after the sandbox starts successfully, so a failed image build or a rejected bind
            mount leaves the last working source available for a plain retry.
        """
        given: 'a lamp that already started with the original host directory, and a valid replacement directory'
            var original = Files.createDirectory(tmp.resolve('original'))
            var replacement = Files.createDirectory(tmp.resolve('replacement'))
            assert start('--mount-workspace-to', original.toString()).succeeded()
            var workingHost = host.oillamp
            host.machine { it.commandFailing(failedCommand, 125, failureMessage) }

        when: 'the user passes the replacement to `--mount-workspace-to` and the selected Podman command fails'
            var failed = start('--mount-workspace-to', replacement.toString())

        then: 'startup reports the Podman failure and the original source is still saved'
            !failed.succeeded()
            failed.reported(problem)
            Files.readString(setting) == original.toRealPath().toString()

        when: 'the user runs plain `oillamp at` with Podman working again'
            var retried = workingHost.run('at', lamp.toString())

        then: 'the retry succeeds and passes the original workspace to Podman'
            retried.succeeded()
            mounts(retried, original)

        where:
            failedCommand  | failureMessage                   | problem
            'podman build' | 'Error: image build failed'      | 'OIL-IMAGE-001'
            'podman run'   | 'Error: bind mount was refused' | 'OIL-SANDBOX-001'
    }

    def 'Oillamp removes the sandbox if writing the workspace setting fails'() {
        reportInfo """
            The scenario makes the setting path a directory just after the sandbox passes its
            readiness checks. This prevents Oillamp from saving the source as a file and exercises
            startup cleanup after a container has already started.
        """
        given: 'a new lamp and a listener that blocks the setting file after `CheckEndpoints` succeeds'
            var source = Files.createDirectory(tmp.resolve('shared'))
            var oillamp = host.oillamp.observedBy { event ->
                if (event instanceof LampEvent.StepSucceeded && event.step().kind() == 'CheckEndpoints')
                    Files.createDirectory(setting)
            }

        when: 'the user runs `oillamp at` with `--mount-workspace-to`'
            var outcome = oillamp.run('at', lamp.toString(), '--mount-workspace-to', source.toString())

        then: 'Oillamp reports the failed write and removes the container before opening the session'
            !outcome.succeeded()
            outcome.errors().any { it.whatHappened().contains(setting.toString()) }
            outcome.stepKinds().last() == 'RemoveContainer'
            outcome.events().any { it instanceof LampEvent.StepSucceeded && it.step().kind() == 'RemoveContainer' }
            !outcome.events().any { it instanceof LampEvent.SessionOpened }
    }

    def 'Even a hidden `.gitkeep` blocks a switch from the local workspace to a host directory'() {
        reportInfo """
            A bind mount at `~/workspace` would hide anything still in the lamp's local workspace.
            Oillamp checks for hidden entries too, both when previewing the change and when starting
            the lamp. The user can retry after moving the remaining file out.
        """
        given: 'a local workspace containing only `.gitkeep` and a host directory to mount'
            var source = Files.createDirectory(tmp.resolve('shared'))
            assert start().succeeded()
            var local = localWorkspace()
            var keep = Files.writeString(local.resolve('.gitkeep'), 'keep me')

        when: 'the user previews and attempts the switch, confirms `.gitkeep` remains and no source was saved, then moves `.gitkeep` out and retries'
            var refused = start('--mount-workspace-to', source.toString(), '--dry-run')
            var stillRefused = start('--mount-workspace-to', source.toString())
            assert Files.notExists(setting)
            assert Files.readString(keep) == 'keep me'
            Files.move(keep, tmp.resolve('saved-work'))
            var switched = start('--mount-workspace-to', source.toString())

        then: 'both refusals name the local workspace and say to move its contents out; the retry succeeds with the requested bind mount'
            [refused, stillRefused].every {
                it.reported('OIL-LAMP-015') && !it.stepKinds().contains('RunContainer') &&
                        it.console().contains("move the contents out of $local before retrying".toString())
            }
            switched.status() == LampExitStatus.SUCCESS
            mounts(switched, source)
    }

    def '`oillamp at` rejects an unusable host workspace source without creating a new lamp directory'() {
        reportInfo """
            Oillamp checks that the workspace source exists, is a directory, has a path Podman
            can parse, and does not overlap the lamp directory. On a real first start Oillamp
            checks the requested source before creating the directory that would hold the lamp
            lock. Dry run checks the source without needing a lock file.
        """
        given: 'a new lamp path under `home` and host paths to pass as workspace sources'
            Files.writeString(tmp.resolve('file'), 'not a directory')
            Files.createDirectory(tmp.resolve('colon:here'))

        when: 'the user passes the selected relative path to `--mount-workspace-to`'
            var outcome = start((['--mount-workspace-to', source] + extra) as String[])

        then: '`OIL-LAMP-014` names the host path, no container starts, and the lamp directory remains absent'
            outcome.reported('OIL-LAMP-014')
            outcome.console().contains(tmp.resolve(source).toString())
            !outcome.stepKinds().contains('RunContainer')
            Files.notExists(lamp)

        where:
            source        | extra
            'missing'     | ['--dry-run']
            'missing'     | []
            'file'        | []
            'colon:here'  | []
            'home'        | []
    }

    def '`oillamp at` refuses to mount a host directory over a local workspace symlink'() {
        reportInfo """
            The requested host source is a real directory. The symlink is at the lamp's local
            workspace path, where Oillamp expects a directory to serve as the mount point.
        """
        given: 'a lamp whose local `workspace` has been replaced by a symbolic link to the requested host directory'
            assert start().succeeded()
            var source = Files.createDirectory(tmp.resolve('shared'))
            var local = localWorkspace()
            Files.delete(local)
            Files.createSymbolicLink(local, source)

        when: 'the user runs `oillamp at` with `--mount-workspace-to` naming the host directory'
            var outcome = start('--mount-workspace-to', source.toString())

        then: '`OIL-LAMP-015` stops the start before `RunContainer`; the local path remains a symbolic link and no source is saved'
            outcome.reported('OIL-LAMP-015')
            !outcome.stepKinds().contains('RunContainer')
            Files.isSymbolicLink(local)
            Files.notExists(setting)
    }

    def '`oillamp at --dry-run` previews the workspace bind mount without creating the lamp directory'() {
        given: 'an existing host directory and a nonexistent lamp directory'
            var source = Files.createDirectory(tmp.resolve('shared'))

        when: 'the user supplies the host directory with `--mount-workspace-to` and adds `--dry-run`'
            var outcome = start('--dry-run', '--mount-workspace-to', source.toString())

        then: 'the preview shows the bind mount and the planned setting write, and leaves the lamp directory absent'
            outcome.status() == LampExitStatus.SUCCESS
            mounts(outcome, source)
            outcome.console().contains("would mount $source as ~/workspace".toString())
            outcome.steps().any { it.startsWith("write $setting ".toString()) }
            Files.notExists(lamp)
    }

    def '`oillamp at` cannot replace the saved host workspace while the lamp lock is held'() {
        reportInfo """
            The scenario holds `.oillamp/lock` directly to represent another start that already
            has the lamp lock. The second request cannot save a replacement or start a container.
        """
        given: 'an existing lamp with a saved host workspace, and a replacement directory'
            var source = Files.createDirectory(tmp.resolve('first'))
            var replacement = Files.createDirectory(tmp.resolve('second'))
            assert start('--mount-workspace-to', source.toString()).succeeded()

        when: 'the user requests the replacement with `--mount-workspace-to` while the lamp lock is held'
            var channel = FileChannel.open(lamp.resolve('.oillamp/lock'), StandardOpenOption.WRITE)
            var lock = channel.lock()
            var outcome = start('--mount-workspace-to', replacement.toString())

        then: '`oillamp at` returns `LAMP_BUSY`, keeps the original source saved, and has no `RunContainer` step'
            outcome.status() == LampExitStatus.LAMP_BUSY
            Files.readString(setting) == source.toRealPath().toString()
            !outcome.stepKinds().contains('RunContainer')

        cleanup:
            lock?.close()
            channel?.close()
    }

    def 'Restoring a snapshot from before the mount keeps the saved host workspace and its updated file'() {
        reportInfo """
            The host directory and the saved workspace source live outside lamp history. The
            user restores a snapshot taken before attaching the host directory, then checks the
            bind mount on the next start and the contents of the edited host file.
        """
        given: 'a snapshot taken with a local workspace, followed by a host mount and an edit to the host `project.txt`'
            assert start().succeeded()
            var save = host.oillamp.run('history', lamp.toString(), 'save')
            var snapshot = save.events().find { it instanceof LampEvent.Saved }.snapshot()
            var source = Files.createDirectory(tmp.resolve('shared'))
            var work = Files.writeString(source.resolve('project.txt'), 'initial work')
            assert start('--mount-workspace-to', source.toString()).succeeded()
            Files.writeString(work, 'updated work')

        when: 'the user restores the snapshot with `oillamp history <lamp> restore <snapshot>` and runs plain `oillamp at`'
            var restored = host.oillamp.run('history', lamp.toString(), 'restore', snapshot.shortId())
            var restarted = start()

        then: 'restore and startup succeed, `podman run` still names the saved host directory, and `project.txt` keeps its updated contents'
            restored.succeeded()
            restarted.succeeded()
            mounts(restarted, source)
            Files.readString(work) == 'updated work'
    }

    def '`oillamp at` rejects `--yes` with `--mount-workspace-to`'() {
        expect: 'passing both options for a new lamp returns `USAGE` and leaves the lamp directory absent'
            start('--mount-workspace-to', tmp.toString(), '--yes').status() == LampExitStatus.USAGE
            Files.notExists(lamp)
    }

    private OilLamp.Outcome start(String... options) {
        host.oillamp.run((['at', lamp.toString(), '--verbose'] + options.toList()) as String[])
    }

    private Path localWorkspace() {
        Lamp.agentHome(lamp).orElseThrow().resolve('workspace')
    }

    private static boolean mounts(OilLamp.Outcome outcome, Path source) {
        outcome.stepDetails().any { it.startsWith('podman run') && it.contains("${source}:/home/agent/workspace".toString()) }
    }
}
