package dev.oillamp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.lamp.LampHostAccess;
import dev.lamp.LampHostAccessGuards;
import dev.lamp.LampWebPublishing;

import sprouts.Tuple;

/// Changes a few keys of one table in the text of a lamp's `oillamp.toml`, and nothing else:
/// every other line, the user's comments among them, stays as it was. What
/// `oillamp host-access <dir> --may ...`, `oillamp web <dir> --publish ...`,
/// `oillamp history <dir> autosave ...` and `oillamp history <dir> max-growth <gb>` write, for an
/// application's settings page.
///
/// This edits lines, it does not parse TOML. So the caller reads the result back with
/// [ConfigLoadingUtil] and keeps it only when it says exactly what was asked; see
/// `CommandExecutionUtil.hostAccess`.
final class TomlConfigFileEditUtil {

    private TomlConfigFileEditUtil() {}

    /// A table's header, such as `[host_access]` or `[[network.rules]]`, with an optional comment.
    static final Pattern TABLE = Pattern.compile("\\s*\\[\\[?[^\\]\\[]+\\]\\]?\\s*(#.*)?");
    /// A key set to a bare value, a short string, a one-line list of short strings or a one-line
    /// table of whole numbers, such as `startup    = false   # as a session starts`,
    /// `may = "read"    # what the agent may do`, `read_allowlist = ["~"]   # folders it may read`
    /// or `ports   = { opencode = 4096 } # name = port`. Only its value is replaced, so the
    /// alignment and the comment stay. A string with an escape in it is not short.
    static final Pattern BARE = Pattern.compile("(\\s*[A-Za-z0-9_-]+\\s*=\\s*)"
            + "(true|false|[-+0-9_.]+|\"[^\"\\\\]*\"|\\[(?:\\s*\"[^\"\\\\]*\"\\s*,?)*\\s*\\]"
            + "|\\{(?:\\s*[A-Za-z0-9_-]+\\s*=\\s*[0-9]+\\s*,?)*\\s*\\})(\\s*(#.*)?)");

    /// `file` with `may`, `guards`, `read_allowlist`, `change_allowlist` and
    /// `checker_instructions` under `[host_access]` set to what is given.
    static String withHostAccess(String file, Optional<LampHostAccess> may, Optional<LampHostAccessGuards> guards,
                                 Optional<Tuple<String>> readAllowlist, Optional<Tuple<String>> changeAllowlist,
                                 Optional<String> checkerInstructions) {
        SequencedMap<String, String> values = new LinkedHashMap<>();
        may.ifPresent(chosen -> values.put("may", "\"" + chosen.configName() + "\""));
        guards.ifPresent(chosen -> values.put("guards", "\"" + chosen.configName() + "\""));
        readAllowlist.ifPresent(folders -> values.put("read_allowlist", list(folders)));
        changeAllowlist.ifPresent(folders -> values.put("change_allowlist", list(folders)));
        checkerInstructions.ifPresent(text -> values.put("checker_instructions", text(text)));
        return withValues(file, "host_access", values);
    }

    /// `file` with `publish` and `ports` under `[web]` set to what is given. The names are those
    /// [LampTomlConfig.Web.Port] allows, so each is a bare key.
    static String withWeb(String file, Optional<LampWebPublishing> publish, Optional<Tuple<LampTomlConfig.Web.Port>> ports) {
        SequencedMap<String, String> values = new LinkedHashMap<>();
        publish.ifPresent(chosen -> values.put("publish", "\"" + chosen.configName() + "\""));
        ports.ifPresent(listed -> values.put("ports", listed.isEmpty() ? "{}" : "{ " + String.join(", ",
                listed.mapTo(String.class, port -> port.name() + " = " + port.port())) + " }"));
        return withValues(file, "web", values);
    }

    /// `file` with the `[[network.mcp]]` table whose `name` is `server.name()` written as `server`.
    /// A table of that name is replaced where it is, up to the next table's header, with the blank
    /// lines before that header kept; otherwise the new table goes after the file's last
    /// `[[network.mcp]]` table, or at the end of the file. Every other line stays as it was.
    static String withMcpServer(String file, McpServer server) {
        List<String> table = new ArrayList<>(List.of("[[network.mcp]]",
                "name             = " + basic(server.name()),
                "url              = " + basic(server.url().toString())));
        if (server.hasToken()) table.add("bearer_token_env = " + basic(server.bearerTokenEnv()));
        if (!server.description().isEmpty()) table.add("description      = " + basic(server.description()));

        List<String> lines = new ArrayList<>(file.lines().toList());
        removeEmptyMcpList(lines);
        List<int[]> tables = mcpTables(lines);
        Optional<int[]> named = named(lines, tables, server.name());
        List<String> out = new ArrayList<>();
        if (named.isPresent()) {
            int start = named.get()[0];
            int end = withoutBlankEnd(lines, start, named.get()[1]);
            out.addAll(lines.subList(0, start));
            out.addAll(table);
            out.addAll(lines.subList(end, lines.size()));
        } else if (!tables.isEmpty()) {
            int end = withoutBlankEnd(lines, tables.getLast()[0], tables.getLast()[1]);
            out.addAll(lines.subList(0, end));
            out.add("");
            out.addAll(table);
            if (end < lines.size() && !lines.get(end).isBlank()) out.add("");
            out.addAll(lines.subList(end, lines.size()));
        } else {
            out.addAll(lines);
            while (!out.isEmpty() && out.getLast().isBlank()) out.removeLast();
            if (!out.isEmpty()) out.add("");
            out.addAll(table);
        }
        return String.join("\n", out) + "\n";
    }

