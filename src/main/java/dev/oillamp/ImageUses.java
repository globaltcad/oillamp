package dev.oillamp;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import sprouts.Association;
import sprouts.Tuple;

/// Which lamps use which sandbox image, and the rules for when an image is no longer needed.
///
/// Lamps with the same settings share an image, so a lamp that moves to another image may leave
/// one behind that others still need. This names every lamp that uses an image rather than
/// counting them: a count that is wrong once, after a crash or an `rm -rf` of a lamp, stays wrong,
/// while a name can be looked up and corrected.
///
/// The methods here decide; [ImageBook] reads and writes the file, and removes the images.
record ImageUses(Tuple<Image> images) {

    /// The layout of the file this build writes and understands.
    static final int SCHEMA_VERSION = 1;

    /// The first field of the file, for a person who finds it.
    private static final String ABOUT = "Written by oillamp: its sandbox images in podman, and the lamps that use "
            + "each. oillamp removes an image listed here once no lamp is listed for it, and never one that is not listed. "
            + "An image marked otherLampsMayUseIt was there before this record, and is left for you to remove. If you "
            + "delete this file, that applies to the images there are now.";

    /// A recorded image, and the lamps that use it: none, once the last has moved on.
    ///
    /// @param otherLampsMayUseIt whether the image was there before it was recorded, so that lamps
    ///                           that are not recorded may need it
    record Image(ImageTag tag, Tuple<LampUse> lamps, boolean otherLampsMayUseIt) {

        Image without(Predicate<LampUse> leaving) {
            return new Image(tag, lamps.removeIf(leaving), otherLampsMayUseIt);
        }
    }

    /// One lamp's use of an image.
    ///
    /// @param lamp           the lamp's directory
    /// @param agentId        the lamp's id, which tells it from a later lamp in the same directory
    /// @param deviceAndInode the numbers of the directory, by which the lamp is known again after it
    ///                       was moved. The id is not enough for that, because a copy has the same.
    record LampUse(Path lamp, AgentId agentId, Optional<String> deviceAndInode) {
        LampUse {
            if (!lamp.isAbsolute())
                throw new IllegalArgumentException("A lamp's directory is an absolute path, not: '" + lamp + "'");
        }

        /// Whether the same lamp made this use, in this directory or before it was moved here.
        boolean isBySameLampAs(LampUse other) {
            return agentId.equals(other.agentId)
                    && (lamp.equals(other.lamp) || isInSameDirectoryAs(other.deviceAndInode));
        }

        boolean isInSameDirectoryAs(Optional<String> otherDeviceAndInode) {
            return deviceAndInode.isPresent() && deviceAndInode.equals(otherDeviceAndInode);
        }
    }

    static ImageUses none() { return new ImageUses(Tuple.of(Image.class)); }

    /// Records that a lamp uses an image, beside any it used before. The earlier ones stay until
    /// [#settledOn], because a start or an update that fails leaves the lamp on them.
    ImageUses with(ImageTag tag, LampUse use) {
        Image image = find(tag).orElse(new Image(tag, Tuple.of(LampUse.class), false))
                .without(known -> known.agentId().equals(use.agentId()) && known.lamp().equals(use.lamp()));
        return withInsteadOf(new Image(tag, image.lamps().add(use), image.otherLampsMayUseIt()));
    }

    /// Records whether lamps that are not recorded may use an image.
    ImageUses withOtherLampsPossible(ImageTag tag, boolean otherLampsMayUseIt) {
        return withInsteadOf(new Image(tag, find(tag).map(Image::lamps).orElse(Tuple.of(LampUse.class)),
                otherLampsMayUseIt));
    }

    private ImageUses withInsteadOf(Image image) {
        return new ImageUses(without(image.tag()).images().add(image));
    }

    Optional<Image> find(ImageTag tag) {
        return images.stream().filter(image -> image.tag().equals(tag)).findFirst();
    }

    /// Records that a lamp uses this image and no other.
    ImageUses settledOn(ImageTag tag, LampUse use) {
        return without(use::isBySameLampAs).with(tag, use);
    }

