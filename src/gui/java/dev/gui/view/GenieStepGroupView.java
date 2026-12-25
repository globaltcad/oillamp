package dev.gui.view;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.swing.JComponent;

import dev.gui.model.Entry;
import dev.gui.model.Lang;
import dev.gui.model.Palette;

import sprouts.From;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.animation.Animation;
import swingtree.animation.AnimationStatus;
import swingtree.animation.LifeTime;
import swingtree.api.Layout;
import swingtree.api.Painter;

import static swingtree.UI.*;

/// Shows a group of steps, see [GenieStepGroups]: a fold around their rows, with a count. The rows stay mounted while folded, so
/// their own folds and other controls keep their state.
final class GenieStepGroupView {

    /// On the clipping panel, so a search can open just the group containing its chosen match.
    static final String REVEAL = "genies.chat.reveal-steps";
    private static final LifeTime FOLD = LifeTime.of(240, TimeUnit.MILLISECONDS);

    private final Val<GenieStepGroups.Block> group;
    private final Val<Boolean> canFold;
    private final Val<Boolean> open;
    private final Consumer<Boolean> choose;
    /// How far the rows are unfolded: from 0, hidden, to 1, all of them shown.
    private final Var<Double> unfolded;
    /// Counts the foldings started; one moves the rows only while it is the last one started.
    private int foldings;

    /// @param group        the rows, of which there is a fold once there are two
    /// @param shouldBeOpen whether the rows are to be shown, see [GenieStepGroups#open]
    /// @param choose       opens or folds the group for the user, see [GenieStepGroups#choose]
    GenieStepGroupView(Val<GenieStepGroups.Block> group, Val<Boolean> shouldBeOpen, Consumer<Boolean> choose) {
        this.group = group;
        this.choose = choose;
        canFold = group.viewAs(Boolean.class, GenieStepGroups.Block::canFold);
        open = Viewable.of(Boolean.class, canFold, shouldBeOpen, (foldable, shown) -> !foldable || shown);
        unfolded = Var.of(open.get() ? 1.0 : 0.0);
    }

    /// @param inset how far the rows stand in from the left, beside the genie; zero when the
    ///              technical tone hides the mascot and its room
    /// @param rows  the steps' own rows
    UIForAnySwing<?, ?> view(Val<Lang.Chat> words, Val<Theme> theme, Val<Integer> inset, UIForAnySwing<?, ?> rows) {
        record Line(boolean shown, int inset) {}
        Val<Line> line = Viewable.of(Line.class, canFold, inset, (foldable, in) -> new Line(foldable && in > 0, in));
        return box("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .add("growx, wmin 0, h 24!, gaptop 2, gapbottom 2",
                box("fill, ins 0", "[grow]").isVisibleIf(canFold)
                .withStyle(inset, (in, it) -> it.margin(0, 0, 0, in))
                .add("grow, wmin 0", header(words, theme))
            )
            .add("growx, wmin 0",
                box().withLayout(unfolded.viewAs(Layout.class, UnfoldingLayout::new))
                .isVisibleIf(unfolded.viewAs(Boolean.class, it -> it > 0))
                .peek(it -> it.putClientProperty(REVEAL, (Runnable) this::reveal))
                // A fine line down the left of the rows says which ones belong to the group.
                .withStyle(Themed.of(line, theme), (themed, it) -> {
                    var l = themed.item();
                    if (!l.shown()) return it;
                    Palette p = themed.palette();
                    int height = it.componentHeight();
                    return it.painter(UI.Layer.BACKGROUND, Painter.of(List.of(l.inset(), height, p), g -> {
                        g.setColor(p.BORDER());
                        g.fillRect(l.inset() - 6, 2, 2, Math.max(0, height - 4));
                    }));
                })
                .add(rows)
            )
            .onView(Viewable.cast(open), it -> fold(it.getComponent()));
    }

