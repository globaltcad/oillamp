package dev.oillamp;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import sprouts.Tuple;

/// RETROFIT, TO BE REMOVED: reads settings that an older oillamp wrote in keys that no longer exist.
///
/// Everything in this class exists only so that older configuration files keep working, and a
/// future version will drop it. Then delete this class, and what the compiler reports missing with
/// it: `LampDirSetupUtil.upgradeLampFile` and the calls in [ConfigLoadingUtil]. An old key is then
/// refused as any unknown key is. Until then, any further conversion of old keys belongs here.
///
/// There are two conversions:
///
/// - the old keys of `[host_access]`, described below;
/// - `viewer.open_on_start`, which became `open_on_start.viewer`. When a file has both keys, the old
///   one stays where it is, and the loader refuses it.
///
/// [ConfigLoadingUtil] converts every file it reads with [#upgraded], before the files are merged,
/// and the lamp's own file is rewritten once with [#upgradedText]; see
/// `LampDirSetupUtil.upgradeLampFile`. The user's global file is only ever converted as it is read.
///
/// ## `[host_access]`
///
/// The table written before `may`, `guards` and the two allowlists existed is turned into those
/// keys, so that it does what it did before. The old table said the same things with other keys: `enabled`, `requirements`, `roots`,
/// `commands`, `allow_additive` and `ask_the_user`, and in the oldest lamps `executables`. Every
/// lamp made by an older template, Genies' among them, has them in its `oillamp.toml`, and the
/// loader refuses a key it does not know.
///
/// The old keys map onto the new ones like this:
///
/// - `may`: `nothing` unless `enabled` is true. Then `read_change_run` when `commands` is `ask` or
///   `checker`, else `read` when `allow_additive` is false, else `read_change`. A lamp that ran
///   commands but did not allow the additive tier cannot be said exactly; it gets
///   `read_change_run`, because taking away the commands would break what it was set up for.
/// - `guards`: `allowlists_checker_user` when `commands` is `ask` or `ask_the_user` is true, else
///   `allowlists_checker`. The old lamp checked every request with the checker either way.
/// - `read_allowlist` and `change_allowlist`: both what `roots` listed, or `["~"]` for none,
///   since no roots meant the home directory.
/// - `checker_instructions`: the `requirements`, as they were written, byte for byte.
///
/// `executables` is dropped: it could only be empty in a lamp that started, and empty meant no
/// commands, which `commands` already says. A key of the new kind that the table has already
/// wins over the one worked out from the old keys.
final class OldConfigUpgradeUtil {

    private OldConfigUpgradeUtil() {}

    private static final TomlMapper TOML = TomlMapper.builder().build();

    /// The parsed configuration `root` with every old key in its new form, or `root` itself when
    /// there is nothing to convert.
    static JsonNode upgraded(JsonNode root) {
        return withOpenOnStartUpgraded(withHostAccessUpgraded(root));
    }

    /// The text of a configuration file with its old keys in their new form and every other line as
    /// it was, or empty when there is nothing to convert, or nothing this can rewrite line by line.
    ///
    /// A file whose lines all end in CRLF, as an editor on Windows writes them, keeps those endings.
    static Optional<String> upgradedText(String file) {
        String unixLines = file.replace("\r\n", "\n");
        boolean windowsLines = !unixLines.equals(file) && unixLines.replace("\n", "\r\n").equals(file);
        String text = windowsLines ? unixLines : file;
        Optional<String> hostAccess = hostAccessUpgradedText(text);
        Optional<String> upgraded = openOnStartUpgradedText(hostAccess.orElse(text)).or(() -> hostAccess);
        return windowsLines ? upgraded.map(lines -> lines.replace("\n", "\r\n")) : upgraded;
    }

    // ─── viewer.open_on_start ──────────────────────────────────────────────────────────────

    /// Whether `root` sets `viewer.open_on_start` in a way that can become `open_on_start.viewer`.
    private static boolean hasOldOpenOnStart(JsonNode root) {
        JsonNode table = root.path("open_on_start");
        return root.path("viewer").path("open_on_start").isBoolean()
                && (table.isMissingNode() || table.isObject()) && !table.has("viewer");
    }

