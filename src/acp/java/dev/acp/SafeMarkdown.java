package dev.acp;

import java.util.Optional;

/// Markdown of the agent's, so written that an editor which renders it loads nothing: images and
/// HTML tags become plain text. The agent's sandbox may be cut off from the network, and the editor is
/// not: an image at `https://example.com/?<a secret>` would carry the secret out as the editor
/// loads it. Links stay, since they load nothing until the person follows one.
///
/// Three ways to make a character plain, by where it is:
///
/// - In text, it becomes an entity, such as `&lt;`. Not a `\` before it: where an editor makes a link of
///   an address in the text, the link can take the `\` with it.
/// - In code within a line that an editor may not read as code, an invisible character separates `<` or
///   `!` from what follows. That is harmless whether it is code or not.
/// - In code that every editor reads as code, nothing is changed.
///
/// A value: it takes the text in pieces, as the agent writes it, and each [#next] returns the text
/// that is certain so far. What may still become an image, a tag or code is held until it is known.
///
/// @param held            the text not yet passed on
/// @param position        where in the Markdown `held` begins
/// @param blocksAreCertain whether it is still certain which lines are in a fenced code block. In lists and
///                        quotes that depends on what is around them, so after such a fence it is not
record SafeMarkdown(String held, Position position, boolean blocksAreCertain) {

    private static final char INVISIBLE = '\u2060';
    private static final int LONGEST_ADDRESS = 2000;
    /// What an address may have in it to be passed on as a link in `<` and `>`: nothing that means
    /// something else in Markdown.
    private static final String ADDRESS_CHARACTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789:/?#&=%+-._~@,;$";

    /// What the lines since the last blank one leave open.
    ///
    /// @param codeIsUncertain whether something may have taken in a backtick, so that it is open which
    ///                        ones enclose code: a web address, or a `[` or `]`, as a link may begin or
    ///                        end there
    /// @param mayBeDefinition whether a line began with `[`. It may define the address of a link, and
    ///                        some editors let a definition go on over the first line of a code block
    /// @param endsWithBackslash whether the last line did, which lets a definition go on after a blank line
    private record Paragraph(boolean codeIsUncertain, boolean mayBeDefinition, boolean endsWithBackslash) {
        static final Paragraph NEW = new Paragraph(false, false, false);
        static final Paragraph UNKNOWN = new Paragraph(true, true, false);

        Paragraph withUncertainCode() { return new Paragraph(true, mayBeDefinition, endsWithBackslash); }

        Paragraph withBackslashAtEnd() { return new Paragraph(codeIsUncertain, mayBeDefinition, true); }

        Paragraph withLine(boolean beginsWithBracket) { return new Paragraph(codeIsUncertain, mayBeDefinition || beginsWithBracket, false); }

        Paragraph afterBlankLine() { return mayBeDefinition && endsWithBackslash ? UNKNOWN : NEW; }
    }

    private sealed interface Position {
        record LineStart(Paragraph paragraph) implements Position {}

        /// @param inAddress whether the word being written may be a web or mail address, which would
        ///                  take in backticks right behind it
        record InLine(Paragraph paragraph, boolean inAddress) implements Position {}

        /// In a fenced code block, whose last line has at least as many of the characters of the first.
        ///
        /// @param indent the spaces before its first line, at most three
        record InFence(char mark, int length, int indent, boolean atLineStart) implements Position {}

        /// The text was interrupted right before, perhaps within a row of backticks.
        record Resumed() implements Position {}
    }

    /// The text after a step, and what was passed on in it.
    record Step(SafeMarkdown after, String text) {}

    /// The beginning of a text.
    static SafeMarkdown empty() { return new SafeMarkdown("", new Position.LineStart(Paragraph.NEW), true); }

    /// A whole text.
    static String of(String text) {
        Step step = empty().next(text);
        return step.text() + step.after().interrupted().text();
    }

    /// The next piece of the text.
    Step next(String piece) { return new Pass(this, held + piece.replace("\r", ""), false).run(); }

    /// Passes on what is held, because nothing follows for now. If more does, no block in it is taken for code.
    Step interrupted() {
        return new Step(new SafeMarkdown("", new Position.Resumed(), false), new Pass(this, held, true).run().text());
    }

    /// One pass over a text, which stops where the text has to go on before it is clear what it is.
    private static final class Pass {
        private final String text;
        private final boolean nothingFollows;
        private final StringBuilder out = new StringBuilder();
        private int at;
        private Position position;
        private boolean blocksAreCertain;
        private boolean moreIsNeeded;

        Pass(SafeMarkdown before, String text, boolean nothingFollows) {
            this.text = text;
            this.nothingFollows = nothingFollows;
            this.position = before.position();
            this.blocksAreCertain = before.blocksAreCertain();
        }