    /// One line for all the steps, which looks like a tool's row while they are folded: what they
    /// are, how many, and how they went. Over the open rows it is a caption, without a ground of
    /// its own. Click it to open or fold the group.
    private UIForAnySwing<?, ?> header(Val<Lang.Chat> words, Val<Theme> theme) {
        boolean tools = group.get().entries().first().kind() == Entry.Kind.TOOL;
        Val<String> kind = Viewable.of(String.class, group, words, (it, chat) ->
            tools ? "⚙ " + it.entries().first().title() : "✦ " + chat.THOUGHT_ENTRY()
        );
        Val<Entry.State> state = group.viewAs(Entry.State.class, GenieStepGroupView::stateOf);
        return
            button("").group(Skin.ICON_BUTTON).withLayout("fill, ins 0, gap 8, hidemode 3", "[][grow][][]")
            .withStyle(Themed.of(open, theme), (themed, it) -> it
                .backgroundColor(themed.item() ? themed.palette().TRANSPARENT() : themed.palette().SMOKE())
                .borderRadius(8)
                .padding(0, 10, 0, 10)
            )
            .onClick(_ -> {
                if (canFold.get()) choose.accept(!open.get());
            })
            .add(
                label(kind)
                .withStyle(theme, (now, it) -> it.componentFont(f -> f
                    .family(tools ? now.fonts().MONO() : now.fonts().FONT()).size(12).weight(2f).color(now.palette().BRASS())
                ))
            )
            .add("growx, wmin 0",
                label(group.viewAsString(it -> "× " + it.entries().size()))
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().SUBTEXT())))
            )
            .add(
                label(Viewable.of(String.class, group, words, GenieStepGroupView::outcome))
                .withStyle(Themed.of(state, theme), (themed, it) -> {
                    Palette p = themed.palette();
                    return it.componentFont(f -> f.family(themed.fonts().FONT()).size(12).color(switch (themed.item()) {
                        case FAILED -> p.TROUBLE();
                        case WRITING -> p.FLAME();
                        case DONE -> p.CONTENT();
                    }));
                })
            )
            .add(
                label(open.viewAsString(it -> it ? "▾" : "▸"))
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.size(12).color(now.palette().SUBTEXT())))
            );
    }

    /// How the steps went, all in all: a failure counts first, since it is hidden while they are
    /// folded, and then whether one is still at work.
    private static Entry.State stateOf(GenieStepGroups.Block group) {
        if (group.entries().stream().anyMatch(Entry::isFailed)) return Entry.State.FAILED;
        return group.entries().stream().anyMatch(Entry::isWriting) ? Entry.State.WRITING : Entry.State.DONE;
    }

    /// [#stateOf] in words. A thought says nothing once it is done, as in its own row.
    private static String outcome(GenieStepGroups.Block group, Lang.Chat words) {
        boolean tools = group.entries().first().kind() == Entry.Kind.TOOL;
        return switch (stateOf(group)) {
            case FAILED -> "✗ " + group.entries().stream().filter(Entry::isFailed).count() + " " + words.FAILED();
            case WRITING -> tools ? words.RUNNING() : "";
            case DONE -> tools ? "✓" : "";
        };
    }

    /// Search needs the final geometry before it glides to a result, not a moving target.
    private void reveal() {
        // Also when it is open already: it may be so only until it stops growing.
        choose.accept(true);
        foldings++;
        unfolded.set(From.VIEW, 1.0);
    }

    private void fold(JComponent component) {
        int folding = ++foldings;
        double from = unfolded.get();
        double to = open.get() ? 1.0 : 0.0;
        if (from == to) return;
        if (!canFold.get() || !component.isShowing()) {
            unfolded.set(From.VIEW, to);
            return;
        }
        UI.animateFor(FOLD).go(new Animation() {
            @Override public void run(AnimationStatus status) {
                if (folding == foldings) unfolded.set(From.VIEW, status.fadeIn(from, to));
            }

            @Override public void finish(AnimationStatus status) {
                if (folding == foldings) unfolded.set(From.VIEW, to);
            }
        });
    }
}
