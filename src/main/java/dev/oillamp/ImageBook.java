package dev.oillamp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;

import dev.cli.LampEvent;
import dev.cli.LampProblem;

import sprouts.Association;
import sprouts.Tuple;

/// Keeps the record of which lamps use which sandbox image,
/// `~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json`, and removes the images no
/// lamp needs. What the record says and when an image is unneeded is decided by [ImageUses].
///
/// A start or an update calls [#reserve] before it looks for its image, and [#settle] once it has
/// succeeded. Every change, and every removal, is made while holding the lock file beside the
/// record. So an image is either recorded for a lamp before another process could remove it, or
/// already gone when the lamp looks for it, and is then built again.
///
/// The record only saves disk space, so no trouble with it stops a start, an update or a removal:
/// it is a warning, and the images stay.
final class ImageBook {

    /// What the record and its lock file are called, before `.json` and `.lock`. So long because a
    /// user who comes across the files should see from the name what they are.
    private static final String FILE_NAME = "which-lamps-use-which-sandbox-images";

    private static final Duration REMOVAL_TIMEOUT = Duration.ofMinutes(1);

    /// How long to wait for another oillamp process. It may be removing images, which takes
    /// seconds each.
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    private final Machine machine;
    private final Context context;
    private final Path file;
    /// Whether this command already said that the record cannot be used. A start changes it twice,
    /// and one warning is enough.
    private boolean warned;
    /// How long this command still waits for the lock: not again after it waited in vain once.
    private Duration patience = PATIENCE;

    ImageBook(Machine machine, Context context) {
        this.machine = machine;
        this.context = context;
        this.file = HostProbeUtil.stateDirectory(machine).resolve("oillamp").resolve(FILE_NAME + ".json");
    }

    /// Records that a lamp is about to use an image, so that no other process removes it from now
    /// on. The image the lamp used before stays recorded too, until [#settle].
    ///
    /// @param builtForThisLampOnly whether an `oillamp update` of this lamp made the image. Any other
    ///                             image that is there before it is recorded may be used by lamps
    ///                             that an oillamp without the record has started.
    void reserve(ImageTag image, LampLayout lamp, boolean builtForThisLampOnly) {
        change(uses -> {
            Optional<ImageUses.Image> known = uses.find(image);
            ImageUses checked = uses;
            if (known.isEmpty() || known.get().otherLampsMayUseIt())
                checked = uses.withOtherLampsPossible(image, !builtForThisLampOnly && mayBeInPodman(image));
            return checked.with(image, useBy(lamp));
        });
    }

    /// Records that a lamp now uses this image and no other, and removes the images no lamp needs.
    ///
    /// @param built whether the image was built just now. Only then are images that are not in the
    ///              record mentioned, so that not every start repeats it.
    void settle(ImageTag image, LampLayout lamp, boolean built) {
        // Two changes, so that images are removed only once the record is known to be writable.
        if (change(uses -> uses.settledOn(image, useBy(lamp))))
            change(uses -> removeUnneeded(uses, built));
    }

    /// Removes the images no lamp needs.
    ///
    /// @return the record without them
    private ImageUses removeUnneeded(ImageUses uses, boolean built) {
        // Asking podman takes a moment, and most starts have nothing to clean up.
        if (!built && uses.unneeded(Association.between(ImageTag.class, Instant.class)).isEmpty()) return uses;
        Optional<Association<ImageTag, Instant>> present = imagesInPodman();
        if (present.isEmpty()) return uses;
        if (built) {
            reportUnrecorded(uses, present.get());
            reportLampsNotFound(uses, present.get());
        }
        ImageUses left = new ImageUses(uses.images().removeIf(image -> image.otherLampsMayUseIt()
                && image.lamps().isEmpty() && !present.get().containsKey(image.tag())));
        for (ImageTag unneeded : uses.unneeded(present.get()))
            if (!present.get().containsKey(unneeded) || removed(unneeded))
                left = left.without(unneeded);
        return left;
    }