        Step run() {
            while (!moreIsNeeded && at < text.length()) {
                switch (position) {
                    case Position.LineStart start -> readLineStart(start);
                    case Position.InLine line -> readInLine(line);
                    case Position.InFence fence -> readInFence(fence);
                    case Position.Resumed _ -> readResumed();
                }
            }
            return new Step(new SafeMarkdown(text.substring(at), position, blocksAreCertain), out.toString());
        }

        private void passUnchangedUntil(int end) {
            out.append(text, at, end);
            at = end;
        }

        private void passAsEntity() {
            char c = text.charAt(at++);
            out.append(c == '<' ? "&lt;" : "&#" + (int) c + ";");
        }

        private void waitForMore() { moreIsNeeded = true; }

        /// The end of this line, after its line break; empty while the line is not complete.
        private Optional<Integer> endOfLine() {
            int lineBreak = text.indexOf('\n', at);
            return lineBreak >= 0 ? Optional.of(lineBreak + 1) : nothingFollows ? Optional.of(text.length()) : Optional.empty();
        }

        private int endOfRow(int from) {
            int end = from;
            while (end < text.length() && text.charAt(end) == text.charAt(from)) end++;
            return end;
        }

        private void readResumed() {
            if (text.charAt(at) == '`') passAsEntity();
            else position = new Position.InLine(Paragraph.UNKNOWN, false);
        }

        private void readInFence(Position.InFence fence) {
            Optional<Integer> end = endOfLine();
            String line = text.substring(at, end.orElse(text.length()));
            if (fence.atLineStart()) {
                int indent = 0;
                while (indent < line.length() && line.charAt(indent) == ' ') indent++;
                // Only these may follow the last line's marks. An editor takes no other white space there.
                int endOfMarks = line.length();
                while (endOfMarks > indent && " \t\n".indexOf(line.charAt(endOfMarks - 1)) >= 0) endOfMarks--;
                String marks = line.substring(indent, endOfMarks);
                boolean mayBeLast = marks.chars().allMatch(c -> c == fence.mark());
                if (mayBeLast && end.isEmpty()) {
                    waitForMore();
                    return;
                }
                boolean enoughMarks = mayBeLast && marks.length() >= fence.length();
                // If the block is in a list, a line with less indentation ends both, and the last line may
                // have more. Whether it is in one depends on what is before.
                boolean dependsOnList = fence.indent() > 0 && !marks.isEmpty() && (indent < fence.indent() || (enoughMarks && indent > 3));
                if (dependsOnList) {
                    blocksAreCertain = false;
                    position = new Position.LineStart(Paragraph.UNKNOWN);
                    return;
                }
                if (enoughMarks && indent <= 3) {
                    passUnchangedUntil(end.orElseThrow());
                    position = new Position.LineStart(Paragraph.NEW);
                    return;
                }
            }
            passUnchangedUntil(end.orElse(text.length()));
            position = new Position.InFence(fence.mark(), fence.length(), fence.indent(), line.endsWith("\n"));
        }

        private void readLineStart(Position.LineStart start) {
            int first = at;
            while (first < text.length() && " \t>*+-.)0123456789".indexOf(text.charAt(first)) >= 0) first++;
            if (first == text.length() && !nothingFollows) {
                waitForMore();
                return;
            }
            boolean blankLine = first < text.length() && text.charAt(first) == '\n' && text.substring(at, first).chars().allMatch(c -> c == ' ' || c == '\t');
            if (blankLine) {
                passUnchangedUntil(first + 1);
                position = new Position.LineStart(start.paragraph().afterBlankLine());
                return;
            }
            boolean beginsWithBracket = first < text.length() && text.charAt(first) == '[' && text.substring(at, first).isBlank();
            if (first < text.length() && "`~".indexOf(text.charAt(first)) >= 0) {
                int afterMarks = endOfRow(first);
                if (afterMarks == text.length() && !nothingFollows) {
                    waitForMore();
                    return;
                }
                if (afterMarks - first >= 3) {
                    readPossibleFence(start, first, afterMarks);
                    return;
                }
            }
            position = new Position.InLine(start.paragraph().withLine(beginsWithBracket), false);
        }

        /// A line that begins with three or more marks, perhaps after spaces or the sign of a list or a quote.
        private void readPossibleFence(Position.LineStart start, int marks, int afterMarks) {
            Optional<Integer> end = endOfLine();
            if (end.isEmpty()) {
                waitForMore();
                return;
            }
            String behind = text.substring(afterMarks, end.get());
            // Every editor agrees on a fence after at most three spaces, whether a list goes on there or
            // not, unless one of these characters is behind it. Without its line break, the line may yet
            // go on with one.
            boolean certainlyAFence = marks - at <= 3 && text.substring(at, marks).chars().allMatch(c -> c == ' ') && behind.endsWith("\n") && behind.chars().noneMatch(c -> "`~|".indexOf(c) >= 0);
            if (certainlyAFence && blocksAreCertain && !start.paragraph().mayBeDefinition()) {
                position = new Position.InFence(text.charAt(marks), afterMarks - marks, marks - at, true);
                passUnchangedUntil(end.get());
            } else {
                blocksAreCertain = false;
                position = new Position.InLine(start.paragraph(), false);
            }
        }

