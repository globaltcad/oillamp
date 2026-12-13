package dev.gui.view;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import dev.gui.model.Entry;
import dev.gui.model.Genie;

import sprouts.Association;
import sprouts.From;
import sprouts.HasId;
import sprouts.Tuple;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;

/// Groups the steps a genie takes, its tool calls and its thoughts, for the chat to show: the view
/// model between the genie and the rows of its chat.
///
/// The transcript stays as it is, and is partitioned into blocks: consecutive calls of one tool,
/// or consecutive thoughts, are one block, a group of steps; any other entry is a block alone. A
/// block has the identity of its first entry, even while that is its only one, so growing it
/// keeps that entry's view.
///
/// Also decides which groups are open: the one that grows, which folds once it stops growing,
/// unless the user chose otherwise or is reading. A group that stops growing while one of its
/// rows is expanded, or while the user has scrolled back in the chat, stays open until the
/// user folds it.
final class GenieStepGroups {

    /// A single message, file or notice, or a group of one or more steps.
    record Block(Tuple<Entry> entries) implements HasId<UUID> {
        @Override public UUID id() { return entries.first().id(); }
        boolean canFold() { return entries.size() > 1; }
        boolean hasSteps() {
            Entry.Kind kind = entries.first().kind();
            return kind == Entry.Kind.TOOL || kind == Entry.Kind.THINKING;
        }
    }

    private final Var<Tuple<Block>> blocks = Var.of(Tuple.of(Block.class));
    private final Var<Optional<UUID>> growingBlock = Var.of(Optional.empty());

    /// The groups the user opened or folded, and those left open because the user was reading.
    private final Var<Association<UUID, Boolean>> openByChoice = Var.of(Association.between(UUID.class, Boolean.class));
    private final BooleanSupplier scrolledBack;

    private record Shown(Tuple<Entry> entries, boolean live) {
        static Shown of(Genie genie) {
            return new Shown(genie.transcript().entries(),
                genie.phase() == Genie.Phase.WORKING && genie.conversations().aside().isEmpty());
        }
    }

    private final Val<Shown> shown;

    /// @param genie        the genie whose conversation is shown
    /// @param scrolledBack whether the user has scrolled away from the end of the chat
    GenieStepGroups(Val<Genie> genie, BooleanSupplier scrolledBack) {
        this.scrolledBack = scrolledBack;
        shown = genie.viewAs(Shown.class, Shown::of);
        show(shown.get());
        Viewable.cast(shown).onChange(From.ALL, change -> change.currentValue().ifPresent(this::show));
    }

    Var<Tuple<Block>> blocks() { return blocks; }

    /// Whether the rows of `group` are shown, if it has more than one.
    Val<Boolean> open(UUID group) {
        return Viewable.of(Boolean.class, growingBlock, openByChoice, (live, choices) ->
            choices.get(group).orElse(live.filter(group::equals).isPresent())
        );
    }

    /// The user opens or folds `group`, which then stays so, whether it grows or not.
    void choose(UUID group, boolean open) {
        openByChoice.update(From.VIEW, it -> it.put(group, open));
    }

    private void show(Shown shown) {
        Tuple<Block> now = partition(shown.entries(), blocks.get());
        boolean live = shown.live() && !now.isEmpty() && now.last().hasSteps();
        Optional<UUID> next = live ? Optional.of(now.last().id()) : Optional.empty();
        // Before it stops growing, so that it does not start to fold.
        growingBlock.get().filter(it -> !next.equals(Optional.of(it))).ifPresent(it -> keepOpenIfReading(it, now));
        growingBlock.set(From.VIEW, next);
        blocks.set(From.VIEW, now);
    }

    private void keepOpenIfReading(UUID stopped, Tuple<Block> now) {
        if (openByChoice.get().containsKey(stopped)) return;
        // Not among them when the chat now shows another conversation.
        now.stream().filter(it -> it.id().equals(stopped)).findFirst()
            .filter(it -> scrolledBack.getAsBoolean() || it.entries().stream().anyMatch(Entry::expanded))
            .ifPresent(it -> choose(it.id(), true));
    }

    static Tuple<Block> partition(Tuple<Entry> entries, Tuple<Block> before) {
        List<Block> blocks = new ArrayList<>();
        for (int start = 0; start < entries.size();) {
            Entry first = entries.get(start);
            int end = start + 1;
            while (end < entries.size() && groupsWith(first, entries.get(end)))
                end++;
            Tuple<Entry> members = entries.slice(start, end);
            int index = blocks.size();
            if (index < before.size() && before.get(index).id().equals(first.id()))
                members = revised(before.get(index).entries(), members);
            blocks.add(new Block(members));
            start = end;
        }
        return revised(before, Tuple.of(Block.class, blocks));
    }

    private static boolean groupsWith(Entry first, Entry next) {
        return switch (first.kind()) {
            case TOOL -> next.kind() == Entry.Kind.TOOL && first.title().equals(next.title());
            case THINKING -> next.kind() == Entry.Kind.THINKING;
            case YOU, GENIE, FILE, NOTICE -> false;
        };
    }

    /// Give SwingTree a direct Sprouts sequence diff for ordinary streaming updates: appending
    /// rows, or updating existing rows (often a single result or a few more characters).
    private static <T> Tuple<T> revised(Tuple<T> before, Tuple<T> now) {
        int common = Math.min(before.size(), now.size());
        int start = 0;
        while (start < common && before.get(start).equals(now.get(start)))
            start++;
        if (start == common) {
            if (now.size() > common)
                return before.addAll(now.slice(common, now.size()));
            if (before.size() > common)
                return before.slice(0, common);
            return before;
        }
        if (before.size() != now.size())
            return now;
        int end = common;
        while (before.get(end - 1).equals(now.get(end - 1)))
            end--;

        return before.setAllAt(start, now.slice(start, end));
    }
}