    private static JsonNode withOpenOnStartUpgraded(JsonNode root) {
        if (!hasOldOpenOnStart(root)) return root;
        ObjectNode copy = root.deepCopy();
        JsonNode value = ((ObjectNode) copy.get("viewer")).remove("open_on_start");
        copy.withObject("/open_on_start").set("viewer", value);
        return copy;
    }

    /// Moves the line `open_on_start = …` of `[viewer]` to `[open_on_start]`, as `viewer = …`, with
    /// its comments: the one beside it, the lines below that carry it on in the same column, and the
    /// lines directly above it, up to a commented-out setting, which is not about this one. A missing `[open_on_start]` table is added at the end of the file.
    private static Optional<String> openOnStartUpgradedText(String file) {
        JsonNode parsed;
        try {
            parsed = TOML.readTree(file);
        } catch (JacksonException unparseable) {
            return Optional.empty();
        }
        if (!hasOldOpenOnStart(parsed)) return Optional.empty();

        List<String> out = new ArrayList<>();
        List<String> moved = new ArrayList<>();
        int newTable = -1;
        String table = "";
        String open = "";
        List<String> lines = file.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (open.isEmpty() && TomlConfigFileTextUtil.TABLE.matcher(line).matches()) {
                table = line.replaceFirst("#.*", "").strip();
                if (table.equals("[open_on_start]")) newTable = out.size();
            } else if (open.isEmpty() && table.equals("[viewer]")
                    && TomlConfigFileTextUtil.keyOf(line).filter("open_on_start"::equals).isPresent()) {
                while (!out.isEmpty() && out.getLast().strip().startsWith("#")
                        && !out.getLast().matches("\\s*#\\s*[A-Za-z0-9_-]+\\s*=.*"))
                    moved.addFirst(out.removeLast().strip());
                String setting = line.replaceFirst("open_on_start", "viewer").strip();
                moved.add(setting);
                int column = commentAt(line);
                while (column > 0 && i + 1 < lines.size() && lines.get(i + 1).strip().startsWith("#")
                        && lines.get(i + 1).indexOf('#') == column)
                    moved.add(" ".repeat(commentAt(setting)) + lines.get(++i).strip());
                continue;
            }
            out.add(line);
            open = TomlConfigFileTextUtil.stillOpen(line, open);
        }
        if (moved.isEmpty()) return Optional.empty();
        if (newTable >= 0) out.addAll(newTable + 1, moved);
        else {
            out.addAll(List.of("", "[open_on_start]"));
            out.addAll(moved);
        }