        private void readInLine(Position.InLine line) {
            char c = text.charAt(at);
            if (c == '\n') {
                passUnchangedUntil(at + 1);
                position = new Position.LineStart(line.paragraph());
                return;
            }
            if (c == '`') {
                readBackticks(line);
                return;
            }
            if ("\\<!".indexOf(c) >= 0) {
                if (at + 1 < text.length()) readSpecial(line, c, text.charAt(at + 1));
                else if (nothingFollows) passAsEntity();
                else waitForMore();
                return;
            }
            position = new Position.InLine(c == '[' || c == ']' ? line.paragraph().withUncertainCode() : line.paragraph(),
                    !Character.isWhitespace(c) && (line.inAddress() || "/.@".indexOf(c) >= 0));
            passUnchangedUntil(at + 1);
        }

        private void readSpecial(Position.InLine line, char c, char next) {
            if (c == '<' && blocksAreCertain) {
                int end = endOfWebAddress();
                if (end == text.length() && !nothingFollows) {
                    waitForMore();
                    return;
                }
                if (end < text.length() && text.charAt(end) == '>' && text.substring(at + 1, end).contains("://")) {
                    passUnchangedUntil(end + 1);
                    return;
                }
            }
            if (c == '\\' && next == '\n') position = new Position.InLine(line.paragraph().withBackslashAtEnd(), false);
            if (c == '\\' && blocksAreCertain && "`<!\\".indexOf(next) >= 0) {
                // The `\` makes the next one plain text, as an entity does.
                at++;
                passAsEntity();
            } else if (beginsAnImageOrTag(c, next)) {
                if (c == '<') passAsEntity();
                else {
                    passUnchangedUntil(at + 1);
                    passAsEntity();
                }
            } else {
                passUnchangedUntil(at + 1);
            }
        }

        /// The end of what may be a link written as `<https://…>`, as far as it is known.
        private int endOfWebAddress() {
            int end = at + 1;
            while (end < text.length() && end - at <= LONGEST_ADDRESS && ADDRESS_CHARACTERS.indexOf(text.charAt(end)) >= 0) end++;
            String known = text.substring(at + 1, Math.min(end, at + 9));
            boolean canBeOne = "https://".startsWith(known) || "http://".startsWith(known) || known.startsWith("http://") || known.equals("https://");
            if (!canBeOne) return at + 1;
            return end;
        }

        private static boolean beginsAnImageOrTag(char c, char next) {
            return c == '!' ? next == '[' : c == '<' && (Character.isLetter(next) || "/!?".indexOf(next) >= 0);
        }

        /// Backticks: the code up to as many of them again on this line, or else plain text.
        private void readBackticks(Position.InLine line) {
            int code = endOfRow(at);
            int end = endOfLine().orElse(text.length());
            int close = code;
            int afterClose = code;
            while (close < end && !(text.charAt(close) == '`' && (afterClose = endOfRow(close)) - close == code - at))
                close = text.charAt(close) == '`' ? afterClose : close + 1;
            boolean mayGoOn = endOfLine().isEmpty() && (close >= end || afterClose == text.length());
            if ((code == text.length() && !nothingFollows) || mayGoOn) {
                waitForMore();
                return;
            }
            String content = text.substring(code, Math.max(code, Math.min(close, end)));
            if (close >= end) {
                // In uncertain blocks they may be a fence, which has to stay one for the code to be readable.
                if (blocksAreCertain) while (at < code) passAsEntity();
                else passUnchangedUntil(code);
                return;
            }
            // A `|` could be the border of a table's cell, which the code would not go past.
            boolean uncertain = line.paragraph().codeIsUncertain() || line.inAddress() || content.indexOf('|') >= 0;
            boolean certainlyCode = blocksAreCertain && !uncertain;
            out.append(text, at, code).append(certainlyCode ? content : separated(content)).append(text, close, afterClose);
            at = afterClose;
            position = new Position.InLine(uncertain || content.indexOf(']') >= 0 ? line.paragraph().withUncertainCode() : line.paragraph(), line.inAddress());
        }

        private static String separated(String code) {
            StringBuilder separated = new StringBuilder();
            for (int i = 0; i < code.length(); i++) {
                separated.append(code.charAt(i));
                if (i + 1 < code.length() && beginsAnImageOrTag(code.charAt(i), code.charAt(i + 1))) separated.append(INVISIBLE);
            }
            return separated.toString();
        }
    }
}
