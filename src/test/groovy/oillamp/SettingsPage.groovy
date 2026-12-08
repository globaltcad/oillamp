package oillamp

import dev.cli.LampSettings;
import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.lamp.LampClient
import dev.cli.LampSettings
import sprouts.Tuple
import sprouts.ValueSet

import java.nio.file.Path

/**
 * What an application's settings page does with a lamp, for the scenarios in this package: it
 * reads the settings with {@link CliCommand.Config.ShowEffective}, and writes them as TOML text
 * with {@link CliCommand.Config.Apply}, sent through a {@link LampClient}. The engine merges the
 * text into the lamp's file and answers with the settings the file then has.
 *
 * <p>Only the TOML writing is done here, since an application has to: that is what the
 * configuration patch model, later, takes over.
 */
class SettingsPage {

    private final LampClient client
    private final Path lamp

    SettingsPage(LampClient client, Path lamp) {
        this.client = client
        this.lamp = lamp
    }

    /** The settings the lamp has, as `show-effective` reports them. */
    LampSettings settings() {
        client.run(new CliCommand.Config.ShowEffective(lamp, ValueSet.of(CliCommand.Config.Flag)))
    }

    /** The settings the lamp has after `toml` is merged into its file. */
    LampSettings apply(String toml) {
        client.run(new CliCommand.Config.Apply(lamp, new CliCommand.ConfigText.StandardInput(toml),
                ValueSet.of(CliCommand.Config.Flag)))
    }

    LampSettings.HostAccess hostAccess() { settings().hostAccess() }

    LampSettings.HostAccess hostAccess(LampSettings.HostAccess wanted) {
        apply('[host_access]\n'
                + "may = ${text(wanted.may().configName())}\n"
                + "guards = ${text(wanted.guards().configName())}\n"
                + "read_allowlist = ${list(wanted.readAllowlist())}\n"
                + "change_allowlist = ${list(wanted.changeAllowlist())}\n"
                + "checker_instructions = ${text(wanted.checkerInstructions())}\n").hostAccess()
    }

    LampSettings.Web web() { settings().web() }

    LampSettings.Web web(LampSettings.Web wanted) {
        apply('[web]\n'
                + "publish = ${text(wanted.publish().configName())}\n"
                + "ports = { ${wanted.ports().collect { port -> text(port.name()) + ' = ' + port.sandboxPort() }.join(', ')} }\n").web()
    }

    LampSettings.Autosave autosave() { settings().autosave() }

    LampSettings.Autosave autosave(LampSettings.Autosave wanted) {
        apply('[autosave]\n'
                + "startup = ${wanted.startup()}\n"
                + "shutdown = ${wanted.shutdown()}\n"
                + "before_run = ${wanted.beforeRun()}\n"
                + "after_run = ${wanted.afterRun()}\n"
                + "chat_quiet_minutes = ${wanted.chatQuietMinutes()}\n").autosave()
    }

    double historyMaxGrowthGb() { settings().historyMaxGrowthGb() }

    double historyMaxGrowthGb(double gb) {
        apply("[history]\nmax_growth_gb = ${BigDecimal.valueOf(gb).stripTrailingZeros().toPlainString()}\n").historyMaxGrowthGb()
    }

    /** `text` as a TOML basic string, between double quotes, with whatever needs it escaped. */
    static String text(String text) {
        var escaped = new StringBuilder('"')
        text.chars().forEach { int c ->
            switch (c) {
                case (int) ('\\' as char): escaped.append('\\\\'); break
                case (int) ('"' as char): escaped.append('\\"'); break
                case (int) ('\n' as char): escaped.append('\\n'); break
                case (int) ('\t' as char): escaped.append('\\t'); break
                case (int) ('\r' as char): escaped.append('\\r'); break
                default: escaped.append(c < 0x20 || c == 0x7F ? String.format('\\u%04X', c) : String.valueOf((char) c))
            }
        }
        escaped.append('"').toString()
    }

    static String list(Tuple<String> items) {
        '[' + items.collect { text(it) }.join(', ') + ']'
    }
}
