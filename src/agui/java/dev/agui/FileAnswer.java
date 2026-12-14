package dev.agui;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import dev.cli.LampFile;

/// How the server answers with a file: so that a browser saves it, and never runs it. The files are
/// the agent's work or a stranger's, and a page among them would otherwise run with the rights of
/// this server's origin.
final class FileAnswer {

    /// The media types named as they are. They hold nothing a browser runs. SVG and HTML do, and
    /// whatever is not here may.
    private static final Set<String> HARMLESS = Set.of("image/png", "image/jpeg", "image/gif", "image/webp",
            "audio/mpeg", "audio/wav", "audio/ogg", "audio/mp4", "video/mp4", "video/webm", "video/quicktime",
            "application/pdf", "text/plain");

    private FileAnswer() {}

    static Map<String, String> headers(LampFile file) {
        return Map.of(
                "Content-Type", HARMLESS.contains(file.mediaType()) ? file.mediaType() : "application/octet-stream",
                "Content-Disposition", "attachment; filename*=UTF-8''" + URLEncoder.encode(file.name(), StandardCharsets.UTF_8)
                        .replace("+", "%20").replace("*", "%2A"),
                "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "default-src 'none'; sandbox",
                "Cache-Control", "private, no-cache");
    }
}
