package dev.gui.view;

import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import sprouts.From;
import sprouts.Val;
import sprouts.Var;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.animation.Animation;
import swingtree.animation.AnimationStatus;
import swingtree.animation.LifeTime;
import swingtree.api.Layout;
import swingtree.components.JBox;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;

import static swingtree.UI.box;

/// Something on a settings page that the user unfolds and folds away again, such as an
/// explanation or the settings few people need: whether the user wants it open, and how far it
/// has unfolded on its way there, in the two acts of [Unfolding], one frame after the other.
/// The user may change their mind on the way: it turns back from where it is.
final class Folding {

    private final Var<Boolean> open = Var.of(false);
    private final Var<Unfolding> unfolding = Var.of(Unfolding.FOLDED);
    private boolean plays;

    /// Whether the user wants it open, which it may not have arrived at yet.
    Val<Boolean> open() { return open; }

    /// How far it has unfolded.
    Val<Unfolding> unfolding() { return unfolding; }

    /// Unfolds it if the user wants it folded, and folds it away if they want it open.
    void toggle() {
        open.update(From.VIEW, it -> !it);
        play();
    }

    /// Open or folded at once, without unfolding, as for something that was there all along.
    void be(boolean open) {
        this.open.set(From.VIEW, open);
        if (!plays) unfolding.set(From.VIEW, open ? new Unfolding(1) : Unfolding.FOLDED);
        else play();
    }

    /// `content` in a box that opens as tall as it, as far as it has unfolded; the content is
    /// laid out as tall as it is all along, and the box shows as much of it as it is tall. The
    /// gap above it, `gap` at most, opens with it, so that it does not come at once either.
    /// `looks` styles the box, which grows as it unfolds, such as with a background of its own.
    UIForBox<JBox> around(UIForAnySwing<?, ?> content, int gap, UnaryOperator<UIForBox<JBox>> looks) {
        return
            box().withLayout(unfolding.viewAs(Layout.class, it -> below(it.height(), gap)))
            .add(
                // Laid out while folded too, then no taller than nothing, so that the content
                // has its width before it opens. How tall it opens to, its layout asks the
                // content, at the width it has, on every pass: see UnfoldingLayout.
                looks.apply(box().withLayout(unfolding.viewAs(Layout.class, it -> new UnfoldingLayout(it.height()))))
                .add(content)
            );
    }

    /// The room under what it unfolds from: as far below it as it has opened.
    private static Layout below(double part, int gap) {
        return
            Layout.mig(
                LayoutConstraint.of("fillx, ins " + Math.round(part * gap) + " 0 0 0, gap 0"),
                LayoutConstraint.of("[grow, fill]"),
                LayoutConstraint.of("")
            )
            .withChildConstraints(MigAddConstraint.of("growx, wmin 0"));
    }

    private void play() {
        if (plays || unfolding.get().arrived(open.get())) return;
        plays = true;
        UI.animateFor(LifeTime.of(1, TimeUnit.SECONDS)).asLongAs(_ -> !unfolding.get().arrived(open.get())).go(new Animation() {
            private double previous;

            @Override public void run(AnimationStatus status) {
                double elapsed = status.repeats() + status.progress();
                unfolding.update(From.VIEW, it -> it.toward(open.get(), elapsed - previous));
                previous = elapsed;
            }

            @Override public void finish(AnimationStatus status) {
                plays = false;
                // The user may have changed their mind between the last frame and this callback.
                play();
            }
        });
    }
}
