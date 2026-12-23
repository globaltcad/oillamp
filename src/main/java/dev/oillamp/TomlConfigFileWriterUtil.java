package dev.oillamp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;

import sprouts.Tuple;

/// Writes a lamp's whole `oillamp.toml`: the settings the lamp sets, laid out after the template
/// [GeneratedFileTextUtil#defaultConfig()], with the comments of the file it replaces.
///
/// Every setting of the template is written in the template's place, with the template's comment
/// beside it: as an active line when the lamp sets it, and commented out with `# ` and its default
/// otherwise, so that the file shows the default without setting it. The default tables of an array
/// of tables, such as the shipped `[[network.rules]]`, are commented out the same way when the lamp
/// does not set the array.
///
/// The comments of the file being replaced win over the template's: a comment the file has above a
/// table's header or a setting, or beside a value, is written there instead of the template's,
/// and a block of notes that stands apart follows the same part it followed in the file. A comment
/// whose part is gone, and a commented-out setting or table that is not one of the template's
/// defaults, such as a rule the user switched off, stays too, as notes at the end at the latest.
///
/// A setting the template does not have goes at the end of its table, and a table the template does
/// not have at the end of the file.
final class TomlConfigFileWriterUtil {

    private TomlConfigFileWriterUtil() {}

    private static final TomlMapper TOML = TomlMapper.builder().build();
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern KEY_PART = Pattern.compile("(\\s*[^=]+?\\s*=\\s*).*");
    private static final String START = "";
    private static final String END = "\u0000end";

    /// The `oillamp.toml` of a new lamp that sets nothing but its schema version.
    static String newLampFile() {
        ObjectNode settings = JsonNodeFactory.instance.objectNode();
        settings.put("schema_version", LampTomlConfig.SCHEMA_VERSION);
        return written("", settings);
    }

    /// The whole file for `settings`, the settings the lamp's file sets, replacing `file`.
    static String written(String file, ObjectNode settings) {
        return new Writing(TomlConfigFileLayout.of(GeneratedFileTextUtil.defaultConfig()), TomlConfigFileLayout.of(file), settings).text();
    }

    /// The value of a setting as TOML, on one line unless it is a text over several lines.
    static String value(JsonNode node) {
        if (node.isTextual()) return node.asText().contains("\n") ? TomlConfigFileTextUtil.text(node.asText())
                                                                   : TomlConfigFileTextUtil.basic(node.asText());
        if (node.isArray()) {
            List<String> items = new ArrayList<>();
            for (JsonNode item : node) items.add(value(item));
            return "[" + String.join(", ", items) + "]";
        }
        if (node.isObject()) {
            if (node.isEmpty()) return "{}";
            List<String> fields = new ArrayList<>();
            for (Map.Entry<String, JsonNode> field : node.properties())
                fields.add(key(field.getKey()) + " = " + value(field.getValue()));
            return "{ " + String.join(", ", fields) + " }";
        }
        // Jackson reads 1.0 as the decimal 1; keep it a TOML float.
        if (node.isFloatingPointNumber() && node.asText().matches("-?[0-9]+")) return node.asText() + ".0";
        return node.asText();
    }

    private static String key(String key) {
        return BARE_KEY.matcher(key).matches() ? key : TomlConfigFileTextUtil.basic(key);
    }

    /// The node at a dotted path, if every table on the way is there.
    private static Optional<JsonNode> at(JsonNode root, String path) {
        JsonNode node = root;
        for (String part : path.split("\\.")) {
            if (!(node instanceof ObjectNode object) || object.get(part) == null) return Optional.empty();
            node = object.get(part);
        }
        return Optional.of(node);
    }

    /// Whether `node` is an array of tables, written as `[[…]]` tables.
    private static boolean tables(JsonNode node) {
        if (!node.isArray() || node.isEmpty()) return false;
        for (JsonNode item : node) if (!item.isObject()) return false;
        return true;
    }

