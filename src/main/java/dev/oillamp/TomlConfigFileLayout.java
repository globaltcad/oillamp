package dev.oillamp;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import sprouts.Tuple;

/// The lines of an `oillamp.toml`, each given to the part of the file it belongs to: a table's
/// header, a setting, a table of an array of tables such as `[[network.rules]]`, or notes that
/// stand apart.
///
/// A comment directly above a header, a setting or an array's table, with no empty line between,
/// belongs to it, and so does a comment beside a value, together with the comment lines indented
/// below it. A block of comments followed by an empty line stands apart from the settings: it is
/// [Part.Notes], which stays after the part it follows.
///
/// A line that `# ` comments out and that is a setting or an array's table header, such as
/// `# width  = 1920` or `# [[network.rules]]`, is read as that part, commented out: that is how
/// [TomlConfigFileWriterUtil] writes a setting the file does not set. A comment indented further, such
/// as `#   label = …`, is an example, and stays a comment.
///
/// This reads lines, it does not check TOML: [ConfigLoadingUtil] parses the values.
record TomlConfigFileLayout(Tuple<Part> parts) {

    /// One part of the file, in the order of the file.
    sealed interface Part {

        /// Whether an empty line comes before this part, and before the comments above it.
        boolean apart();

        /// A table's header, such as `[display]`, with the comments directly above it.
        record Header(String table, Tuple<String> above, String line, boolean apart) implements Part {}

        /// A key and its value at `path`, such as `display.width`. `code` holds the key's line
        /// without the comment beside it, then the lines a longer value continues on, all without
        /// the `# ` of a commented-out setting. `beside` holds the comment beside a value on one line,
        /// from its `#`, then the comment lines indented below it; `column` is where its `#` is in
        /// the line as the file has it, or -1. `raw` holds the lines as the file has them.
        record Setting(String path, boolean commented, Tuple<String> above, Tuple<String> code,
                       Tuple<String> beside, int column, Tuple<String> raw, boolean apart) implements Part {}

        /// A table of an array of tables, such as `[[network.rules]]`: its header and the lines of
        /// its keys, without the `# ` of a commented-out one, and the same lines as the file has them.
        record Element(String array, boolean commented, Tuple<String> above, Tuple<String> lines,
                       Tuple<String> raw, boolean apart) implements Part {}

        /// Comment lines that stand apart from the settings: `atEnd` when nothing but empty lines
        /// follows them.
        record Notes(Tuple<String> lines, boolean apart, boolean atEnd) implements Part {}
    }

    private static final Pattern HEADER = Pattern.compile("\\[\\s*([A-Za-z0-9_-]+(?:\\s*\\.\\s*[A-Za-z0-9_-]+)*)\\s*\\]\\s*(#.*)?");
    private static final Pattern ARRAY_HEADER = Pattern.compile("\\[\\[\\s*([A-Za-z0-9_-]+(?:\\s*\\.\\s*[A-Za-z0-9_-]+)*)\\s*\\]\\]\\s*(#.*)?");
    private static final Pattern KEY = Pattern.compile("([A-Za-z0-9_-]+(?:\\s*\\.\\s*[A-Za-z0-9_-]+)*)\\s*=.*");
    /// `#`, at most one space, then a key and `=` or the start of an array's table header.
    private static final Pattern COMMENTED_OUT = Pattern.compile("#( ?)(\\[\\[\\s*[A-Za-z0-9_.-]+|[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\s*=).*");

    /// The parts of `text`.
    static TomlConfigFileLayout of(String text) {
        return new Reader(text.lines().toList()).read();
    }

    /// `line` without the `#` in front of it, and the one space after that.
    static String uncommented(String line) {
        if (line.startsWith("# ")) return line.substring(2);
        if (line.startsWith("#")) return line.substring(1);
        return line;
    }