    /// Forgets a lamp that was removed. Its image stays for now: the next lamp may well use it.
    ///
    /// To be called while the lamp's directory still exists, since that tells the lamp from others
    /// that were at the same path before.
    ///
    /// @param agentId the lamp's id, or empty if the lamp was damaged and it is not known
    void forget(Path lamp, Optional<AgentId> agentId) {
        change(uses -> {
            Optional<String> directory = FilesystemUtil.deviceAndInode(lamp);
            Predicate<ImageUses.LampUse> byLamp = agentId.isPresent()
                    ? new ImageUses.LampUse(lamp, agentId.get(), directory)::isBySameLampAs
                    : use -> use.isInSameDirectoryAs(directory);
            for (ImageUses.Image image : uses.usedOnlyBy(byLamp).removeIf(ImageUses.Image::otherLampsMayUseIt))
                context.sink().accept(new LampEvent.Info("image", "no lamp uses " + image.tag() + " any more; oillamp "
                        + "removes it when a lamp is started or updated, unless it is the newest. To remove it "
                        + "now: podman rmi " + image.tag()));
            return uses.without(byLamp);
        });
    }

    private ImageUses.LampUse useBy(LampLayout lamp) {
        return new ImageUses.LampUse(lamp.root(), lamp.agentId(), FilesystemUtil.deviceAndInode(lamp.root()));
    }

    /// What a look at the directory a lamp was recorded in shows.
    private enum Whereabouts {
        /// The lamp is there, or something is there that this user may not look into.
        THERE,
        /// The lamp's identity is gone, but some of its files are left.
        DELETED_IN_PART,
        /// The lamp was moved or deleted, or its disk is not attached. Another lamp may be there now.
        NOT_FOUND
    }

    private static Whereabouts whereaboutsOf(ImageUses.LampUse use) {
        DirListing listing = FilesystemUtil.list(use.lamp());
        Path identity = LampLayout.stateDirOf(use.lamp()).resolve("lamp.json");
        return switch (LampDirectoryUtil.classify(use.lamp(), listing, FilesystemUtil.readString(identity))) {
            case LampState.Existing lamp -> lamp.meta().agentId().equals(use.agentId())
                    ? Whereabouts.THERE : Whereabouts.NOT_FOUND;
            case LampState.Missing _ -> FilesystemUtil.isAbsent(use.lamp())
                    ? Whereabouts.NOT_FOUND : Whereabouts.THERE;
            case LampState.Unreadable _, LampState.Empty _, LampState.Foreign _ -> {
                if (!listing.readable() || !FilesystemUtil.isAbsent(identity)) yield Whereabouts.THERE;
                yield LampDirectoryUtil.holdsRemainsOfALamp(listing)
                        ? Whereabouts.DELETED_IN_PART : Whereabouts.NOT_FOUND;
            }
        };
    }

    // ─── podman ────────────────────────────────────────────────────────────────────────────

    /// Whether podman has the image. When it does not say, the image counts as there.
    private boolean mayBeInPodman(ImageTag image) {
        return machine.run(Machine.Command.of("podman", "image", "exists", image.value())
                .withTimeout(Duration.ofSeconds(20)).labelled("podman image exists")).exitCode() != 1;
    }

    /// oillamp's images in podman, and when each was built, or empty if podman does not say.
    private Optional<Association<ImageTag, Instant>> imagesInPodman() {
        Machine.Outcome outcome = machine.run(Machine.Command
                .of("podman", "images", "--format", "json", ImageTag.REPOSITORY)
                .withTimeout(Duration.ofSeconds(20)).labelled("podman images"));
        Optional<JsonNode> listing = outcome.succeeded() ? JsonUtil.parse(outcome.output()) : Optional.empty();
        if (listing.isEmpty() || !listing.get().isArray()) return Optional.empty();
        Association<ImageTag, Instant> images = Association.between(ImageTag.class, Instant.class);
        for (JsonNode image : listing.get())
            for (JsonNode name : image.path("Names"))
                if (ImageTag.isValid(name.asText()))
                    images = images.put(new ImageTag(name.asText()),
                            Instant.ofEpochSecond(image.path("Created").asLong()));
        return Optional.of(images);
    }

