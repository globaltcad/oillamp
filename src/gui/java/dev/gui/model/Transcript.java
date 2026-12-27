package dev.gui.model;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.gui.pi.PiEvent;

import sprouts.Tuple;

/// A conversation with one genie, as the chat shows it.
///
/// Every change is a method that returns a new transcript. [#hear(PiEvent)] is where pi's events
/// become entries: pieces of an answer are added to the answer being written, a tool's result
/// is filed with the tool call it belongs to, and a finished answer replaces its pieces with the
/// text pi recorded.
public record Transcript(Tuple<Entry> entries) {

    /// oillamp's answer when it cannot reach the model service, as `Egress` words it.
    private static final Pattern UNREACHABLE = Pattern.compile("502 oillamp: cannot reach the model service at (\\S+) — (.+)", Pattern.DOTALL);

    /// An error with an HTTP status first, as pi gives a model service's answer: `429 {...}`, `451: {...}`.
    private static final Pattern STATUS = Pattern.compile("(\\d{3}):? (.+)", Pattern.DOTALL);

    /// The message in a model service's JSON error, such as `{"message":"…","type":"…"}`.
    private static final Pattern MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    public static Transcript empty() { return new Transcript(Tuple.of(Entry.class)); }

    /// What the user wrote.
    public Transcript you(String text) { return add(Entry.of(Entry.Kind.YOU, text)); }

    public Transcript you(String text, String id, Tuple<ChatAttachment> attachments) {
        return add(Entry.of(Entry.Kind.YOU, text).withRef(id).withAttachments(attachments));
    }

    /// Something the app says, such as that a moment was saved.
    public Transcript notice(Notice notice) { return add(Entry.of(notice)); }

    /// Something that went wrong, said in the chat so the user sees it where they look.
    public Transcript problem(Notice problem) {
        return add(Entry.of(problem).withState(Entry.State.FAILED));
    }

    /// A file the genie handed over, which the user can save.
    public Transcript handedOver(Handout file) {
        return add(Entry.of(Entry.Kind.FILE, new Notice.HandedOver(file)).withTitle(file.name()));
    }

    /// A file the user gave the genie.
    public Transcript gave(String name) {
        return add(Entry.of(Entry.Kind.FILE, new Notice.Gave()).withTitle(name));
    }

    public Transcript hear(PiEvent event) {
        return switch (event) {
            case PiEvent.Said said -> {
                Transcript thought = doneThinking();
                yield
                    thought.answering()
                    .map(answer -> thought.replace(answer.withText(answer.text() + said.text())))
                    .orElseGet(() -> thought.add(answer(said.text())));
            }
            case PiEvent.Thinking thinking ->
                thinking()
                .map(thought -> replace(thought.withText(thought.text() + thinking.more())))
                // A start with nothing in it yet shows nothing: many models only say they
                // think, and some say so in the middle of an answer.
                .orElseGet(() ->
                    thinking.more().isEmpty()
                        ? this
                        : add(Entry.of(Entry.Kind.THINKING, thinking.more()).withState(Entry.State.WRITING))
                );
            case PiEvent.ToolStarted tool ->
                doneThinking()
                .withoutEmptyAnswers()
                .beforeTools()
                .add(
                    Entry.of(Entry.Kind.TOOL, tool.summary())
                    .withInput(tool.input())
                    .withTitle(tool.tool())
                    .withRef(tool.call())
                    .withState(Entry.State.WRITING)
                );
            case PiEvent.ToolFinished tool ->
                toolCall(tool.call())
                .map(call -> replace(
                    call.withDetail(tool.output())
                    .withState(tool.failed() ? Entry.State.FAILED : Entry.State.DONE)
                ))
                .orElse(this);
            // While its subagents work, the call's line counts them, and what it would print
            // lists them; the call's result then says how each one did.
            case PiEvent.Subagents subagents ->
                toolCall(subagents.call())
                .filter(Entry::isWriting)
                .map(call -> replace(call.withText(SubagentLinesUtil.line(subagents)).withDetail(SubagentLinesUtil.list(subagents))))
                .orElse(this);
            case PiEvent.Answered answered -> answered(answered);
            case PiEvent.Retrying retry -> {
                // One line counts the retries: the next one takes the place of the last.
                if (!entries.isEmpty() && entries.last().notice().orElse(null) instanceof Notice.TryingAgain(var why, int _, int _))
                    yield replace(entries.last().withNotice(new Notice.TryingAgain(why, retry.attempt(), retry.attempts())));
                // The failed answer before a retry said why already.
                boolean told = !entries.isEmpty() && entries.last().kind() == Entry.Kind.NOTICE && entries.last().isFailed();
                yield told ? notice(new Notice.TryingAgain(Optional.empty(), retry.attempt(), retry.attempts()))
                           : problem(new Notice.TryingAgain(Optional.of(explained(retry.reason(), "")), retry.attempt(), retry.attempts()));
            }
            case PiEvent.Settled _ -> settled();
            case PiEvent.Refused refused -> problem(new Notice.CouldNotTake(refused.reason()));
            case PiEvent.History history -> asksTheSame(history) ? learnIds(history) : replacedBy(history);
            case PiEvent.Opened _ -> this;
        };
    }

