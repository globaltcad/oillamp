package oillamp

import dev.lamp.LampEvent
import dev.lamp.LampExitStatus
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path

@Title('Reporting the phases of a start')
@Narrative('''
Starting a lamp goes through four phases, in this order: the host is checked, the lamp directory
is prepared, the sandbox image is made ready, and the sandbox is started. Oillamp reports each one
with `PhaseStarted` before its work and `PhaseFinished` after it, so that a program built on
oillamp, can tell its user how far the start has got.

A phase is reported around all of its work, once, whatever that work is. It may carry out several
plans of steps, or none at all, when the host needs nothing or the image already exists. Commands
that start no lamp, such as `oillamp remove`, report no phase.
''')
@Subject(OilLamp)
class Reporting_The_Phases_Of_A_Start_Spec extends Specification {

    static final List<String> FOUR_PHASES = [
            'HOST_CHECKUP started', 'HOST_CHECKUP finished',
            'LAMP_DIR_PREPARATION started', 'LAMP_DIR_PREPARATION finished',
            'IMAGE_PREPARATION started', 'IMAGE_PREPARATION finished',
            'SANDBOX_LAUNCH started', 'SANDBOX_LAUNCH finished']

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def 'The first start of a lamp reports each of the four phases once, in order'() {
        reportInfo """
            Preparing the lamp directory carries out two plans: the lamp's skeleton, then the files
            of this session, which need the keys the skeleton generated. A follower still sees one
            phase, not two.
        """
        when: '`oillamp at` starts a new lamp'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session starts, after the four phases, each started and finished once'
            outcome.status() == LampExitStatus.SUCCESS
            phases(outcome) == FOUR_PHASES

        and: 'the image was built within the image phase, and the container started within the session phase'
            phaseOfStep(outcome, 'BuildImage') == 'IMAGE_PREPARATION'
            phaseOfStep(outcome, 'RunContainer') == 'SANDBOX_LAUNCH'
            phaseOfStep(outcome, 'GenerateSshKey') == 'LAMP_DIR_PREPARATION'
    }

    def 'A start with nothing to install and an image already there still reports the host and image phases'() {
        reportInfo """
            On the second start the host needs no change and the image exists, so neither phase
            carries out a step. Both are still checked, and a follower still sees them, rather
            than a start that seems to skip from nothing to preparing the lamp.
        """
        given: 'a lamp that was started once'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        and: 'podman has its image now'
            host.machine { it.commandSucceeding('podman image exists', '') }

        when: 'it is started again'
            var again = host.oillamp.run('at', lamp.toString())

        then: 'no image is built, and all four phases are reported once, in order'
            again.status() == LampExitStatus.SUCCESS
            !again.stepKinds().contains('BuildImage')
            phases(again) == FOUR_PHASES

        and: 'the message that the image is ready belongs to the image phase'
            phaseOf(again, again.events().find { it instanceof LampEvent.Ok && it.text().startsWith('sandbox image ready') }) == 'IMAGE_PREPARATION'
    }

    def 'A dry run reports the same four phases as a real start'() {
        when: '`oillamp at --dry-run` is run for a new lamp'
            var outcome = host.oillamp.run('at', host.lampPath().toString(), '--dry-run')

        then: 'it reports the four phases, in order'
            outcome.status() == LampExitStatus.SUCCESS
            phases(outcome) == FOUR_PHASES
    }

    def 'Saving the host workspace after the sandbox started reports no phase of its own'() {
        reportInfo """
            A lamp that mounts a host workspace saves which one once the sandbox runs. That write
            is a step of its own, after the session phase. It used to be reported as another lamp
            phase, so a follower saw the start go back to preparing the lamp at the very end.
        """
        given: 'a host directory to mount as the workspace'
            var source = Files.createDirectory(tmp.resolve('work'))

        when: '`oillamp at --mount-workspace-to` starts a new lamp'
            var outcome = host.oillamp.run('at', host.lampPath().toString(), '--mount-workspace-to', source.toString())

        then: 'the four phases are reported once each, and nothing after them'
            outcome.status() == LampExitStatus.SUCCESS
            phases(outcome) == FOUR_PHASES
    }

