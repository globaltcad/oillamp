package dev.oillamp;

import java.net.URI;
import java.util.Optional;

import dev.cli.LampAcpConversations;
import dev.cli.LampConfig;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;
import dev.cli.LampWallpaper;
import dev.cli.LampWebPublishing;

import sprouts.Association;
import sprouts.Tuple;

/// oillamp's built-in configuration: the values a lamp gets for every setting its files do not
/// mention.
///
/// The commented `oillamp.toml` written into a new lamp ([GeneratedFileTextUtil#defaultConfig])
/// must describe exactly these values. A scenario in `Configuring_A_Lamp_Spec` checks that for
/// every value `oillamp config <dir> show-effective` prints; the others, such as the timeouts, the
/// schedule and the saves, no test compares.
final class ConfigDefaultsUtil {

    private ConfigDefaultsUtil() {}

    static LampTomlConfig lampConfig() {
        return new LampTomlConfig(
            new LampTomlConfig.Display(1920, 1080, 1.0, GpuMode.AUTO, WindowLayout.FLOATING, LampWallpaper.WAVES_DARK, ""),
            new LampTomlConfig.OpenOnStart(true, true, false),
            new LampTomlConfig.Viewer(ClipboardMode.TO_AGENT, false, 30),
            new LampTomlConfig.Terminal.Auto(),
            new LampTomlConfig.Recording(false, "libx264", 30, 10, 14, 20),
            new LampTomlConfig.Limits("16g", 0, 8192),
            NetworkPolicy.shippedDefault(),
            Tuple.of(Forward.class),
            Tuple.of(McpServer.class),
            Tuple.of(SkillSource.class),
            Optional.empty(),
            new LampTomlConfig.Model(URI.create("https://api.eu.edenai.run"), "EDENAI_API_KEY"),
            new LampTomlConfig.Git(GitIdentity.GENIE, "", ""),
            new LampTomlConfig.AgentTools(
                    Tuple.of(String.class, "opencode", "pi"),
                    Association.betweenSorted(String.class, String.class).put("opencode", "latest").put("pi", "latest"),
                    4
            ),
            new LampTomlConfig.Image("docker.io/library/debian:trixie", "24", "temurin-25-jdk", Tuple.of(String.class), ""),
            // Without this, opencode offers its own free models beside the configured model service, and
            // picks one of them by default: code would go to opencode.ai without anyone choosing that.
            new LampTomlConfig.Environment(Association.betweenSorted(String.class, String.class)
                    .put("OPENCODE_DISABLE_FREE_MODELS", "1"),
                    Tuple.of(String.class)),
            new LampTomlConfig.Host(true),
            new LampTomlConfig.Timeouts(60, 60, 15),
            new LampTomlConfig.Schedule(false, 10, 15, 14, 48, 30, 8, 30),
            new LampTomlConfig.HostAccess(LampHostAccess.NOTHING, LampHostAccessGuards.ALLOWLISTS_CHECKER,
                    Tuple.of(String.class, "~"), Tuple.of(String.class, "~"), "", "", 65536),
             new LampTomlConfig.Autosave(false, false, true, true, 10),
             new LampTomlConfig.History(2),
             // opencode's web interface, `opencode serve --port 4096`, which the user starts.
             new LampTomlConfig.Web(LampWebPublishing.LISTED,
                     Tuple.of(LampTomlConfig.Web.Port.class, new LampTomlConfig.Web.Port("opencode", 4096))),
             LampTomlConfig.AgUi.Off.nothing(),
             new LampConfig.Acp(true, LampAcpConversations.BEGUN_OVER_ACP, true, true, true, Tuple.of(String.class)));
    }
}
