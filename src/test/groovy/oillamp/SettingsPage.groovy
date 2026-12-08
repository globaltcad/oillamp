package oillamp

import dev.cli.CliCommand
import dev.cli.LampConfig
import dev.lamp.LampClient
import sprouts.ValueSet

import java.nio.file.Path

/**
 * What an application's settings page does with a lamp, for the scenarios in this package: it
 * reads the configuration with {@link CliCommand.Config.ShowEffective}, and changes it with a
 * {@link LampConfig.Patch}, sent with {@link CliCommand.Config.Apply} through a
 * {@link LampClient}. The engine merges the patch into the lamp's file and answers with the
 * configuration the file then has.
 */
class SettingsPage {

    private final LampClient client
    private final Path lamp

    SettingsPage(LampClient client, Path lamp) {
        this.client = client
        this.lamp = lamp
    }

    /** The configuration the lamp has, as `show-effective` reports it. */
    LampConfig config() {
        client.run(new CliCommand.Config.ShowEffective(lamp, ValueSet.of(CliCommand.Config.Flag)))
    }

    /** The configuration the lamp has after `patch` is applied to its file. */
    LampConfig apply(LampConfig.Patch patch) {
        client.run(new CliCommand.Config.Apply(lamp, new CliCommand.ConfigText.Patch(patch),
                ValueSet.of(CliCommand.Config.Flag)))
    }

    LampConfig.HostAccess hostAccess() { config().hostAccess() }

    LampConfig.HostAccess hostAccess(LampConfig.HostAccess wanted) {
        apply(LampConfig.Patch.none().withHostAccess(new LampConfig.HostAccessPatch(
                Optional.of(wanted.may()), Optional.of(wanted.guards()), Optional.of(wanted.readAllowlist()),
                Optional.of(wanted.changeAllowlist()), Optional.of(wanted.checkerInstructions())))).hostAccess()
    }

    LampConfig.Web web() { config().web() }

    LampConfig.Web web(LampConfig.Web wanted) {
        apply(LampConfig.Patch.none().withWeb(new LampConfig.WebPatch(
                Optional.of(wanted.publish()), Optional.of(wanted.ports())))).web()
    }

    LampConfig.Autosave autosave() { config().autosave() }

    LampConfig.Autosave autosave(LampConfig.Autosave wanted) {
        apply(LampConfig.Patch.none().withAutosave(new LampConfig.AutosavePatch(
                Optional.of(wanted.startup()), Optional.of(wanted.shutdown()), Optional.of(wanted.beforeRun()),
                Optional.of(wanted.afterRun()), Optional.of(wanted.chatQuietMinutes())))).autosave()
    }

    double historyMaxGrowthGb() { config().history().maxGrowthGb() }

    double historyMaxGrowthGb(double gb) {
        apply(LampConfig.Patch.none().withHistory(new LampConfig.HistoryPatch(Optional.of(gb)))).history().maxGrowthGb()
    }
}
