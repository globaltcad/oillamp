package dev.gui.model;

import java.util.Objects;
import java.util.UUID;

import sprouts.HasId;
import sprouts.Tuple;

/// A file in a user's message. Only an [Image] has a raster preview; only a [Draft] holds the file bytes.
public sealed interface ChatAttachment {
    String name();

    record Image(String name, Tuple<Byte> preview) implements ChatAttachment {
        public Image {
            Objects.requireNonNull(name);
            if (preview.isEmpty()) throw new IllegalArgumentException("an image needs a preview");
        }
    }

    /// A file without a raster preview, even if its format is an image.
    record OtherFile(String name) implements ChatAttachment {
        public OtherFile { Objects.requireNonNull(name); }
    }

    public record Draft(UUID id, ChatAttachment attachment, Tuple<Byte> bytes, boolean clipboardImage) implements HasId<UUID> {
        public Draft { Objects.requireNonNull(bytes); }
    }
}
