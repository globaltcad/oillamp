package dev.cli;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sprouts.Tuple;

/// One conversation the agent had, as pi keeps it in the agent's home.
///
/// A conversation is a tree of messages: every message names the one before it. Most of the time
/// that makes a line, a message to the agent, its answer and the next message. Sending something
/// else instead of an earlier message starts a second line from the same message, and both are
/// kept. The conversation stands at its [leaf][#leaf()]: the message written last.
///
/// @param id       pi's id for it
/// @param name     the name it was given, such as `run-12 (job-3)`, or empty
/// @param file     where pi keeps it, relative to the agent's home
/// @param started  when pi started it
/// @param modified when its last entry was written
/// @param key      the key a client gave it when it started it ([LampPrompt#withConversationKey])
/// @param tags     what it is, as whoever started it said ([LampPrompt#withConversationTags]). A job's
///                 conversation has [source][LampConversationTags#SOURCE]
///                 [schedule][LampConversationTags#SOURCE_SCHEDULE], also one from before tags existed
/// @param entries  every message, in the order pi wrote them
/// @param job      the job whose run had this conversation, such as `job-3`; empty for one someone
///                 prompted. It stays when the conversation is given another name
public record LampConversation(
    LampId.Conversation.Full id,
    String name,
    String file,
    Instant started,
    Instant modified,
    Optional<LampId.ConversationKey> key,
    LampConversationTags tags,
    Tuple<Entry> entries,
    Optional<LampId.Job> job
) {
    public LampConversation {
        if (job.isPresent() && tags.get(LampConversationTags.SOURCE).isEmpty())
            tags = tags.with(LampConversationTags.SOURCE, LampConversationTags.SOURCE_SCHEDULE);
    }

    /// The longest name a conversation can be given, in characters.
    public static final int LONGEST_NAME = 200;
    /// The longest title made from a conversation's first message.
    private static final int LONGEST_TITLE_FROM_A_MESSAGE = 60;

    /// How the engine names a job run's conversation. Written out, because this package must
    /// not depend on the engine.
    private static final Pattern JOB_RUN_NAME = Pattern.compile("run-\\d+ \\((job-\\d+)\\)");

    /// A conversation with the name it began with. The engine names a job's conversation after the
    /// run and the job, `run-12 (job-3)`, and pi's file keeps nothing else that says so, so `job` is
    /// read from that name.
    public LampConversation(LampId.Conversation.Full id, String name, String file, Instant started, Instant modified,
                            Optional<LampId.ConversationKey> key, Tuple<Entry> entries) {
        this(id, name, file, started, modified, key, LampConversationTags.none(), entries);
    }

    public LampConversation(LampId.Conversation.Full id, String name, String file, Instant started, Instant modified,
                            Optional<LampId.ConversationKey> key, LampConversationTags tags, Tuple<Entry> entries) {
        this(id, name, file, started, modified, key, tags, entries, jobIn(name));
    }

    private static Optional<LampId.Job> jobIn(String name) {
        Matcher named = JOB_RUN_NAME.matcher(name);
        return named.matches() ? Optional.of(new LampId.Job(named.group(1))) : Optional.empty();
    }

    /// This conversation with another name. A job's conversation still belongs to its job.
    public LampConversation withName(String name) {
        return new LampConversation(id, name, file, started, modified, key, tags, entries, job);
    }

    /// One message, where it stands in the conversation's tree.
    ///
    /// @param parent the message before it; empty for the first. Messages with the same parent are
    ///               where the conversation forks
    /// @param at     when pi wrote it
    /// @param state  the conversation's shared state at this message, as JSON text: the last change
    ///               before it on its line, or, for a message that ends its line, the last change at
    ///               all, such as one the agent made just before its run failed. Empty when the line
    ///               never had any. The JSON value `null` is a state
    public record Entry(LampMessage message, Optional<LampId.Message> parent, Instant at, Optional<String> state) {
        public LampId.Message id() { return message.id(); }
    }

    /// How the conversation is shown: its name, or its first message to the agent.
    public String title() {
        if (!name.isBlank()) return oneLine(name, LONGEST_NAME);
        for (Entry entry : entries)
            if (entry.message() instanceof LampMessage.ToAgent toAgent) return oneLine(toAgent.text().isBlank() ? toAgent.files().first().name() : toAgent.text(), LONGEST_TITLE_FROM_A_MESSAGE);
        return "New conversation";
    }

    /// The message it stands at: the last one written. Empty for a conversation with none.
    public Optional<LampId.Message> leaf() {
        return entries.isEmpty() ? Optional.empty() : Optional.of(entries.last().id());
    }

    public Optional<Entry> entry(LampId.Message id) {
        return entries.stream().filter(entry -> entry.id().equals(id)).findFirst();
    }

    /// The line the conversation stands on: every message from the first to the leaf.
    public Tuple<Entry> line() {
        return leaf().map(this::lineTo).orElse(Tuple.of(Entry.class));
    }

    /// Every message from the first up to and including `id`. Empty when there is no such message.
    public Tuple<Entry> lineTo(LampId.Message id) {
        Map<LampId.Message, Entry> byId = new HashMap<>();
        for (Entry entry : entries) byId.put(entry.id(), entry);
        List<Entry> line = new ArrayList<>();
        Set<LampId.Message> seen = new HashSet<>();
        for (Entry at = byId.get(id); at != null && seen.add(at.id()); at = at.parent().map(byId::get).orElse(null))
            line.add(at);
        return Tuple.of(Entry.class, line.reversed());
    }

    /// The messages that follow `id` directly: one, or several where the conversation forks.
    public Tuple<Entry> children(LampId.Message id) {
        return entries.retainIf(entry -> entry.parent().filter(id::equals).isPresent());
    }

    /// The messages that begin the conversation: one, or several where it was started again
    /// instead of its first message.
    public Tuple<Entry> roots() {
        return entries.retainIf(entry -> entry.parent().isEmpty());
    }

    /// The messages of the line the conversation stands on, as a transcript.
    public LampTranscript transcript() {
        return leaf().map(this::transcriptTo).orElse(LampTranscript.of());
    }

    /// The messages from the first up to and including `id`, as a transcript; empty when there is
    /// no such message. Lenient, as the agent writes the file: a tool result that answers no call
    /// before it, and a tool call with the id of one before it, are left out.
    public LampTranscript transcriptTo(LampId.Message id) {
        List<LampMessage> messages = new ArrayList<>();
        Set<LampId.ToolCall> calls = new HashSet<>();
        Set<LampId.ToolCall> answered = new HashSet<>();
        for (Entry entry : lineTo(id)) {
            switch (entry.message()) {
                case LampMessage.ToAgent _ -> { }
                case LampMessage.FromAgent fromAgent -> {
                    if (fromAgent.toolCalls().stream().anyMatch(call -> calls.contains(call.id()))) continue;
                    fromAgent.toolCalls().forEach(call -> calls.add(call.id()));
                }
                case LampMessage.ToolResult result -> {
                    if (!calls.contains(result.toolCallId()) || !answered.add(result.toolCallId())) continue;
                }
            }
            messages.add(entry.message());
        }
        return new LampTranscript(Tuple.of(LampMessage.class, messages));
    }

    /// The first eighteen characters of [#id()], which is how oillamp shows a conversation.
    /// pi's ids begin with the time, so a shorter beginning is not always unique.
    public String shortId() { return id.value().substring(0, Math.min(18, id.value().length())); }

    private static String oneLine(String text, int longest) {
        String line = text.strip().replaceAll("\\s+", " ");
        return line.length() <= longest ? line : line.substring(0, longest - 1) + "…";
    }
}