    /// Removes an image, never by force, so podman refuses while a container uses it.
    ///
    /// @return whether the image is gone, so that it can leave the record
    private boolean removed(ImageTag image) {
        context.sink().accept(new LampEvent.Info("image", "removing " + image + ": no lamp uses it any more"));
        Machine.Outcome outcome = machine.run(Machine.Command.of("podman", "image", "rm", image.value())
                .withTimeout(REMOVAL_TIMEOUT).labelled("podman image rm").shieldedFromSignals());
        return switch (outcome.exitCode()) {
            // 1: someone else removed it a moment ago.
            case 0, 1 -> true;
            // A container uses it, such as a session of an oillamp that does not keep this record. A
            // later start tries again.
            case 2 -> {
                context.sink().accept(new LampEvent.Info("image", "a container still uses " + image + ", so it stays for now"));
                yield false;
            }
            default -> {
                context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.imageNotRemoved(image.value(),
                        outcome.exitCode(), outcome.errorOutput().strip())));
                yield false;
            }
        };
    }

    /// Reports the images that lamps may use without oillamp knowing, unless a lamp that is known to
    /// use one is there.
    private void reportUnrecorded(ImageUses uses, Association<ImageTag, Instant> present) {
        Tuple<ImageTag> unrecorded = Tuple.of(ImageTag.class);
        for (var image : present) {
            Optional<ImageUses.Image> known = uses.find(image.first());
            if (known.isEmpty() || known.get().otherLampsMayUseIt() && noLampIsThere(known.get()))
                unrecorded = unrecorded.add(image.first());
        }
        if (!unrecorded.isEmpty())
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.imagesUnrecorded(unrecorded)));
    }

    /// Reports the images whose lamps are all no longer where they were. They may have been deleted
    /// by hand or moved, or their disk is not attached, and only the user knows which.
    private void reportLampsNotFound(ImageUses uses, Association<ImageTag, Instant> present) {
        for (ImageUses.Image image : uses.images()) {
            if (image.otherLampsMayUseIt() || image.lamps().isEmpty() || !present.containsKey(image.tag())
                    || !noLampIsThere(image)) continue;
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.imageLampsNotFound(image.tag(),
                    directoriesOf(image, Whereabouts.NOT_FOUND), directoriesOf(image, Whereabouts.DELETED_IN_PART))));
        }
    }

    private static boolean noLampIsThere(ImageUses.Image image) {
        return image.lamps().all(use -> whereaboutsOf(use) != Whereabouts.THERE);
    }

    private static Tuple<Path> directoriesOf(ImageUses.Image image, Whereabouts whereabouts) {
        return image.lamps().retainIf(use -> whereaboutsOf(use) == whereabouts)
                .mapTo(Path.class, ImageUses.LampUse::lamp);
    }

    // ─── the file ──────────────────────────────────────────────────────────────────────────

    private interface Change {
        ImageUses apply(ImageUses uses);
    }

    /// Reads the record, changes it and writes it back, while no other process does. A record that
    /// cannot be read is left as it is.
    ///
    /// @return whether it worked; if not, the user has been told
    private boolean change(Change change) {
        try {
            FilesystemUtil.createDirectories(file.resolveSibling(""), PosixMode.PRIVATE_DIR);
            Path lockFile = file.resolveSibling(FILE_NAME + ".lock");
            Optional<LampLock> lock = LampLock.tryAcquire(lockFile);
            if (lock.isEmpty() && patience.isPositive()) {
                context.sink().accept(new LampEvent.Info("image",
                        "waiting for another oillamp process, which may be removing old images"));
                lock = LampLock.acquireWithin(lockFile, patience);
            }
            if (lock.isEmpty()) {
                patience = Duration.ZERO;
                warnOnce(ProblemCatalogUtil.imageRecordBusy(file, lockFile));
                return false;
            }
            try (LampLock _ = lock.get()) {
                ImageUses uses = FilesystemUtil.readBytes(file)
                        .map(bytes -> ImageUses.parse(new String(bytes, StandardCharsets.UTF_8)))
                        .orElse(ImageUses.none());
                FilesystemUtil.writeFile(file, change.apply(uses).render(), PosixMode.PRIVATE_FILE);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            // Whatever went wrong, such as a disk that fails while a lamp is looked for on it, a
            // sandbox that runs must not be stopped because of the record.
            warnOnce(ProblemCatalogUtil.imageRecordUnusable(file, ProblemCatalogUtil.reason(e)));
            return false;
        }
    }

    private void warnOnce(LampProblem problem) {
        if (warned) return;
        warned = true;
        context.sink().accept(new LampEvent.Warning(problem));
    }
}
