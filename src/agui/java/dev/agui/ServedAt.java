package dev.agui;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import dev.cli.LampFile;
import dev.cli.LampId;

/// The address a client reached this server by, as its request says, for the addresses of files in
/// what the client is sent. Two clients of one run may have come by different ones, such as one on
/// this computer and one through a reverse proxy, so it belongs to a client's connection and not to
/// an event.
///
/// @param base such as `https://agent.example.com/agent`, without a slash at the end
record ServedAt(String base) {

    /// @param host      the request's `Host`, which [Access] has accepted
    /// @param forwarded the request's `X-Forwarded-Proto`, with which a reverse proxy says what the
    ///                  client used
    /// @param prefix    the part of the request's path before this server's own, such as `/agent`
    static ServedAt of(Optional<String> host, Optional<String> forwarded, String prefix) {
        String scheme = forwarded.map(given -> given.split(",", 2)[0].strip()).filter(given -> given.equalsIgnoreCase("https")).isPresent()
                ? "https" : "http";
        String plainPrefix = prefix.replaceAll("/+$", "");
        return new ServedAt(scheme + "://" + host.map(String::strip).orElse("localhost") + plainPrefix);
    }

    /// The file an address's path names, when it ends as [#addressOf] writes it, in `/files/<hash>/<name>`.
    /// What comes before does not matter, as each client has addresses of its own for the same file.
    static Optional<LampId.File> fileAt(String rawPath) {
        String[] parts = rawPath.split("/", -1);
        if (parts.length < 4 || !parts[parts.length - 3].equals("files")) return Optional.empty();
        try {
            // In a path, unlike in a form, a plus sign is a plus sign.
            String name = URLDecoder.decode(parts[parts.length - 1].replace("+", "%2B"), StandardCharsets.UTF_8);
            return Optional.of(new LampId.File(parts[parts.length - 2] + "/" + name));
        } catch (IllegalArgumentException notAFile) {
            return Optional.empty();
        }
    }

    String addressOf(LampFile file) {
        return base + "/files/" + file.id().hash() + "/" + URLEncoder.encode(file.name(), StandardCharsets.UTF_8).replace("+", "%20");
    }
}