    def 'A sandbox that fails to start ends the session phase without finishing it, and its removal reports no phase'() {
        given: 'a sandbox whose desktop never answers'
            host.machine { it.endpointRefusingConnections('vnc.sock') }

        when: '`oillamp at` is run'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the start fails in the session phase, which is started and not finished'
            outcome.status() != LampExitStatus.SUCCESS
            phases(outcome) == FOUR_PHASES.take(7)

        and: 'the container is removed afterwards, without reporting a phase of its own'
            outcome.stepKinds().toList().last() == 'RemoveContainer'
    }

    def '`oillamp update` reports the host and image phases'() {
        given: 'a lamp that was started once'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        when: '`oillamp update` is run'
            var update = host.oillamp.run('update', lamp.toString())

        then: 'it reports the host phase, then the image phase in which it builds'
            update.status() == LampExitStatus.SUCCESS
            phases(update) == ['HOST_CHECKUP started', 'HOST_CHECKUP finished', 'IMAGE_PREPARATION started', 'IMAGE_PREPARATION finished']
            phaseOfStep(update, 'BuildImage') == 'IMAGE_PREPARATION'
    }

    def '`oillamp doctor` reports the host phase only'() {
        when: '`oillamp doctor` is run'
            var outcome = host.oillamp.run('doctor')

        then: 'the host phase is all it reports'
            outcome.status() == LampExitStatus.SUCCESS
            phases(outcome) == ['HOST_CHECKUP started', 'HOST_CHECKUP finished']
    }

    def '`oillamp remove` and `oillamp recordings --prune` start no lamp, so they report no phase'() {
        given: 'a lamp that was started once, with a screen recording from long ago'
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var recording = lamp.resolve('.oillamp/recordings/20200101-090000.mkv')
            Files.createDirectories(recording.parent)
            Files.write(recording, new byte[1024])
            Files.setLastModifiedTime(recording, java.nio.file.attribute.FileTime.fromMillis(0))

        when: 'its old recordings are pruned'
            var pruned = host.oillamp.run('recordings', lamp.toString(), '--prune')

        then: 'the recording is deleted in a step, and no phase is reported'
            pruned.status() == LampExitStatus.SUCCESS
            pruned.stepKinds().contains('DeleteContainerOwnedFiles')
            phases(pruned).isEmpty()

        when: 'the lamp is removed'
            var removed = host.oillamp.run('remove', lamp.toString(), '--yes')

        then: 'it is deleted in steps, and no phase is reported'
            removed.status() == LampExitStatus.SUCCESS
            !removed.stepKinds().isEmpty()
            phases(removed).isEmpty()
    }

    private static List<String> phases(OilLamp.Outcome outcome) {
        outcome.events().toList().findResults { event ->
            switch (event) {
                case LampEvent.PhaseStarted -> "${event.phase()} started".toString()
                case LampEvent.PhaseFinished -> "${event.phase()} finished".toString()
                default -> null
            }
        }
    }

    /** The phase that was started and not yet finished when `event` was reported, or null. */
    private static String phaseOf(OilLamp.Outcome outcome, LampEvent event) {
        String current = null
        for (LampEvent each : outcome.events()) {
            if (each.is(event)) return current
            if (each instanceof LampEvent.PhaseStarted) current = each.phase().name()
            if (each instanceof LampEvent.PhaseFinished) current = null
        }
        throw new IllegalArgumentException("not among the events: $event")
    }

    private static String phaseOfStep(OilLamp.Outcome outcome, String kind) {
        var step = outcome.events().find {
            (it instanceof LampEvent.StepStarted || it instanceof LampEvent.StepPlanned) && it.step().kind() == kind
        }
        assert step != null
        phaseOf(outcome, step)
    }
}