    /// The table that the lines of an array's table, its header first, describe; empty if they
    /// are not valid TOML.
    private static Optional<JsonNode> element(String array, Tuple<String> lines) {
        try {
            return at(TOML.readTree(String.join("\n", lines) + "\n"), array).map(node -> node.get(0));
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    /// The value the code lines of a setting give it; empty if they are not valid TOML.
    private static Optional<JsonNode> settingValue(Tuple<String> code) {
        try {
            JsonNode node = TOML.readTree(String.join("\n", code) + "\n");
            return node instanceof ObjectNode object && object.size() == 1
                    ? Optional.of(object.properties().iterator().next().getValue()) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private static String normalized(Tuple<String> lines) {
        return String.join("\n", lines).replaceAll("[ \\t]+", " ").strip();
    }

    /// A comment of the file being replaced, written once at most.
    private static final class Comment {
        final Tuple<String> lines;
        final boolean apart;
        boolean written;

        Comment(Tuple<String> lines, boolean apart) {
            this.lines = lines;
            this.apart = apart;
        }

        Tuple<String> take() {
            written = true;
            return lines;
        }
    }

    /// The comment beside a value in the file, and the column of its `#`.
    private record Beside(Comment comment, int column) {}

    /// One writing of a file: the template, the comments of the file it replaces, the settings,
    /// and the lines written so far.
    private static final class Writing {

        private final TomlConfigFileLayout template;
        private final ObjectNode settings;
        private final List<String> out = new ArrayList<>();

        /// The file's comments by place: a table's header as `[table]`, a setting by its path, an
        /// array's tables as `[[array]]`, and a commented-out default table of an array as
        /// `[[array]]#` and its lines.
        private final Map<String, Comment> fileAbove = new HashMap<>();
        private final Map<String, Beside> fileBeside = new HashMap<>();
        private final Map<String, List<Comment>> fileNotes = new HashMap<>();
        private final List<Comment> fileComments = new ArrayList<>();
        private final List<TomlConfigFileLayout.Part.Element> fileElements = new ArrayList<>();

        private final Map<String, List<TomlConfigFileLayout.Part.Notes>> templateNotes = new HashMap<>();
        private final Set<String> templateSettings = new HashSet<>();
        private final Set<String> templateArrays = new HashSet<>();
        private final Set<String> templateTables = new HashSet<>();
        private final Set<String> writtenPlaces = new HashSet<>();

        Writing(TomlConfigFileLayout template, TomlConfigFileLayout file, ObjectNode settings) {
            this.template = template;
            this.settings = settings;
            String anchor = START;
            for (TomlConfigFileLayout.Part part : template.parts()) {
                switch (part) {
                    case TomlConfigFileLayout.Part.Header header -> {
                        templateTables.add(header.table());
                        anchor = "[" + header.table() + "]";
                    }
                    case TomlConfigFileLayout.Part.Setting setting -> {
                        templateSettings.add(setting.path());
                        anchor = setting.path();
                    }
                    case TomlConfigFileLayout.Part.Element element -> {
                        templateArrays.add(element.array());
                        anchor = "[[" + element.array() + "]]";
                    }
                    case TomlConfigFileLayout.Part.Notes notes ->
                        templateNotes.computeIfAbsent(notes.atEnd() ? END : anchor, _ -> new ArrayList<>()).add(notes);
                }
            }
            anchor = START;
            for (TomlConfigFileLayout.Part part : file.parts()) {
                switch (part) {
                    case TomlConfigFileLayout.Part.Header header -> {
                        anchor = "[" + header.table() + "]";
                        keepAbove(anchor, header.above());
                    }
                    case TomlConfigFileLayout.Part.Setting setting -> {
                        if (setting.commented() && !isTemplateDefault(setting)) {
                            notes(anchor, setting.above().addAll(setting.raw()), setting.apart());
                            continue;
                        }
                        anchor = setting.path();
                        keepAbove(anchor, setting.above());
                        if (!setting.beside().isEmpty()) {
                            Comment beside = comment(setting.beside(), false);
                            fileBeside.put(anchor, new Beside(beside, setting.column()));
                        }
                    }
                    case TomlConfigFileLayout.Part.Element element -> {
                        if (element.commented() && !isTemplateDefault(element)) {
                            notes(anchor, element.above().addAll(element.raw()), element.apart());
                            continue;
                        }
                        anchor = "[[" + element.array() + "]]";
                        if (element.commented()) keepAbove(anchor + "#" + normalized(element.lines()), element.above());
                        else fileElements.add(element);
                    }
                    case TomlConfigFileLayout.Part.Notes notes -> notes(notes.atEnd() ? END : anchor, notes.lines(), notes.apart());
                }
            }
        }

        private Comment comment(Tuple<String> lines, boolean apart) {
            Comment comment = new Comment(lines, apart);
            fileComments.add(comment);
            return comment;
        }

        private void keepAbove(String place, Tuple<String> lines) {
            if (!lines.isEmpty()) fileAbove.put(place, comment(lines, false));
        }

        private void notes(String anchor, Tuple<String> lines, boolean apart) {
            fileNotes.computeIfAbsent(anchor, _ -> new ArrayList<>()).add(comment(lines, apart));
        }

        /// Whether a commented-out setting is one the template has, with the template's default.
        private boolean isTemplateDefault(TomlConfigFileLayout.Part.Setting setting) {
            for (TomlConfigFileLayout.Part part : template.parts())
                if (part instanceof TomlConfigFileLayout.Part.Setting own && own.path().equals(setting.path()))
                    return normalized(own.code()).equals(normalized(setting.code()));
            return false;
        }

        /// Whether a commented-out table of an array is one of the template's default tables.
        private boolean isTemplateDefault(TomlConfigFileLayout.Part.Element element) {
            for (TomlConfigFileLayout.Part part : template.parts())
                if (part instanceof TomlConfigFileLayout.Part.Element own && own.array().equals(element.array())
                        && normalized(own.lines()).equals(normalized(element.lines())))
                    return true;
            return false;
        }

        String text() {
            String table = "";
            boolean keysDone = false;
            notesAfter(START);
            for (TomlConfigFileLayout.Part part : template.parts()) {
                switch (part) {
                    case TomlConfigFileLayout.Part.Header header -> {
                        if (!keysDone) extraKeys(table);
                        extraArrays(table);
                        table = header.table();
                        keysDone = false;
                        String place = "[" + table + "]";
                        emit(above(place, header.above()), header.apart());
                        out.add(header.line());
                        notesAfter(place);
                    }
                    case TomlConfigFileLayout.Part.Setting setting -> {
                        setting(setting);
                        notesAfter(setting.path());
                    }
                    case TomlConfigFileLayout.Part.Element element -> {
                        if (!keysDone) extraKeys(table);
                        keysDone = true;
                        if (writtenPlaces.add("[[" + element.array() + "]]")) {
                            array(element.array());
                            notesAfter("[[" + element.array() + "]]");
                        }
                    }
                    case TomlConfigFileLayout.Part.Notes _ -> { }
                }
            }
            if (!keysDone) extraKeys(table);
            extraArrays(table);
            extraTables();
            // A comment of the file that has not found its place: its part is gone.
            List<Comment> atEnd = fileNotes.getOrDefault(END, List.of());
            for (Comment comment : fileComments)
                if (!comment.written && !atEnd.contains(comment)) emit(comment.take(), true);
            if (!atEnd.isEmpty()) for (Comment comment : atEnd) emit(comment.take(), true);
            else for (var notes : templateNotes.getOrDefault(END, List.of())) emit(notes.lines(), true);
            while (!out.isEmpty() && out.getLast().isBlank()) out.removeLast();
            return String.join("\n", out) + "\n";
        }

        /// The comments to write above a place: the file's, else the template's.
        private Tuple<String> above(String place, Tuple<String> own) {
            Comment file = fileAbove.get(place);
            return file == null ? own : file.take();
        }

        /// The notes that follow a place: the file's, else the template's.
        private void notesAfter(String anchor) {
            List<Comment> file = fileNotes.get(anchor);
            if (file != null && anchor != END) {
                for (Comment notes : file) {
                    emit(notes.take(), notes.apart);
                    out.add("");
                }
                return;
            }
            for (var notes : templateNotes.getOrDefault(anchor, List.of())) {
                emit(notes.lines(), notes.apart());
                out.add("");
            }
        }

        /// Adds `lines`, after an empty line when `apart`.
        private void emit(Tuple<String> lines, boolean apart) {
            if (apart && !out.isEmpty() && !out.getLast().isBlank()) out.add("");
            out.addAll(lines.toList());
        }

        /// A setting of the template: active when the lamp sets it, else commented out.
        private void setting(TomlConfigFileLayout.Part.Setting own) {
            String path = own.path();
            writtenPlaces.add(path);
            Optional<JsonNode> set = at(settings, path);
            Tuple<String> beside = own.beside();
            int column = own.column();
            Beside file = fileBeside.get(path);
            if (file != null) {
                Tuple<String> shipped = beside;
                beside = file.comment().take();
                // oillamp's own comment keeps the template's column, which a commented-out line
                // with little room before its comment had to move along.
                if (!normalized(beside).equals(normalized(shipped))) column = file.column();
            }
            Tuple<String> code;
            String prefix;
            if (set.isPresent()) {
                prefix = "";
                code = settingValue(own.code()).filter(set.get()::equals).isPresent() ? own.code()
                        : Tuple.of(String.class, keyPart(own.code().first()) + value(set.get()));
            } else {
                prefix = "# ";
                code = own.code();
            }
            emit(above(path, own.above()), own.apart());
            out.addAll(withBeside(code, beside, column, prefix).toList());
        }

        /// `key = ` of a setting's line, as the line has it.
        private static String keyPart(String line) {
            Matcher matcher = KEY_PART.matcher(line);
            return matcher.matches() ? matcher.group(1) : line;
        }

        /// The lines of a setting with `prefix` in front of each, and the comment beside it in its
        /// column, whether the setting is commented out or not, when the value leaves room for it.
        private static Tuple<String> withBeside(Tuple<String> code, Tuple<String> beside, int column, String prefix) {
            List<String> lines = new ArrayList<>();
            for (String line : code) lines.add(prefix + line);
            if (beside.isEmpty()) return Tuple.of(String.class, lines);
            if (code.size() != 1 || column < 0) {
                lines.addAll(beside.toList());
                return Tuple.of(String.class, lines);
            }
            String first = lines.getFirst();
            lines.set(0, first + " ".repeat(Math.max(1, column - first.length())) + beside.first());
            lines.addAll(beside.removeFirst().toList());
            return Tuple.of(String.class, lines);
        }

        /// The tables of an array at the template's place: the lamp's, or the template's commented out.
        private void array(String array) {
            Optional<JsonNode> set = at(settings, array);
            if (set.isEmpty()) {
                for (TomlConfigFileLayout.Part part : template.parts()) {
                    if (!(part instanceof TomlConfigFileLayout.Part.Element own) || !own.array().equals(array)) continue;
                    emit(above("[[" + array + "]]#" + normalized(own.lines()), own.above()), own.apart());
                    for (String line : own.lines()) out.add("# " + line);
                }
                return;
            }
            // The lamp sets the array, so the template's tables are not shown, and neither is the
            // comment above them.
            for (TomlConfigFileLayout.Part part : template.parts())
                if (part instanceof TomlConfigFileLayout.Part.Element own && own.array().equals(array)) {
                    Comment shipped = fileAbove.get("[[" + array + "]]#" + normalized(own.lines()));
                    if (shipped != null) shipped.take();
                }
            if (tables(set.get())) elements(array, set.get());
        }

        /// The lamp's tables of an array, each with the comment the file has above it: the file's
        /// own lines for a table the file has as it is, the template's for one of its defaults, and
        /// new lines for any other.
        private void elements(String array, JsonNode tables) {
            List<TomlConfigFileLayout.Part.Element> shipped = new ArrayList<>();
            for (TomlConfigFileLayout.Part part : template.parts())
                if (part instanceof TomlConfigFileLayout.Part.Element element && element.array().equals(array)) shipped.add(element);
            List<TomlConfigFileLayout.Part.Element> file = new ArrayList<>();
            for (var element : fileElements) if (element.array().equals(array)) file.add(element);
            String key = ConfigTree.KEYED_ARRAYS.get(array).orElse("name");
            for (JsonNode table : tables) {
                Optional<TomlConfigFileLayout.Part.Element> same = file.stream()
                        .filter(element -> element(array, element.lines()).filter(table::equals).isPresent()).findFirst();
                Optional<TomlConfigFileLayout.Part.Element> named = same.isPresent() ? same : file.stream()
                        .filter(element -> table.get(key) != null && element(array, element.lines())
                                .map(node -> table.get(key).equals(node.get(key))).orElse(false)).findFirst();
                Optional<TomlConfigFileLayout.Part.Element> own = shipped.stream()
                        .filter(element -> element(array, element.lines()).filter(table::equals).isPresent()).findFirst();
                named.ifPresent(file::remove);
                Tuple<String> above = named.map(TomlConfigFileLayout.Part.Element::above)
                        .orElse(own.map(TomlConfigFileLayout.Part.Element::above).orElse(Tuple.of(String.class)));
                Tuple<String> lines = same.map(TomlConfigFileLayout.Part.Element::raw)
                        .or(() -> own.map(TomlConfigFileLayout.Part.Element::lines))
                        .orElseGet(() -> table(array, table));
                emit(above, true);
                out.addAll(lines.toList());
            }
            // A table the lamp no longer has goes, and the comment above it with it.
        }

        /// A table of an array, written anew: its header, then each key, aligned.
        private static Tuple<String> table(String array, JsonNode table) {
            List<String> lines = new ArrayList<>(List.of("[[" + array + "]]"));
            int width = 0;
            for (Map.Entry<String, JsonNode> field : table.properties()) width = Math.max(width, key(field.getKey()).length());
            for (Map.Entry<String, JsonNode> field : table.properties())
                lines.add(String.format("%-" + width + "s = %s", key(field.getKey()), value(field.getValue())));
            return Tuple.of(String.class, lines);
        }

        /// The keys of `table` that the lamp sets and the template does not have, including an
        /// array of tables the lamp sets empty, at the end of the table's keys.
        private void extraKeys(String table) {
            Optional<JsonNode> node = table.isEmpty() ? Optional.of(settings) : at(settings, table);
            if (node.isEmpty() || !(node.get() instanceof ObjectNode object)) return;
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                String path = table.isEmpty() ? field.getKey() : table + "." + field.getKey();
                JsonNode value = field.getValue();
                if (templateSettings.contains(path) || tables(value) || (table.isEmpty() && value.isObject())) continue;
                if (!writtenPlaces.add(path)) continue;
                Beside file = fileBeside.get(path);
                String line = key(field.getKey()) + " = " + value(value);
                emit(above(path, Tuple.of(String.class)), false);
                out.addAll(file == null ? List.of(line)
                        : withBeside(Tuple.of(String.class, line), file.comment().take(), file.column(), "").toList());
                notesAfter(path);
            }
        }

        /// The arrays of tables under `table` that the template has no tables for.
        private void extraArrays(String table) {
            Optional<JsonNode> node = table.isEmpty() ? Optional.of(settings) : at(settings, table);
            if (node.isEmpty() || !(node.get() instanceof ObjectNode object)) return;
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                String array = table.isEmpty() ? field.getKey() : table + "." + field.getKey();
                if (!tables(field.getValue()) || templateArrays.contains(array)) continue;
                if (!writtenPlaces.add("[[" + array + "]]")) continue;
                elements(array, field.getValue());
                notesAfter("[[" + array + "]]");
            }
        }

        /// The tables the lamp sets that the template does not have, at the end of the file.
        private void extraTables() {
            for (Map.Entry<String, JsonNode> field : settings.properties()) {
                String table = field.getKey();
                if (!field.getValue().isObject() || templateTables.contains(table)) continue;
                emit(above("[" + table + "]", Tuple.of(String.class)), true);
                out.add("[" + table + "]");
                extraKeys(table);
                extraArrays(table);
            }
        }
    }
}
