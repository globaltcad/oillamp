package dev.lamp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.LampConversation;
import dev.cli.LampMessage;
import dev.cli.LampToolCall;

/// The conversations this process has read from pi's session files, so that a file that has not
/// changed is not read again. A file with pictures has many megabytes, and the devices of a person ask
/// for the list of conversations every few seconds.
///
/// What was read is used again only while the file at the same path is in the same [State]. The state is
/// looked at before and after reading, so a file that changes meanwhile is not kept as complete.
/// A changed file is read by [InternalAgentHomeUtil], which follows no link, so the worst the agent
/// can do with a link is to make this read again, or find nothing.
///
/// Conversations are immutable, so every caller gets the same one. What is kept is limited in size. When
/// it is full, a conversation that is not in it yet is read each time, rather than taking the place of
/// another: a list reads all of them in turn, and each would push out the one that is needed next.
/// Files that are gone are forgotten when their lamp is listed, and those nobody asked for in a while
/// when any lamp is.
final class InternalConversationCache {

    private static final Logger LOG = LoggerFactory.getLogger(InternalConversationCache.class);

    /// How old the last change of a file has to be before what was read is kept. The time of a change
    /// is only as exact as the file system's clock, so two changes shortly after each other can have the
    /// same time, and when the size is the same too, the second would go unnoticed. Some file systems
    /// count in steps of two seconds.
    private static final Duration SETTLED = Duration.ofSeconds(3);
    /// How long a conversation stays that nobody asks for.
    private static final Duration UNUSED = Duration.ofMinutes(10);
    /// The most characters kept, over all conversations: a twelfth of what this process may use, as a
    /// character takes up to two bytes, and at most 64 million.
    private static final long MOST_CHARACTERS = Math.min(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 12);

    /// What tells one state of a file from another.
    ///
    /// @param inode   differs for a file put in the place of another
    /// @param changed the time of the last change of the file's content or properties. Unlike
    ///                `modified`, no program can set it, so it tells also when the agent gives a file
    ///                its old modification time back
    private record State(long device, long inode, long size, FileTime modified, FileTime changed) {}

    private record Key(Path home, Path file) {}

    /// @param conversation empty for a file that holds none
    /// @param characters   about how much it takes
    private record Kept(State state, Optional<LampConversation> conversation, long characters, Instant used) {}

    private final Map<Key, Kept> kept = new HashMap<>();
    private long characters;

    /// The conversations in `files`, in their order, without those that cannot be read.
    ///
    /// @param home  the agent's home
    /// @param files every file pi may keep a conversation in, relative to `home`
    List<LampConversation> all(Path home, List<Path> files) {
        forget(home, new HashSet<>(files));
        return files.stream().map(file -> conversation(home, file)).flatMap(Optional::stream).toList();
    }

    private Optional<LampConversation> conversation(Path home, Path file) {
        Key key = new Key(home, file);
        Optional<State> before = stateOf(home.resolve(file));
        Optional<Kept> known = before.flatMap(state -> known(key, state));
        if (known.isPresent()) return known.get().conversation();

        Optional<LampConversation> read;
        try {
            read = InternalAgentHomeUtil.readLines(home, file, Lamp.LARGEST_CONVERSATION, lines -> InternalPiSessionFileUtil.parse(file.toString(), lines));
        } catch (IOException unreadable) {
            // Being written, or gone since it was listed: left out until the next look.
            LOG.debug("Left out the conversation {}, which could not be read", file, unreadable);
            return Optional.empty();
        }
        Instant now = Instant.now();
        if (before.isPresent() && before.equals(stateOf(home.resolve(file))) && isSettled(before.get(), now))
            keep(key, new Kept(before.get(), read, read.map(InternalConversationCache::charactersOf).orElse(0L), now));
        return read;
    }

    private static boolean isSettled(State state, Instant now) {
        Instant latest = now.minus(SETTLED);
        return state.modified().toInstant().isBefore(latest) && state.changed().toInstant().isBefore(latest);
    }

    /// The state of the plain file at `path`; empty when there is none, or the system does not tell
    /// all of it, and the file is then read each time.
    private static Optional<State> stateOf(Path path) {
        try {
            Map<String, Object> found = Files.readAttributes(path, "unix:dev,ino,size,lastModifiedTime,ctime,isRegularFile", LinkOption.NOFOLLOW_LINKS);
            return Boolean.TRUE.equals(found.get("isRegularFile")) && found.get("dev") instanceof Long device && found.get("ino") instanceof Long inode
                    && found.get("size") instanceof Long size && found.get("lastModifiedTime") instanceof FileTime modified
                    && found.get("ctime") instanceof FileTime changed
                    ? Optional.of(new State(device, inode, size, modified, changed)) : Optional.empty();
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    private synchronized Optional<Kept> known(Key key, State state) {
        Kept found = kept.get(key);
        if (found == null) return Optional.empty();
        if (!found.state().equals(state)) {
            drop(key);
            return Optional.empty();
        }
        kept.put(key, new Kept(found.state(), found.conversation(), found.characters(), Instant.now()));
        return Optional.of(found);
    }

    private synchronized void keep(Key key, Kept read) {
        drop(key);
        if (characters + read.characters() > MOST_CHARACTERS) return;
        kept.put(key, read);
        characters += read.characters();
    }

    private synchronized void forget(Path home, Set<Path> files) {
        Instant unused = Instant.now().minus(UNUSED);
        for (Map.Entry<Key, Kept> entry : List.copyOf(kept.entrySet())) {
            Key key = entry.getKey();
            if (key.home().equals(home) ? !files.contains(key.file()) : entry.getValue().used().isBefore(unused)) drop(key);
        }
    }

    private synchronized void drop(Key key) {
        Kept dropped = kept.remove(key);
        if (dropped != null) characters -= dropped.characters();
    }

    /// About how many characters `conversation` takes: its texts, and a little for each message.
    private static long charactersOf(LampConversation conversation) {
        final int PER_MESSAGE = 300;
        long sum = PER_MESSAGE;
        Optional<String> before = Optional.empty();
        for (LampConversation.Entry entry : conversation.entries()) {
            sum += PER_MESSAGE + switch (entry.message()) {
                case LampMessage.ToAgent toAgent -> toAgent.text().length() + (long) PER_MESSAGE * toAgent.files().size();
                case LampMessage.FromAgent fromAgent -> {
                    long said = (long) fromAgent.text().length() + fromAgent.reasoning().length();
                    for (LampToolCall call : fromAgent.toolCalls()) said += PER_MESSAGE + call.argumentsJson().length();
                    yield said;
                }
                case LampMessage.ToolResult result -> result.text().length() + (long) PER_MESSAGE * result.files().size();
            };
            // Messages between two changes of the state share its text.
            if (!entry.state().equals(before)) sum += entry.state().map(String::length).orElse(0);
            before = entry.state();
        }
        return sum;
    }
}