    /// Everything still being written is done: the genie stopped, or its sandbox went away. When
    /// the model did not answer after the last retry either, why it failed is the last thing said,
    /// not that it is asked again.
    public Transcript settled() {
        Tuple<Entry> said = doneThinking().withoutEmptyAnswers().entries;
        if (!said.isEmpty() && said.last().notice().orElse(null) instanceof Notice.TryingAgain(var why, int _, int _) && why.isEmpty())
            said = said.removeAt(said.size() - 1);
        return new Transcript(said.map(entry ->
            entry.isWriting() ? entry.withState(Entry.State.DONE) : entry
        ));
    }

    public boolean isEmpty() { return entries.isEmpty(); }

    /// Whether anything of the answer to the user's last message has come: a thought, a text or a
    /// tool call. That the model failed, and is asked again, is none of it.
    public boolean answerBegan() {
        for (int i = entries.size() - 1; i >= 0; i--)
            switch (entries.get(i).kind()) {
                case YOU -> { return false; }
                case GENIE, THINKING, TOOL -> { return true; }
                case FILE, NOTICE -> { }
            }
        return false;
    }

    /// The user asks `text` instead of their question `id`: what came after that question goes
    /// from the chat, since pi keeps it as a branch of its own, and the new question takes its
    /// place.
    public Transcript askedInstead(String id, String text) {
        for (int i = 0; i < entries.size(); i++)
            if (entries.get(i).kind() == Entry.Kind.YOU && entries.get(i).ref().equals(id))
                return new Transcript(entries.slice(0, i)).you(text);
        return this;
    }