    /// Where the comment of `line` starts, at a `#` outside any string; -1 when it has none.
    static int commentAt(String line) {
        int at = 0;
        while (at < line.length()) {
            char character = line.charAt(at);
            if (character == '#') return at;
            if (character == '"' || character == '\'') {
                String triple = String.valueOf(character).repeat(3);
                if (line.startsWith(triple, at)) {
                    int close = line.indexOf(triple, at + 3);
                    if (close < 0) return -1;
                    at = close + 3;
                    continue;
                }
                at++;
                while (at < line.length() && line.charAt(at) != character)
                    at += line.charAt(at) == '\\' && character == '"' ? 2 : 1;
            }
            at++;
        }
        return -1;
    }

    /// What is still open at the end of a line of a value: a multi-line string, by its
    /// delimiter, and how many brackets and braces.
    record Continuation(String text, int depth) {

        static final Continuation NONE = new Continuation("", 0);

        boolean isOpen() { return !text.isEmpty() || depth > 0; }

        static Continuation after(String line, Continuation before) {
            String text = before.text;
            int depth = before.depth;
            int at = 0;
            while (at < line.length()) {
                if (!text.isEmpty()) {
                    int close = line.indexOf(text, at);
                    if (close < 0) return new Continuation(text, depth);
                    at = close + 3;
                    text = "";
                    continue;
                }
                char character = line.charAt(at);
                if (character == '#') break;
                if (character == '"' || character == '\'') {
                    String triple = String.valueOf(character).repeat(3);
                    if (line.startsWith(triple, at)) {
                        text = triple;
                        at += 3;
                        continue;
                    }
                    at++;
                    while (at < line.length() && line.charAt(at) != character)
                        at += line.charAt(at) == '\\' && character == '"' ? 2 : 1;
                } else if (character == '[' || character == '{') {
                    depth++;
                } else if (character == ']' || character == '}') {
                    depth--;
                }
                at++;
            }
            return new Continuation(text, Math.max(0, depth));
        }
    }

    /// Reads the lines one by one, keeping what is not yet given to a part.
    private static final class Reader {

        private final List<String> lines;
        private final List<Part> parts = new ArrayList<>();
        /// Comment lines not yet given to a part.
        private final List<String> pending = new ArrayList<>();
        /// Whether an empty line came before the pending comments, or before the next part.
        private boolean apart;
        /// The table of the last active header, which a setting below it belongs to.
        private String table = "";
        private @Nullable SettingBuilder setting;
        private @Nullable ElementBuilder element;

        Reader(List<String> lines) {
            this.lines = lines;
        }

        TomlConfigFileLayout read() {
            for (int i = 0; i < lines.size(); i++) i = take(i);
            finishSetting();
            finishElement();
            if (!pending.isEmpty()) {
                parts.add(new Part.Notes(Tuple.of(String.class, pending), apart, true));
            } else if (!parts.isEmpty() && parts.getLast() instanceof Part.Notes notes) {
                parts.set(parts.size() - 1, new Part.Notes(notes.lines(), notes.apart(), true));
            }
            return new TomlConfigFileLayout(Tuple.of(Part.class, parts));
        }