        String upgraded = String.join("\n", out) + "\n";
        try {
            return TOML.readTree(upgraded).equals(withOpenOnStartUpgraded(parsed)) ? Optional.of(upgraded) : Optional.empty();
        } catch (JacksonException unparseable) {
            return Optional.empty();
        }
    }

    /// `file` as the text whose comments [TomlConfigFileWriterUtil] keeps when it writes the file
    /// anew: upgraded, and without the line `# open_on_start = true` with which older oillamps
    /// showed the default in `[viewer]`. The writer would keep it as a note of the user's.
    static String textToRewrite(String file) {
        List<String> out = new ArrayList<>();
        boolean viewer = false;
        String open = "";
        for (String line : upgradedText(file).orElse(file).lines().toList()) {
            if (open.isEmpty() && TomlConfigFileTextUtil.TABLE.matcher(line).matches())
                viewer = line.strip().startsWith("[viewer]");
            if (open.isEmpty() && viewer && line.matches("\\s*#\\s*open_on_start\\s*=\\s*true\\s*")) continue;
            out.add(line);
            open = TomlConfigFileTextUtil.stillOpen(line, open);
        }
        return String.join("\n", out) + "\n";
    }

    // ─── [host_access] ─────────────────────────────────────────────────────────────────────

    /// The keys of `[host_access]` that no longer exist.
    static final Tuple<String> OLD_KEYS = Tuple.of(String.class,
            "enabled", "requirements", "roots", "commands", "allow_additive", "ask_the_user", "executables");

    /// The new keys of an old table.
    ///
    /// @param allowlist           both allowlists
    /// @param checkerInstructions the old `requirements`, when the table had them
    record NewKeys(LampHostAccess may, LampHostAccessGuards guards, Tuple<String> allowlist,
                   Optional<String> checkerInstructions) {}

    /// The new keys a `[host_access]` table stands for, or empty when it has no old key, or an
    /// old key with a value that was never valid. Such a table is left alone, and the loader
    /// reports its keys.
    static Optional<NewKeys> newKeysOf(JsonNode table) {
        if (!(table instanceof ObjectNode) || !OLD_KEYS.any(table::has)) return Optional.empty();
        JsonNode enabled = table.path("enabled");
        JsonNode requirements = table.path("requirements");
        JsonNode roots = table.path("roots");
        JsonNode commands = table.path("commands");
        JsonNode additive = table.path("allow_additive");
        JsonNode askTheUser = table.path("ask_the_user");
        boolean fits = (enabled.isMissingNode() || enabled.isBoolean())
                && (requirements.isMissingNode() || requirements.isTextual())
                && (roots.isMissingNode() || (roots.isArray() && allText(roots)))
                && (commands.isMissingNode() || (commands.isTextual()
                        && Tuple.of(String.class, "off", "ask", "checker").contains(commands.asText())))
                && (additive.isMissingNode() || additive.isBoolean())
                && (askTheUser.isMissingNode() || askTheUser.isBoolean());
        if (!fits) return Optional.empty();

        boolean runs = commands.asText("off").equals("ask") || commands.asText("off").equals("checker");
        LampHostAccess may = !enabled.asBoolean(false) ? LampHostAccess.NOTHING
                : runs ? LampHostAccess.MAY_READ_CHANGE_RUN
                : !additive.asBoolean(true) ? LampHostAccess.MAY_READ
                : LampHostAccess.MAY_READ_CHANGE;
        LampHostAccessGuards guards = commands.asText("off").equals("ask") || askTheUser.asBoolean(false)
                ? LampHostAccessGuards.ALLOWLISTS_CHECKER_USER : LampHostAccessGuards.ALLOWLISTS_CHECKER;
        Tuple<String> allowlist = Tuple.of(String.class);
        for (JsonNode root : roots) allowlist = allowlist.add(root.asText());
        if (allowlist.isEmpty()) allowlist = Tuple.of(String.class, "~");
        return Optional.of(new NewKeys(may, guards, allowlist,
                requirements.isTextual() ? Optional.of(requirements.asText()) : Optional.empty()));
    }

    private static boolean allText(JsonNode array) {
        for (JsonNode element : array) if (!element.isTextual()) return false;
        return true;
    }

    /// The parsed configuration `root` with its `[host_access]` table in the new keys, or `root`
    /// itself when there is nothing to convert.
    private static JsonNode withHostAccessUpgraded(JsonNode root) {
        Optional<NewKeys> keys = newKeysOf(root.path("host_access"));
        if (keys.isEmpty() || !(root instanceof ObjectNode object)) return root;
        ObjectNode copy = object.deepCopy();
        ObjectNode table = (ObjectNode) copy.get("host_access");
        for (String old : OLD_KEYS) table.remove(old);
        if (!table.has("may")) table.put("may", keys.get().may().configName());
        if (!table.has("guards")) table.put("guards", keys.get().guards().configName());
        for (String list : Tuple.of(String.class, "read_allowlist", "change_allowlist")) {
            if (table.has(list)) continue;
            ArrayNode folders = table.putArray(list);
            for (String folder : keys.get().allowlist()) folders.add(folder);
        }
        if (!table.has("checker_instructions"))
            keys.get().checkerInstructions().ifPresent(text -> table.put("checker_instructions", text));
        return copy;
    }

    /// The text of a configuration file with its `[host_access]` table in the new keys, or empty
    /// when it has nothing to convert, or its table is written in a way this cannot rewrite line
    /// by line.
    ///
    /// The old keys are taken out, each with the lines of a value over several lines and the
    /// comment lines that continue its own comment in the same column. `may`, `guards` and the
    /// allowlists go where the first old key was, with the comments the lamp template gives them.
    /// `requirements` is renamed to `checker_instructions` where it is, and its value is left as
    /// it was written. Every other line, other tables and the user's own comments, stays as it was.
    ///
    /// The result is read back, and given only when it reads exactly as [#withHostAccessUpgraded]
    /// converts the original: a file this cannot rewrite is then converted as it is read, every time.
    private static Optional<String> hostAccessUpgradedText(String file) {
        JsonNode parsed;
        try {
            parsed = TOML.readTree(file);
        } catch (JacksonException unparseable) {
            return Optional.empty();
        }
        JsonNode table = parsed.path("host_access");
        Optional<NewKeys> keys = newKeysOf(table);
        if (keys.isEmpty()) return Optional.empty();

        Pattern header = Pattern.compile("\\s*\\[\\s*host_access\\s*\\]\\s*(#.*)?");
        List<String> lines = file.lines().toList();
        List<String> out = new ArrayList<>();
        int insertAt = -1;
        boolean inside = false;
        String open = "";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (open.isEmpty() && TomlConfigFileTextUtil.TABLE.matcher(line).matches())
                inside = header.matcher(line).matches();
            Optional<String> key = inside && open.isEmpty() ? TomlConfigFileTextUtil.keyOf(line) : Optional.empty();
            if (key.isEmpty() || !OLD_KEYS.contains(key.get())) {
                out.add(line);
                open = TomlConfigFileTextUtil.stillOpen(line, open);
                continue;
            }
            // The old key's whole value: the lines of a string or a list over several lines.
            List<String> value = new ArrayList<>(List.of(line));
            String stillOpen = TomlConfigFileTextUtil.stillOpen(line, "");
            int depth = depthAfter(line, 0);
            while ((!stillOpen.isEmpty() || depth > 0) && i + 1 < lines.size()) {
                String next = lines.get(++i);
                value.add(next);
                stillOpen = TomlConfigFileTextUtil.stillOpen(next, stillOpen);
                if (stillOpen.isEmpty()) depth = depthAfter(next, depth);
            }
            // Comment lines below a one-line value that carry on its comment, in its column.
            int column = value.size() == 1 ? commentAt(line) : -1;
            while (column > 0 && i + 1 < lines.size() && lines.get(i + 1).strip().startsWith("#")
                    && lines.get(i + 1).indexOf('#') == column)
                i++;
            if (insertAt < 0) insertAt = out.size();
            if (key.get().equals("requirements") && !table.has("checker_instructions")) {
                int at = line.indexOf("requirements");
                out.add(line.substring(0, at) + "checker_instructions" + line.substring(at + "requirements".length()));
                out.addAll(value.subList(1, value.size()));
            }
        }
        if (insertAt < 0) return Optional.empty();
        List<String> switches = new ArrayList<>();
        if (!table.has("may"))
            switches.add(GeneratedFileTextUtil.hostAccessLine("may", "\"" + keys.get().may().configName() + "\""));
        if (!table.has("guards"))
            switches.add(GeneratedFileTextUtil.hostAccessLine("guards", "\"" + keys.get().guards().configName() + "\""));
        for (String list : Tuple.of(String.class, "read_allowlist", "change_allowlist"))
            if (!table.has(list))
                switches.add(GeneratedFileTextUtil.hostAccessLine(list, TomlConfigFileTextUtil.list(keys.get().allowlist())));
        out.addAll(insertAt, switches);

        String upgraded = String.join("\n", out) + "\n";
        try {
            return TOML.readTree(upgraded).equals(withHostAccessUpgraded(parsed)) ? Optional.of(upgraded) : Optional.empty();
        } catch (JacksonException unparseable) {
            return Optional.empty();
        }
    }

    /// How many lists are still open at the end of `line`, given how many were open at its start.
    /// Brackets in strings and in the comment are not counted.
    private static int depthAfter(String line, int depth) {
        int end = commentAt(line) < 0 ? line.length() : commentAt(line);
        int start = depth > 0 ? 0 : Math.max(0, line.indexOf('=') + 1);
        char quote = 0;
        for (int i = start; i < end; i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '[') depth++;
            else if (c == ']') depth--;
        }
        return depth;
    }

    /// Where the comment on `line` starts, or -1 when it has none. A `#` in a string is not one.
    private static int commentAt(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '#') return i;
        }
        return -1;
    }
}
