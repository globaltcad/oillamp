package dev.oillamp;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import dev.lamp.Lamp;
import dev.lamp.LampConversation;

/// Finds a conversation by what someone typed on the command line: its whole id, or a beginning
/// of it of at least four characters that no other conversation's id has, as `oillamp
/// conversations` shows them shortened.
final class ConversationLookupUtil {

    private ConversationLookupUtil() {}

    static Optional<LampConversation> byIdOrItsStart(Path lamp, String typed) {
        String wanted = typed.strip();
        if (wanted.length() < 4) return Optional.empty();
        List<LampConversation> matching = Lamp.conversations(lamp).stream()
                .filter(conversation -> conversation.id().value().startsWith(wanted)).toList();
        return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
    }
}