    /// Forgets some uses. The images stay recorded, so that they can be removed.
    ImageUses without(Predicate<LampUse> leaving) {
        return new ImageUses(images.map(image -> image.without(leaving)));
    }

    /// Forgets an image, once it is gone.
    ImageUses without(ImageTag tag) {
        return new ImageUses(images.removeIf(image -> image.tag().equals(tag)));
    }

    /// The images that lamps use, but only lamps of this kind.
    Tuple<Image> usedOnlyBy(Predicate<LampUse> kind) {
        return images.retainIf(image -> !image.lamps().isEmpty() && image.lamps().all(kind));
    }

    /// The images no lamp needs: every lamp that used one has moved to another image, or was removed
    /// with `oillamp remove`. An image belongs to its lamps, so nothing else counts: not how long
    /// they have been idle, nor that they are not where they were. They may have been moved.
    ///
    /// An image that unknown lamps may use is not among them.
    ///
    /// The newest image is always kept. The next new lamp most likely uses it, and after the last
    /// lamp was removed it is all that saves that one from a build of many minutes.
    ///
    /// @param built the images podman has, and when each was built
    Tuple<ImageTag> unneeded(Association<ImageTag, Instant> built) {
        Optional<ImageTag> newest = images.stream().map(Image::tag).filter(built::containsKey)
                .max(Comparator.comparing(tag -> built.get(tag).orElse(Instant.MIN)));
        return images.retainIf(image -> image.lamps().isEmpty() && !image.otherLampsMayUseIt() && !newest.equals(Optional.of(image.tag())))
                .mapTo(ImageTag.class, Image::tag);
    }

    // ─── the file ──────────────────────────────────────────────────────────────────────────

    String render() {
        ObjectNode root = JsonUtil.object();
        root.put("about", ABOUT);
        root.put("schemaVersion", SCHEMA_VERSION);
        ArrayNode list = root.putArray("images");
        for (Image image : images) {
            ObjectNode entry = list.addObject().put("image", image.tag().value());
            ArrayNode lamps = entry.putArray("lamps");
            for (LampUse use : image.lamps()) {
                ObjectNode lamp = lamps.addObject().put("directory", use.lamp().toString())
                        .put("agentId", use.agentId().value());
                use.deviceAndInode().ifPresent(numbers -> lamp.put("deviceAndInode", numbers));
            }
            if (image.otherLampsMayUseIt()) entry.put("otherLampsMayUseIt", true);
        }
        return JsonUtil.readable(root);
    }

    /// Reads what [#render] wrote.
    ///
    /// @throws IllegalArgumentException if the text is anything else, or was written by a newer
    ///         oillamp. Reading what can be read would be worse: a lamp left out loses its image.
    static ImageUses parse(String text) {
        JsonNode root = JsonUtil.parse(text)
                .orElseThrow(() -> new IllegalArgumentException("it is not valid JSON"));
        int version = root.path("schemaVersion").asInt(0);
        if (version != SCHEMA_VERSION)
            throw new IllegalArgumentException("its schemaVersion is " + version + ", and this oillamp reads only "
                    + SCHEMA_VERSION);
        if (!root.path("images").isArray())
            throw new IllegalArgumentException("it has no list of images");
        ImageUses uses = none();
        for (JsonNode image : root.path("images")) {
            if (!image.path("lamps").isArray())
                throw new IllegalArgumentException("an image in it has no list of lamps");
            Tuple<LampUse> lamps = Tuple.of(LampUse.class);
            for (JsonNode use : image.path("lamps"))
                lamps = lamps.add(new LampUse(Path.of(JsonUtil.text(use, "directory")),
                        new AgentId(JsonUtil.text(use, "agentId")),
                        Optional.of(use.path("deviceAndInode").asText("")).filter(numbers -> !numbers.isEmpty())));
            ImageTag tag = new ImageTag(JsonUtil.text(image, "image"));
            if (uses.find(tag).isPresent())
                throw new IllegalArgumentException("it lists " + tag + " twice");
            uses = uses.withInsteadOf(new Image(tag, lamps, image.path("otherLampsMayUseIt").asBoolean(false)));
        }
        return uses;
    }
}