    /// Replaces the chat with the conversation as pi has it: when the genie wakes, or the user
    /// opens another conversation, branch or conversation version.
    ///
    /// The chat matches its rows to entries by id. So that the rows above the first difference
    /// stay unchanged on screen, the entries before the first user message whose pi id or text
    /// differs are reused with their ids, tool and file rows included. That user message and
    /// everything after it are built from `history`. The last user message on either side is
    /// always rebuilt, because its reply may end at a different entry.
    private Transcript replacedBy(PiEvent.History history) {
        List<Integer> mine = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).kind() == Entry.Kind.YOU) mine.add(i);
        List<Integer> theirs = new ArrayList<>();
        for (int i = 0; i < history.lines().size(); i++) if (history.lines().get(i).fromUser()) theirs.add(i);
        int shared = 0;
        while (shared < Math.min(mine.size(), theirs.size()) - 1) {
            Entry asked = entries.get(mine.get(shared));
            PiEvent.History.Line line = history.lines().get(theirs.get(shared));
            if (
                !asked.ref().equals(line.id()) ||
                !asked.text().strip().equals(line.text().strip()) ||
                !asked.attachments().equals(line.attachments())
            ) break;
            shared++;
        }
        Transcript said = shared == 0 ? empty() : new Transcript(entries.slice(0, mine.get(shared)));
        for (int i = shared == 0 ? 0 : theirs.get(shared); i < history.lines().size(); i++) {
            PiEvent.History.Line line = history.lines().get(i);
            said = line.failed()
                ? said.failed(line.text(), line.model())
                : said.add(
                    Entry.of(line.fromUser() ? Entry.Kind.YOU : Entry.Kind.GENIE, line.text())
                    .withRef(line.id())
                    .withAttachments(line.attachments())
                    .withBeforeTools(line.usedTools())
                    .withModel(line.model())
                );
        }
        return said;
    }

    /// pi's ids for the user's questions, learnt from what pi sent after an answer. The chat
    /// shows more than pi sends, such as the tools used, so it is never replaced then; it only
    /// learns the ids when it shows the same questions.
    public Transcript learn(PiEvent.History history) {
        return asksTheSame(history) ? learnIds(history) : this;
    }

    /// Whether the chat already shows the conversation pi sent, question for question. It then
    /// shows more than pi sends, such as the tools used and the files handed over, and is kept.
    private boolean asksTheSame(PiEvent.History history) {
        var mine = entries.stream().filter(entry -> entry.kind() == Entry.Kind.YOU).toList();
        var theirs = history.lines().stream().filter(PiEvent.History.Line::fromUser).toList();
        if (mine.size() != theirs.size()) return false;
        for (int i = 0; i < mine.size(); i++) {
            var entry = mine.get(i);
            var line = theirs.get(i);
            if (!entry.text().strip().equals(line.text().strip()) || (!entry.ref().isEmpty() && !entry.ref().equals(line.id()))) return false;
        }
        return true;
    }

    /// pi's ids for the user's questions, which the chat learns after they were sent, so that
    /// each can be asked differently later.
    private Transcript learnIds(PiEvent.History history) {
        Iterator<PiEvent.History.Line> asked = history.lines().stream().filter(PiEvent.History.Line::fromUser).iterator();
        return new Transcript(entries.map(entry -> {
            if (entry.kind() != Entry.Kind.YOU) return entry;
            var line = asked.next();
            return entry.withRef(line.id()).withAttachments(line.attachments());
        }));
    }

    private Transcript answered(PiEvent.Answered answered) {
        Transcript result =
            doneThinking().answering()
            .map(answer ->
                answered.text().isEmpty()
                    ? doneThinking()
                    : doneThinking().replace(answer.withText(answered.text()).withModel(answered.model()))
            )
            .orElseGet(() ->
                answered.text().isEmpty()
                    ? doneThinking()
                    : doneThinking().add(Entry.of(Entry.Kind.GENIE, answered.text()).withModel(answered.model()))
            );
        result = result.withoutEmptyAnswers();
        result = new Transcript(result.entries.map(entry ->
            entry.kind() == Entry.Kind.GENIE && entry.isWriting() ? entry.withState(Entry.State.DONE) : entry
        ));
        return answered.failed().isEmpty() ? result : result.failed(answered.failed(), answered.model());
    }

    /// The model could not answer, and gave `error`: a problem, said plainly, or a notice when the
    /// genie was stopped, which is no problem.
    ///
    /// @param model the model that was asked, or empty when not known
    private Transcript failed(String error, String model) {
        String stripped = error.strip().toLowerCase(Locale.ROOT);
        // pi says "aborted"; oillamp says "the answer was stopped" when pi said nothing.
        return stripped.endsWith("aborted") || stripped.endsWith("aborted.") || stripped.equals("the answer was stopped")
            ? notice(new Notice.Stopped())
            : failedAgain(explained(error, model)) ? this
            : problem(explained(error, model));
    }

    /// Whether the last retry failed for `why`, just as the answer before it did, which the chat
    /// says already.
    private boolean failedAgain(Notice why) {
        if (entries.isEmpty() || !(entries.last().notice().orElse(null) instanceof Notice.TryingAgain(var before, int _, int _))) return false;
        if (before.isPresent()) return before.get().equals(why);
        return entries.size() > 1 && entries.get(entries.size() - 2).notice().filter(why::equals).isPresent();
    }

    /// Why the model could not answer, said plainly. `error` is what pi got: oillamp's answer
    /// when it could not pass the request on, the SDK's word for a broken connection, or the
    /// model service's status and message. A request the service refused names the model it was
    /// for, when `model` says which: the same request may well suit another model.
    private static Notice explained(String error, String model) {
        String raw = error.strip();
        Matcher unreachable = UNREACHABLE.matcher(raw);
        if (unreachable.matches()) return new Notice.ModelServiceUnreachable(unreachable.group(1), unreachable.group(2).strip());
        if (raw.equals("Connection error.")) return new Notice.ConnectionBrokeOff();
        Matcher status = STATUS.matcher(raw);
        if (!status.matches()) return new Notice.ModelCouldNotAnswer(raw);
        int code = Integer.parseInt(status.group(1));
        String said = status.group(2).strip();
        Matcher message = MESSAGE.matcher(said);
        if (message.find()) said = message.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
        // oillamp says plainly already what it refused, ending as a sentence, so more can follow it.
        if (said.startsWith("oillamp:")) return new Notice.Said(said.matches("(?s).*[.!?]") ? said : said + ".");
        return new Notice.ModelServiceRefused(code, model, said);
    }

    /// The genie goes on to use a tool, so its last answer since the user wrote said what it does.
    private Transcript beforeTools() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (entry.kind() == Entry.Kind.YOU) break;
            if (entry.kind() == Entry.Kind.GENIE) return entry.beforeTools() ? this : replace(entry.withBeforeTools(true));
        }
        return this;
    }

    private static Entry answer(String text) {
        return Entry.of(Entry.Kind.GENIE, text).withState(Entry.State.WRITING);
    }

    /// The answer the genie is writing in this turn, since the user last wrote: the one more
    /// text goes into, even when a thought or a tool call came after it. Some models start a
    /// thought in the middle of their text, and the answer must not break in two there.
    private Optional<Entry> answering() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (entry.kind() == Entry.Kind.YOU) break;
            if (entry.kind() == Entry.Kind.GENIE && entry.isWriting()) return Optional.of(entry);
        }
        return Optional.empty();
    }

    /// The genie's thoughts being written now: the last entry, if it is that.
    private Optional<Entry> thinking() {
        if (entries.isEmpty()) return Optional.empty();
        Entry last = entries.last();
        return last.kind() == Entry.Kind.THINKING && last.isWriting() ? Optional.of(last) : Optional.empty();
    }

    /// The genie stopped thinking, because it began to answer or to use a tool. Thoughts it did
    /// not share leave nothing behind.
    private Transcript doneThinking() {
        return
            thinking()
            .map(thought ->
                thought.text().isBlank()
                    ? new Transcript(entries.removeAt(entries.size() - 1))
                    : replace(thought.withState(Entry.State.DONE))
            )
            .orElse(this);
    }

    private Optional<Entry> toolCall(String ref) {
        for (Entry entry : entries)
            if (entry.kind() == Entry.Kind.TOOL && entry.ref().equals(ref)) return Optional.of(entry);
        return Optional.empty();
    }

    private Transcript withoutEmptyAnswers() {
        return new Transcript(entries.removeIf(entry -> entry.isEmptyAnswer() && entry.isWriting()));
    }

    private Transcript add(Entry entry) { return new Transcript(entries.add(entry)); }

    /// Replaces one entry in place. The chat redraws only that entry's row, which matters while
    /// an answer streams in, piece by piece.
    private Transcript replace(Entry changed) {
        for (int i = entries.size() - 1; i >= 0; i--)
            if (entries.get(i).id().equals(changed.id())) return new Transcript(entries.setAt(i, changed));
        return this;
    }
}
