package dev.gui.genie;

import dev.cli.CliCommand;
import dev.cli.LampConfig;
import dev.lamp.LampClient;
import dev.lamp.LampFailedException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

import sprouts.ValueSet;

/// What Genies' pages do with a lamp's configuration: they read it with
/// [CliCommand.Config.ShowEffective], and change a table with a [LampConfig.Patch] sent by
/// [CliCommand.Config.Apply], through a [LampClient]. The engine merges the patch into the lamp's
/// file and answers with the whole configuration the file then has.
final class LampSettingsPage {

    private static final ValueSet<CliCommand.Config.Flag> NO_FLAGS = ValueSet.of(CliCommand.Config.Flag.class);

    private final LampClient client;
    private final Path lamp;

    LampSettingsPage(LampClient client, Path lamp) {
        this.client = client;
        this.lamp = lamp;
    }

    /// The configuration the lamp has, as `show-effective` reports it.
    LampConfig config() throws IOException, InterruptedException, LampFailedException {
        return client.run(new CliCommand.Config.ShowEffective(lamp, NO_FLAGS));
    }

    private LampConfig apply(LampConfig.Patch patch) throws IOException, InterruptedException, LampFailedException {
        return client.run(new CliCommand.Config.Apply(lamp, new CliCommand.ConfigText.Patch(Optional.of(patch)), NO_FLAGS));
    }

    LampConfig.HostAccess hostAccess(LampConfig.HostAccess wanted)
            throws IOException, InterruptedException, LampFailedException {
        return apply(LampConfig.Patch.none().withHostAccess(new LampConfig.HostAccessPatch(
                Optional.of(wanted.may()), Optional.of(wanted.guards()), Optional.of(wanted.readAllowlist()),
                Optional.of(wanted.changeAllowlist()), Optional.of(wanted.checkerInstructions())))).hostAccess();
    }

    LampConfig.Web web(LampConfig.Web wanted) throws IOException, InterruptedException, LampFailedException {
        return apply(LampConfig.Patch.none().withWeb(new LampConfig.WebPatch(
                Optional.of(wanted.publish()), Optional.of(wanted.ports())))).web();
    }

    LampConfig.Autosave autosave(LampConfig.Autosave wanted)
            throws IOException, InterruptedException, LampFailedException {
        return apply(LampConfig.Patch.none().withAutosave(new LampConfig.AutosavePatch(
                Optional.of(wanted.startup()), Optional.of(wanted.shutdown()), Optional.of(wanted.beforeRun()),
                Optional.of(wanted.afterRun()), Optional.of(wanted.chatQuietMinutes())))).autosave();
    }

    double historyMaxGrowthGb(double gb) throws IOException, InterruptedException, LampFailedException {
        return apply(LampConfig.Patch.none().withHistory(new LampConfig.HistoryPatch(Optional.of(gb))))
                .history().maxGrowthGb();
    }
}
