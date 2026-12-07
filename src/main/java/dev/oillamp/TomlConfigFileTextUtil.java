package dev.oillamp;

import java.util.Optional;
import java.util.regex.Pattern;

import sprouts.Tuple;

/// Pieces of the text of a TOML configuration file, read as lines rather than parsed: a table's
/// header, the key a line sets, a multi-line string still open at the end of a line, and values
/// written as TOML. [TomlConfigFileWriterUtil] writes values with them, and [HostAccessUpgradeUtil]
/// finds the old `[host_access]` keys of a lamp's file with them.
final class TomlConfigFileTextUtil {

    private TomlConfigFileTextUtil() {}

    /// A table's header, such as `[host_access]` or `[[network.rules]]`, with an optional comment.
    static final Pattern TABLE = Pattern.compile("\\s*\\[\\[?[^\\]\\[]+\\]\\]?\\s*(#.*)?");

    /// The bare key a line sets, such as `enabled` in `enabled = true`.
    static Optional<String> keyOf(String line) {
        int equals = line.indexOf('=');
        if (equals < 0) return Optional.empty();
        String key = line.substring(0, equals).strip();
        return key.matches("[A-Za-z0-9_-]+") ? Optional.of(key) : Optional.empty();
    }

    /// The delimiter of the multi-line string still open at the end of `line`, given the one open
    /// at its start; empty when none is.
    static String stillOpen(String line, String open) {
        int at = 0;
        while (true) {
            if (!open.isEmpty()) {
                int close = line.indexOf(open, at);
                if (close < 0) return open;
                at = close + 3;
                open = "";
            } else {
                if (at == line.length()) return "";
                char character = line.charAt(at++);
                if (character == '#') return "";
                if (character != '\'' && character != '"') continue;
                String delimiter = String.valueOf(character).repeat(3);
                if (line.startsWith(delimiter, at - 1)) {
                    open = delimiter;
                    at += 2;
                    continue;
                }
                while (at < line.length()) {
                    char next = line.charAt(at++);
                    if (next == character) break;
                    if (next == '\\' && character == '"' && at < line.length()) at++;
                }
            }
        }
    }

    /// `text` as a TOML string that reads back exactly: between triple single quotes, so that a
    /// person reads it as written, unless it holds what those cannot, and then escaped.
    static String text(String text) {
        boolean literal = !text.contains("'''") && !text.endsWith("'")
                && text.chars().noneMatch(c -> (c < 0x20 && c != '\n' && c != '\t') || c == 0x7F);
        if (literal) return "'''\n" + text + "'''";
        return basic(text);
    }

    /// `items` as a TOML list of strings on one line, such as `["~", "/srv/data"]`.
    static String list(Tuple<String> items) {
        return "[" + String.join(", ", items.mapTo(String.class, TomlConfigFileTextUtil::basic)) + "]";
    }

    /// `text` as a TOML basic string, between double quotes, with anything that needs it escaped.
    static String basic(String text) {
        StringBuilder escaped = new StringBuilder("\"");
        text.chars().forEach(c -> escaped.append(switch (c) {
            case '\\' -> "\\\\";
            case '"'  -> "\\\"";
            case '\n' -> "\\n";
            case '\t' -> "\\t";
            case '\r' -> "\\r";
            default   -> c < 0x20 || c == 0x7F ? String.format("\\u%04X", c) : String.valueOf((char) c);
        }));
        return escaped.append('"').toString();
    }
}
