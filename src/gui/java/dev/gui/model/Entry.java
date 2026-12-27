package dev.gui.model;

import java.util.Optional;
import java.util.UUID;

import sprouts.HasId;

/// One entry of a conversation with a genie: something the user wrote, something the genie
/// answered, a tool it used, a file it handed over, or a notice from the app.
///
/// @param id    stable while the entry changes, so the chat keeps one row per entry as an answer
///              streams in
/// @param kind  who or what the entry is from
/// @param title a short heading: the tool's name, the file's name, or nothing
/// @param text  the message, or what a tool does, in one short line, such as the command it runs
/// @param input for a tool, what it does as the genie wrote it, all of it, such as the whole
///              command; otherwise nothing
/// @param detail what a tool printed, or nothing
/// @param ref   pi's id for a tool call, which the call's result refers to; for a question of the
///              user's, pi's id for it, once known; or nothing
/// @param state whether it is still being written, done, or failed
/// @param expanded whether its detail, such as what a tool printed, is shown in the chat
/// @param beforeTools for an answer, whether the genie went on to use tools after it: it said what
///              it was doing, rather than answering
/// @param model for an answer, or a failed one, the model that wrote it, as the service names it,
///              such as `azure/gpt-6.1-sol`; otherwise, or when not known, nothing
/// @param notice for what the app says, what that is, which the chat words in the language Genies
///              speaks; otherwise nothing, and the entry says [#text]
public record Entry(
    UUID id,
    Kind kind,
    String title,
    String text,
    String input,
    String detail,
    String ref,
    State state,
    boolean expanded,
    boolean beforeTools,
    String model,
    Optional<Notice> notice,
    sprouts.Tuple<ChatAttachment> attachments
) implements HasId<UUID> {

    private static final sprouts.Tuple<ChatAttachment> NO_ATTACHMENTS = sprouts.Tuple.of(ChatAttachment.class);

    public enum Kind { YOU, GENIE, THINKING, TOOL, FILE, NOTICE }

    public enum State { WRITING, DONE, FAILED }

    /// What the app says, `notice`.
    public static Entry of(Notice notice) {
        return of(Kind.NOTICE, notice);
    }

    /// An entry of `kind` that the app words, as `notice` says, such as a file handed over.
    public static Entry of(Kind kind, Notice notice) {
        return new Entry(UUID.randomUUID(), kind, "", "", "", "", "", State.DONE, false, false, "", Optional.of(notice), NO_ATTACHMENTS);
    }

    /// What it says, in `lang`: its [#notice] in that language, or its [#text] as it was written.
    public String words(Lang lang) {
        return notice.map(it -> it.words(lang)).orElse(text);
    }

    public static Entry of(Kind kind, String text) {
        return new Entry(UUID.randomUUID(), kind, "", text, "", "", "", State.DONE, false, false, "", Optional.empty(), NO_ATTACHMENTS);
    }

    public Entry withTitle(String title)   { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }
    public Entry withText(String text)     { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }
    public Entry withInput(String input)   { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }
    public Entry withDetail(String detail) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }
    public Entry withRef(String ref)       { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }
    public Entry withState(State state)    { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }

    public Entry withExpanded(boolean expanded) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }

    public Entry withBeforeTools(boolean beforeTools) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }

    public Entry withNotice(Notice notice) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, Optional.of(notice), attachments); }

    public Entry withModel(String model) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, attachments); }

    public Entry withAttachments(sprouts.Tuple<ChatAttachment> files) { return new Entry(id, kind, title, text, input, detail, ref, state, expanded, beforeTools, model, notice, files); }

    /// What the chat says about the entry when the user points at it: for an answer, which model
    /// wrote it. Nothing when that is not known, so that nothing is shown.
    public String writtenBy(Lang lang) {
        return kind == Kind.GENIE && !model.isBlank() ? lang.CHAT().WRITTEN_BY(model) : "";
    }

    public boolean isWriting() { return state == State.WRITING; }

    public boolean isFailed() { return state == State.FAILED; }

    /// An answer the genie has started but not yet put a word into: it is thinking.
    public boolean isEmptyAnswer() { return kind == Kind.GENIE && text.isEmpty(); }
}
