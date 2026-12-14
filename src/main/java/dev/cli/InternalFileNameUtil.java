package dev.cli;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// The names and media types of files in a conversation, made safe. The names come from whoever
/// sent a file, and become file names in the agent's home and in other people's downloads.
///
/// oillamp's extension for pi (`oillamp-conversations.js`) names the files the agent sends by the
/// same rules, so the two change together.
final class InternalFileNameUtil {

    static final String UNKNOWN = "application/octet-stream";
    /// The longest name, in bytes of UTF-8. File systems take 255, and some room is left for a
    /// program that adds to it.
    private static final int LONGEST_NAME = 200;
    private static final int LONGEST_EXTENSION = 20;

    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"), Map.entry("webp", "image/webp"), Map.entry("svg", "image/svg+xml"),
            Map.entry("pdf", "application/pdf"), Map.entry("txt", "text/plain"), Map.entry("log", "text/plain"),
            Map.entry("md", "text/markdown"), Map.entry("csv", "text/csv"), Map.entry("html", "text/html"),
            Map.entry("json", "application/json"), Map.entry("xml", "application/xml"), Map.entry("zip", "application/zip"),
            Map.entry("mp3", "audio/mpeg"), Map.entry("wav", "audio/wav"), Map.entry("ogg", "audio/ogg"), Map.entry("m4a", "audio/mp4"),
            Map.entry("mp4", "video/mp4"), Map.entry("webm", "video/webm"), Map.entry("mov", "video/quicktime"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"));

    private InternalFileNameUtil() {}

    /// `name` as a plain file name: its last part when it is a path, without characters that are
    /// not shown, and not too long. `file` when nothing is left. A safe name stays as it is.
    static String safe(String name) {
        String last = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]", "").strip();
        int dot = last.lastIndexOf('.');
        String extension = dot > 0 && last.length() - dot <= LONGEST_EXTENSION ? last.substring(dot) : "";
        String stem = last.substring(0, last.length() - extension.length());
        int room = LONGEST_NAME - bytes(extension);
        while (bytes(stem) > room) stem = stem.substring(0, stem.offsetByCodePoints(stem.length(), -1)).strip();
        String safe = stem + extension;
        return safe.isEmpty() || safe.equals(".") || safe.equals("..") ? "file" : safe;
    }

    private static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }

    /// `given` as a plain media type, such as `image/png`, in lower case and without parameters;
    /// [#UNKNOWN] when it is none.
    static String mediaType(String given) {
        String plain = given.replaceFirst(";.*", "").strip().toLowerCase(Locale.ROOT);
        return plain.length() <= 100 && plain.matches("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*") ? plain : UNKNOWN;
    }

    /// The media type files called like `name` usually have, by the name's ending.
    static String mediaTypeOf(String name) {
        return Optional.ofNullable(BY_EXTENSION.get(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT))).orElse(UNKNOWN);
    }
}
