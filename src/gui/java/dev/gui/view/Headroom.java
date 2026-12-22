package dev.gui.view;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.util.function.Function;

import javax.swing.JLabel;
import javax.swing.JPanel;

import dev.gui.model.GeniesState;

import sprouts.Val;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForLabel;
import swingtree.layout.ResponsiveGridFlowLayout;

/// Room around a page on a wide screen, as the conversation has, if less of it.
///
/// Up to [#ROOMY] wide, a page fills its area, as every pixel counts there. Past that, it takes
/// only [#SHARE] of what the area has more, centred, and never gets wider than [#WIDEST]: on a
/// desktop it stands in the middle with some air beside it, rather than running from edge to edge.
/// The conversation does the same more strictly, in a column of [ChatRows#COLUMN].
///
/// As the page gets room beside it, it also gets up to [#TOP_ROOM] above it, and its title grows
/// by up to [#TITLE_GROWTH]: both by how far the page is from [#ROOMY] on its way to [#WIDEST],
/// so that neither jumps at some width, and a narrow page stays as it was. The room above goes
/// by the page's own width; the title, as every layout in the page, by the area the state has,
/// which is the scroll pane's, so a scroll bar's width more, and in tens: at most a step apart.
///
/// A page in a scroll pane keeps it as its scroll pane's view, so that the scroll bar stays at
/// the edge of the area, not of the page.
final class Headroom implements LayoutManager {

    /// Up to how wide a page fills its area, in SwingTree's unscaled units, as the state's
    /// [GeniesState#area] is.
    static final int ROOMY = 1100;

    /// How much of the width past [#ROOMY] a page takes.
    static final double SHARE = 0.6;

    /// How wide a page gets at most, in unscaled units.
    static final int WIDEST = 1440;

    /// How much room, in unscaled units, a page gets above it at most.
    static final int TOP_ROOM = 20;

    /// By how much a page's title grows at most, from [Look#PAGE_TITLE_FONT_SIZE].
    static final int TITLE_GROWTH = 4;

    private Headroom() {}

    /// `page`, centred in a panel as wide as its area, in [#width] of it.
    static UIForAnySwing<?, ?> around(UIForAnySwing<?, ?> page) {
        JPanel room = new JPanel(new Headroom());
        room.setOpaque(false);
        return UI.of(room).add(page);
    }

    /// How wide a page is, in unscaled units, in the area the state has, which is the whole
    /// area's: what a page goes by for its own layouts, which are laid out in the page, not in
    /// the area.
    static int pageWidth(GeniesState state) {
        return width(state.area().width(), ROOMY, WIDEST);
    }

    /// How large a page's title is in the area the state has.
    static int titleSize(GeniesState state) {
        return Look.PAGE_TITLE_FONT_SIZE + (int) Math.round(TITLE_GROWTH * roominess(state.area().width(), ROOMY, WIDEST));
    }

    /// A page's title: [Skin#EMPTY_TITLE], at the size [#titleSize] gives it.
    static UIForLabel<JLabel> title(UIForLabel<JLabel> label, Val<GeniesState> state) {
        return label
            .group(Skin.EMPTY_TITLE)
            .withStyle(state.viewAs(Integer.class, Headroom::titleSize), (size, it) -> it.componentFont(f -> f.size(size)));
    }

    /// How wide a page gets in an area `area` wide: all of it up to `roomy`, and past that
    /// [#SHARE] of the rest, but no more than `widest`. In pixels, with [#ROOMY] and [#WIDEST]
    /// scaled, or in unscaled units, with them as they are.
    private static int width(int area, int roomy, int widest) {
        if (area <= roomy) return area;
        return Math.min(area, Math.min(widest, roomy + (int) Math.round((area - roomy) * SHARE)));
    }

    /// How far a page in an area `area` wide is from `roomy` on its way to `widest`: 0 up to
    /// `roomy`, and 1 from `widest`. In the units of [#width(int, int, int)].
    private static double roominess(int area, int roomy, int widest) {
        return Math.clamp((width(area, roomy, widest) - roomy) / (double) (widest - roomy), 0.0, 1.0);
    }

    /// How wide a page gets in an area `area` pixels wide, in pixels.
    private static int width(int area) {
        return width(area, UI.scale(ROOMY), UI.scale(WIDEST));
    }

    /// How much room, in pixels, a page in an area `area` pixels wide gets above it.
    private static int above(int area) {
        return (int) Math.round(UI.scale(TOP_ROOM) * roominess(area, UI.scale(ROOMY), UI.scale(WIDEST)));
    }

    @Override
    public void layoutContainer(Container room) {
        if (room.getComponentCount() == 0) return;
        Insets insets = room.getInsets();
        int area = room.getWidth() - insets.left - insets.right;
        int wide = width(area);
        int above = above(area);
        room.getComponent(0).setBounds(
            insets.left + (area - wide) / 2, insets.top + above,
            wide, Math.max(0, room.getHeight() - insets.top - insets.bottom - above)
        );
    }

    @Override
    public Dimension preferredLayoutSize(Container room) {
        return size(room, page -> {
            // A page that wraps into rows is as tall as the width it gets here makes it, which
            // it can only tell when asked for that width: its own is still the last one's. Asked
            // as well before the room has any width, as it was before it stood in a room: its
            // preferred size alone would be the width it was given, and no height.
            if (page instanceof Container it && it.getLayout() instanceof ResponsiveGridFlowLayout flow) {
                Insets insets = room.getInsets();
                return flow.preferredLayoutSizeAtWidth(it, width(room.getWidth() - insets.left - insets.right));
            }
            return page.getPreferredSize();
        });
    }

    @Override
    public Dimension minimumLayoutSize(Container room) {
        return size(room, Component::getMinimumSize);
    }

    private static Dimension size(Container room, Function<Component, Dimension> of) {
        Insets insets = room.getInsets();
        Dimension page = room.getComponentCount() == 0 ? new Dimension() : of.apply(room.getComponent(0));
        int above = above(room.getWidth() - insets.left - insets.right);
        return new Dimension(
            page.width + insets.left + insets.right,
            page.height + insets.top + insets.bottom + above
        );
    }

    @Override public void addLayoutComponent(String name, Component page) {}
    @Override public void removeLayoutComponent(Component page) {}
}