        /// Takes the line at `i`, and those its value continues on; returns the index of the last.
        private int take(int i) {
            String line = lines.get(i);
            if (setting != null && pending.isEmpty() && setting.continuesBeside(line)) {
                setting.addBeside(line);
                return i;
            }
            finishSetting();
            if (line.isBlank()) {
                if (element != null && (element.commented || !pending.isEmpty())) finishElement();
                if (!pending.isEmpty()) {
                    parts.add(new Part.Notes(Tuple.of(String.class, pending), apart, false));
                    pending.clear();
                }
                apart = true;
                return i;
            }
            var commentedOut = COMMENTED_OUT.matcher(line);
            boolean commented = commentedOut.matches();
            if (!commented && line.stripLeading().startsWith("#")) {
                pending.add(line);
                return i;
            }
            String code = commented ? line.substring(1 + commentedOut.group(1).length()) : line;
            String trimmed = code.strip();
            var arrayHeader = ARRAY_HEADER.matcher(trimmed);
            if (arrayHeader.matches()) {
                finishElement();
                element = new ElementBuilder(arrayHeader.group(1).replaceAll("\\s", ""), commented, taken(), apart);
                element.add(code, line);
                if (!commented) table = element.array;
                apart = false;
                return i;
            }
            var header = HEADER.matcher(trimmed);
            if (header.matches()) {
                finishElement();
                table = header.group(1).replaceAll("\\s", "");
                parts.add(new Part.Header(table, taken(), line, apart));
                apart = false;
                return i;
            }
            var key = KEY.matcher(trimmed);
            if (!key.matches()) {
                pending.add(line);
                return i;
            }
            if (element != null && element.commented && !commented) finishElement();
            if (element != null && !element.commented && commented) {
                // A key commented out inside an active array's table is a comment of that table.
                element.add(line, line);
                return i;
            }
            // The value, and the lines it continues on.
            List<String> value = new ArrayList<>(List.of(code));
            List<String> raw = new ArrayList<>(List.of(line));
            Continuation open = Continuation.after(code, Continuation.NONE);
            int last = i;
            while (open.isOpen() && last + 1 < lines.size()) {
                String next = lines.get(++last);
                String nextCode = commented ? uncommented(next) : next;
                value.add(nextCode);
                raw.add(next);
                open = Continuation.after(nextCode, open);
            }
            if (element != null) {
                for (String comment : taken()) element.add(comment, comment);
                for (int at = 0; at < value.size(); at++) element.add(value.get(at), raw.get(at));
            } else {
                String path = (table.isEmpty() ? "" : table + ".") + key.group(1).replaceAll("\\s", "");
                setting = new SettingBuilder(path, commented, taken(), value, raw, line.length() - code.length(), apart);
            }
            apart = false;
            return last;
        }

        /// The pending comments, which the part being read takes.
        private Tuple<String> taken() {
            Tuple<String> above = Tuple.of(String.class, pending);
            pending.clear();
            return above;
        }

        private void finishSetting() {
            if (setting != null) parts.add(setting.build());
            setting = null;
        }

        private void finishElement() {
            if (element != null) parts.add(element.build());
            element = null;
        }
    }

    private static final class SettingBuilder {
        private final String path;
        private final boolean commented;
        private final Tuple<String> above;
        private final boolean apart;
        private final List<String> code = new ArrayList<>();
        private final List<String> beside = new ArrayList<>();
        private final List<String> raw;
        private int column = -1;

        SettingBuilder(String path, boolean commented, Tuple<String> above, List<String> value, List<String> raw,
                       int shift, boolean apart) {
            this.path = path;
            this.commented = commented;
            this.above = above;
            this.apart = apart;
            this.raw = new ArrayList<>(raw);
            // Only a value on one line has a comment beside it; in a longer one, comments are part of the value.
            String first = value.getFirst();
            int comment = value.size() == 1 ? commentAt(first) : -1;
            if (comment >= 0) {
                code.add(first.substring(0, comment).stripTrailing());
                beside.add(first.substring(comment));
                column = comment + shift;
            } else if (value.size() == 1) {
                code.add(first.stripTrailing());
            } else {
                code.addAll(value);
            }
        }

        /// Whether `line` continues the comment beside the value: an indented comment line right
        /// below it.
        boolean continuesBeside(String line) {
            return column >= 0 && !line.isEmpty() && Character.isWhitespace(line.charAt(0))
                    && line.stripLeading().startsWith("#");
        }

        /// Adds a line of the comment beside the value.
        void addBeside(String line) {
            raw.add(line);
            beside.add(line);
        }

        Part.Setting build() {
            return new Part.Setting(path, commented, above, Tuple.of(String.class, code),
                    Tuple.of(String.class, beside), column, Tuple.of(String.class, raw), apart);
        }
    }

    private static final class ElementBuilder {
        private final String array;
        private final boolean commented;
        private final Tuple<String> above;
        private final boolean apart;
        private final List<String> lines = new ArrayList<>();
        private final List<String> raw = new ArrayList<>();

        ElementBuilder(String array, boolean commented, Tuple<String> above, boolean apart) {
            this.array = array;
            this.commented = commented;
            this.above = above;
            this.apart = apart;
        }

        void add(String line, String asWritten) {
            lines.add(line);
            raw.add(asWritten);
        }

        Part.Element build() {
            return new Part.Element(array, commented, above, Tuple.of(String.class, lines),
                    Tuple.of(String.class, raw), apart);
        }
    }
}