    private static final Pattern NETWORK_TABLE = Pattern.compile("\\s*\\[\\s*" + key("network") + "\\s*\\]\\s*(#.*)?");
    private static final Pattern EMPTY_MCP = Pattern.compile("\\s*" + key("mcp") + "\\s*=\\s*\\[\\s*\\]\\s*(#.*)?");

    /// An empty array and an array-of-tables cannot both define the same TOML key.
    private static void removeEmptyMcpList(List<String> lines) {
        boolean network = false;
        String open = "";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (open.isEmpty()) {
                if (TABLE.matcher(line).matches()) network = NETWORK_TABLE.matcher(line).matches();
                Matcher empty = EMPTY_MCP.matcher(line);
                if (network && empty.matches()) {
                    if (empty.group(1) == null) lines.remove(i);
                    else lines.set(i, empty.group(1));
                    return;
                }
            }
            open = stillOpen(line, open);
        }
    }

    /// `file` without the `[[network.mcp]]` table whose `name` is `name`, up to the next table's
    /// header, and with one blank line fewer where it was; empty when the file has no such table.
    static Optional<String> withoutMcpServer(String file, String name) {
        List<String> lines = new ArrayList<>(file.lines().toList());
        Optional<int[]> named = named(lines, mcpTables(lines), name);
        if (named.isEmpty()) return Optional.empty();
        int start = named.get()[0];
        // The table's keys end where the blank lines and comments before the next header begin. A
        // comment there belongs to the next table and stays; the blank lines go with this table,
        // and the ones before it now separate what came before from what follows.
        int end = withoutBlankEnd(lines, start, named.get()[1]);
        while (end < lines.size() && lines.get(end).isBlank()) end++;
        List<String> out = new ArrayList<>(lines.subList(0, start));
        out.addAll(lines.subList(end, lines.size()));
        while (!out.isEmpty() && out.getLast().isBlank()) out.removeLast();
        return Optional.of(out.isEmpty() ? "" : String.join("\n", out) + "\n");
    }

    /// The header of a `[[network.mcp]]` table, with an optional comment. TOML lets either key be
    /// quoted, so `[["network"."mcp"]]` and `[['network'.mcp]]` are that header too.
    private static final Pattern MCP_TABLE = Pattern.compile("\\s*\\[\\[\\s*" + key("network") + "\\s*\\.\\s*"
            + key("mcp") + "\\s*\\]\\]\\s*(#.*)?");
    /// A `name` key, bare or quoted, set to a basic string without escapes, or to a literal string.
    private static final Pattern NAME = Pattern.compile("\\s*" + key("name")
            + "\\s*=\\s*(?:\"([^\"\\\\]*)\"|'([^']*)')\\s*(#.*)?");

    /// A pattern for the key `bare` as TOML may write it: bare, in a basic string or in a literal
    /// string. Only keys without characters that would need an escape are meant.
    private static String key(String bare) {
        return "(?:" + bare + "|\"" + bare + "\"|'" + bare + "')";
    }

    /// Of `tables`, the one whose `name` is `name`.
    private static Optional<int[]> named(List<String> lines, List<int[]> tables, String name) {
        for (int[] span : tables)
            for (int i = span[0] + 1; i < span[1]; i++) {
                Matcher key = NAME.matcher(lines.get(i));
                if (key.matches() && name.equals(key.group(1) != null ? key.group(1) : key.group(2)))
                    return Optional.of(span);
            }
        return Optional.empty();
    }

    /// Every `[[network.mcp]]` table: the index of its header, and of the first line after it
    /// that is the next header, or the end. A line inside a multi-line string is text, whatever
    /// it looks like.
    private static List<int[]> mcpTables(List<String> lines) {
        List<int[]> spans = new ArrayList<>();
        int start = -1;
        String open = "";
        for (int i = 0; i < lines.size(); i++) {
            if (open.isEmpty() && TABLE.matcher(lines.get(i)).matches()) {
                if (start >= 0) spans.add(new int[] {start, i});
                start = MCP_TABLE.matcher(lines.get(i)).matches() ? i : -1;
            }
            open = stillOpen(lines.get(i), open);
        }
        if (start >= 0) spans.add(new int[] {start, lines.size()});
        return spans;
    }

    /// Where a table that runs from `start` to `end` ends once the blank lines and comment lines
    /// at its end are left out: those come before the next table, not after this one's keys.
    private static int withoutBlankEnd(List<String> lines, int start, int end) {
        int last = end;
        while (last > start + 1 && (lines.get(last - 1).isBlank() || lines.get(last - 1).strip().startsWith("#")))
            last--;
        return last;
    }

    /// `file` with each key of `values` under `[table]` set to its value, which is already
    /// written as TOML, such as `true` or a quoted string. A key that is there is replaced where
    /// it is, the lines of a multi-line value with it, and a bare value keeps its comment. A key
    /// that is only commented out with its default, `# key = …`, is set on that line. Any other goes
    /// right under the table's header, in the order given; a file without the table gets one at
    /// its end.
    static String withValues(String file, String table, SequencedMap<String, String> values) {
        Pattern wanted = Pattern.compile("\\s*\\[\\s*" + Pattern.quote(table) + "\\s*\\]\\s*(#.*)?");
        List<String> lines = new ArrayList<>(file.lines().toList());
        // Where the table is: its header, and the first line after it, which is the next
        // header or the end. A line inside a multi-line string is text, whatever it looks like.
        int header = -1;
        int end = lines.size();
        String open = "";
        for (int i = 0; i < lines.size(); i++) {
            if (open.isEmpty() && TABLE.matcher(lines.get(i)).matches()) {
                if (header >= 0) {
                    end = i;
                    break;
                }
                if (wanted.matcher(lines.get(i)).matches()) header = i;
            }
            open = stillOpen(lines.get(i), open);
        }
        if (header < 0) {
            if (!lines.isEmpty() && !lines.getLast().isBlank()) lines.add("");
            lines.add("[" + table + "]");
            header = lines.size() - 1;
            end = lines.size();
        }

        List<String> rows = new ArrayList<>();
        Set<String> found = new HashSet<>();
        open = "";
        for (int i = header + 1; i < end; i++) {
            String line = lines.get(i);
            Optional<String> key = open.isEmpty() ? keyOf(line).filter(values::containsKey) : Optional.empty();
            if (key.isPresent()) {
                for (open = stillOpen(line, ""); !open.isEmpty() && i + 1 < end; ) open = stillOpen(lines.get(++i), open);
                String value = Objects.requireNonNull(values.get(key.get()));
                Matcher bare = BARE.matcher(line);
                rows.add(bare.matches() ? bare.group(1) + inColumn(value, bare.group(2), bare.group(3))
                                        : key.get() + " = " + value);
                found.add(key.get());
                continue;
            }
            rows.add(line);
            open = stillOpen(line, open);
        }
        // A key that is only commented out with its default, as oillamp writes a setting the file
        // does not set, is set on that line, with its comment in the same column.
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (found.contains(entry.getKey())) continue;
            for (int row = 0; row < rows.size(); row++) {
                String line = rows.get(row);
                String code = TomlConfigFileLayout.uncommented(line);
                if (!line.startsWith("#") || code.isEmpty() || Character.isWhitespace(code.charAt(0))
                        || !keyOf(code).filter(entry.getKey()::equals).isPresent()) continue;
                int last = row;
                for (String still = stillOpen(code, ""); !still.isEmpty() && last + 1 < rows.size(); )
                    still = stillOpen(TomlConfigFileLayout.uncommented(rows.get(++last)), still);
                Matcher bare = BARE.matcher(code);
                String rest = bare.matches() && !bare.group(3).isBlank()
                        ? " ".repeat(line.length() - code.length()) + bare.group(3) : bare.matches() ? bare.group(3) : "";
                String set = bare.matches() ? bare.group(1) + inColumn(entry.getValue(), bare.group(2), rest)
                                            : entry.getKey() + " = " + entry.getValue();
                rows.subList(row, last + 1).clear();
                rows.add(row, set);
                found.add(entry.getKey());
                break;
            }
        }
        for (String key : values.sequencedKeySet().reversed())
            if (!found.contains(key)) rows.addFirst(key + " = " + values.get(key));

        List<String> out = new ArrayList<>(lines.subList(0, header + 1));
        out.addAll(rows);
        out.addAll(lines.subList(end, lines.size()));
        return String.join("\n", out) + "\n";
    }

    /// `value` in place of `old`, followed by `rest`, a comment with the space before it, such that
    /// the comment stays in its column: `true` over `false` gets one more space. A value too long
    /// for that pushes the comment along, one space after it.
    private static String inColumn(String value, String old, String rest) {
        String comment = rest.stripLeading();
        if (comment.isEmpty()) return value + rest;
        int column = old.length() + rest.length() - comment.length();
        return value + " ".repeat(Math.max(1, column - value.length())) + comment;
    }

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
        return "[" + String.join(", ", items.mapTo(String.class, TomlConfigFileEditUtil::basic)) + "]";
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
