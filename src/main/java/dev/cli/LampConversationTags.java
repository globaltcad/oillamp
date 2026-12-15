package dev.cli;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

import sprouts.Tuple;

/// What a conversation is, in pairs of a key and a value that whoever starts it gives it, such as
/// `source` `chat` and `client` `natter`. They say where the conversation comes from, so that a client
/// can tell a person's chats from those that a schedule or a gateway to another messaging service
/// started, and show each where it belongs.
///
/// Any key may be used. A few are known to every client, and their values make the categories that
/// clients rely on: [#SOURCE], [#CLIENT] and [#CHANNEL]. Every other key is the client's own.
///
/// A conversation's tags are given when it starts ([LampPrompt#withConversationTags]), and stay with
/// it for its life, across sessions, snapshots and new names.
///
/// @param all the tags, ordered by their keys
public record LampConversationTags(Tuple<Tag> all) {

    /// One tag: a key and its value.
    ///
    /// @param key   1 to [#LONGEST_KEY] characters of `a`–`z`, `0`–`9`, `.`, `_` and `-`, beginning
    ///              with a letter
    /// @param value 1 to [#LONGEST_VALUE] characters, none of them a control character
    public record Tag(String key, String value) {
        /// @throws IllegalArgumentException when the key or the value breaks these rules
        public Tag {
            if (!KEY.matcher(key).matches())
                throw new IllegalArgumentException("the tag key \"" + key + "\" is not 1 to " + LONGEST_KEY
                        + " characters of a-z, 0-9, '.', '_' and '-' that begin with a letter");
            if (value.isEmpty() || value.length() > LONGEST_VALUE || value.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("the value of the tag \"" + key + "\" is not 1 to " + LONGEST_VALUE
                        + " characters without control characters");
        }
    }

    /// The most tags a conversation can have.
    public static final int MOST_TAGS = 16;
    /// The longest key, in characters.
    public static final int LONGEST_KEY = 64;
    /// The longest value, in characters.
    public static final int LONGEST_VALUE = 256;

    /// What kind of conversation it is: one of the `SOURCE_…` values, or another that a client that
    /// does not know it takes for "something else".
    public static final String SOURCE = "source";
    /// The program that started the conversation, under a short name of its own, such as `natter`,
    /// `genies` or `signal-gateway`.
    public static final String CLIENT = "client";
    /// For a conversation from a [gateway][#SOURCE_GATEWAY]: the service it comes from, such as
    /// `whatsapp`, `signal`, `discord` or `email`.
    public static final String CHANNEL = "channel";

    /// A person writes with the agent in a chat app.
    public static final String SOURCE_CHAT = "chat";
    /// A gateway brings in a conversation from another messaging service, which [#CHANNEL] names.
    public static final String SOURCE_GATEWAY = "gateway";
    /// The agent began it by itself, at a set time, as a [job][LampJob] does.
    public static final String SOURCE_SCHEDULE = "schedule";

    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9._-]{0," + (LONGEST_KEY - 1) + "}");

    /// @throws IllegalArgumentException when there are more than [#MOST_TAGS] tags, or two with the same key
    public LampConversationTags {
        if (all.size() > MOST_TAGS) throw new IllegalArgumentException("a conversation can have at most " + MOST_TAGS + " tags, not " + all.size());
        if (all.stream().map(Tag::key).distinct().count() != all.size()) throw new IllegalArgumentException("two tags have the same key");
        all = all.sort((a, b) -> a.key().compareTo(b.key()));
    }

    /// The tags in `tags`. A key is 1 to [#LONGEST_KEY] characters of `a`–`z`, `0`–`9`, `.`, `_` and
    /// `-`, and begins with a letter. A value is 1 to [#LONGEST_VALUE] characters, none of them a
    /// control character.
    ///
    /// @throws IllegalArgumentException when they break these rules, or are more than [#MOST_TAGS]
    public static LampConversationTags of(Map<String, String> tags) {
        if (tags.size() > MOST_TAGS) throw new IllegalArgumentException("a conversation can have at most " + MOST_TAGS + " tags, not " + tags.size());
        Tuple<Tag> all = Tuple.of(Tag.class);
        for (Map.Entry<String, String> tag : tags.entrySet()) all = all.add(new Tag(tag.getKey(), tag.getValue()));
        return new LampConversationTags(all);
    }

    /// No tags.
    public static LampConversationTags none() { return new LampConversationTags(Tuple.of(Tag.class)); }

    /// The value of the tag `key`, if the conversation has it.
    public Optional<String> get(String key) { return all.stream().filter(tag -> tag.key().equals(key)).map(Tag::value).findFirst(); }

    /// The tags as a map from each key to its value, ordered by the keys.
    public Map<String, String> asMap() {
        Map<String, String> map = new TreeMap<>();
        for (Tag tag : all) map.put(tag.key(), tag.value());
        return Collections.unmodifiableMap(map);
    }

    /// Whether there are none.
    public boolean isEmpty() { return all.isEmpty(); }

    /// These tags with `value` for `key`, in place of the value it had.
    ///
    /// @throws IllegalArgumentException when the tag breaks the rules of [#of]
    public LampConversationTags with(String key, String value) {
        return new LampConversationTags(all.removeIf(tag -> tag.key().equals(key)).add(new Tag(key, value)));
    }
}
