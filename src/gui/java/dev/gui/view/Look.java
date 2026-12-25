package dev.gui.view;

import java.awt.Color;

import javax.swing.AbstractButton;
import javax.swing.ButtonModel;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.text.JTextComponent;

import dev.gui.model.Fonts;
import dev.gui.model.Palette;

import sprouts.From;
import sprouts.Val;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.style.ComponentStyleDelegate;
import swingtree.style.StyleSheet;

/// Paints the chrome of Genies: the frame, the sidebar, cards, buttons and inputs, in the
/// colours and fonts of the state.
///
/// When those change, the sheet configures itself anew, and every component it styles gathers
/// its style again, its own stylers included, and is painted in them.
final class Look extends StyleSheet {

    /// Laid over a button while the pointer is on it, and while it is pressed. In the dark, the
    /// pointer lightens a button; in the light, it darkens it with the palette's ink. The flame
    /// lightens and a press darkens in either.
    private static final Color HOVER_IN_THE_DARK = new Color(255, 255, 255, 18);
    private static final int HOVER_IN_THE_LIGHT = 14;
    private static final Color FLAME_HOVER = new Color(255, 255, 255, 40);
    private static final Color PRESSED = new Color(0, 0, 0, 40);

    /// How wide the sea is between two islands, a canal, as in IntelliJ's islands, and between
    /// an island and the window's edge.
    static final int CANAL = 5;
    static final int PAGE_TITLE_FONT_SIZE = 20;
    /// The sea an island keeps above it. It is taken from the island's own padding, never added
    /// to it: the islands change how the window looks, not where anything in it is.
    ///
    /// Across the window, an island keeps a whole canal on its right, and none on its left: there,
    /// the window's edge or a grip is the canal. So a grip between two islands is all sea but for
    /// the end of the island after it, and its handle sits in the middle of the canal.
    static final int SEA_ABOVE = 2;
    /// The sea an island keeps under it: with the next island's [#SEA_ABOVE], a canal. Whole
    /// units on both sides, so the shores stay sharp.
    static final int SEA_BELOW = CANAL - SEA_ABOVE;
    /// How round an island's corners are: the width of the arc each corner is cut on, so twice
    /// its radius, as SwingTree and Java's own round shapes take it. A radius of 10, as IntelliJ's.
    static final int ARC = 20;

    /// Held, since the state only weakly holds its views.
    private final Val<Theme> theme;

    Look(Val<Theme> theme) {
        this.theme = theme;
        Viewable.cast(theme).onChange(From.ALL, _ -> reconfigure());
    }

    @Override
    protected void configure() {
        Palette p = theme.get().palette();
        Fonts fonts = theme.get().fonts();
        Color hover = p.isDark() ? HOVER_IN_THE_DARK : ViewPartsUtil.withAlpha(p.TEXT(), HOVER_IN_THE_LIGHT);
        // The window: the sea, with its parts as islands in it. Along its edges, it adds what the
        // islands do not keep themselves, so that a canal is as wide there as between two of them.
        // Under the title bar, which is the sea too, the islands begin right away.
        add(group(Skin.WINDOW), it -> it
            .backgroundColor(p.SEA())
            .foundationColor(p.SEA())
            .padding(0, 0, CANAL - SEA_BELOW, CANAL)
            .componentFont(f -> f.family(fonts.FONT()).size(13).color(p.TEXT()))
        );
        // A dialog of its own: the night, with the lamp's glow in the top corner, as on a page.
        add(group(Skin.FRAME), it -> lamplit(p, it
            .backgroundColor(p.NIGHT())
            .foundationColor(p.NIGHT())
            .componentFont(f -> f.family(fonts.FONT()).size(13).color(p.TEXT()))
        ));
        add(group(Skin.PAGE_SCROLL), it -> it
            .backgroundColor(p.TRANSPARENT())
            .border(0, p.TRANSPARENT())
            .padding(0)
        );
        // Where the sidebar, the header and the desktop keep their sea depends on what is beside
        // them, so the view gives them their margins, and their padding with them.
        add(group(Skin.SIDEBAR), it -> island(p, p.SIDEBAR(), it));
        add(group(Skin.HEADER), it -> island(p, p.SIDEBAR(), it));
        add(group(Skin.DESKTOP), it -> island(p, p.NIGHT(), it));
        // A page of the genie, or the settings: the night, lit by the lamp, with the sea all
        // around it. Its content gives up as much of its own padding.
        add(group(Skin.PAGE), it -> sunken(p, lamplit(p, island(p, p.NIGHT(), it)).margin(SEA_ABOVE, CANAL, SEA_BELOW, 0).padding(0)));
        // Under the header, what the genie's lamp asks of the user: the brass along its left.
        add(group(Skin.BANNER), it -> island(p, p.YOURS(), it)
            .borderAt(UI.Edge.LEFT, 3, p.BRASS())
            .margin(SEA_ABOVE, CANAL, SEA_BELOW, 0)
            .padding(10 - SEA_ABOVE, 14 - CANAL, 11 - SEA_BELOW, 14)
        );
        add(group(Skin.BRAND), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(19)
                .weight(2f)
                .color(p.TEXT())
            )
        );
        add(group(Skin.SECTION), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(11)
                .weight(2f)
                .spacing(0.14f)
                .color(p.SUBTEXT())
            )
        );
        add(group(Skin.TITLE), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(17)
                .weight(2f)
                .color(p.TEXT())
            )
        );
        add(group(Skin.SUBTITLE), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(12)
                .color(p.SUBTEXT())
            )
        );
        add(group(Skin.META), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(11)
                .color(p.SUBTEXT())
            )
        );
        add(group(Skin.CARD), it -> it
            .backgroundColor(p.CARD())
            .borderRadius(16)
            .border(1, p.BORDER())
            .padding(22)
            .shadow("card", s -> s
                // Deep under a card in the dark, faint in the light.
                .color(new Color(0, 0, 0, p.isDark() ? 120 : 36))
                .offset(0, 4)
                .blurRadius(18)
            )
        );
        add(group(Skin.EMPTY_TITLE), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(PAGE_TITLE_FONT_SIZE)
                .weight(2f)
                .color(p.TEXT())
            )
        );
        add(group(Skin.EMPTY_TEXT), it -> it
            .componentFont(f -> f
                .family(fonts.FONT())
                .size(13)
                .color(p.SUBTEXT())
            )
        );
        add(type(AbstractButton.class).group(Skin.FLAME_BUTTON), it ->
            lit(FLAME_HOVER, raised(p, p.FLAME(), it)
                .foregroundColor(p.ON_FLAME())
                .borderRadius(10)
                .border(0, p.FLAME())
                .padding(7, 16, 7, 16)
                .componentFont(f -> f
                    .family(fonts.FONT()).size(13).weight(2f).color(p.ON_FLAME())
                )
                .cursor(UI.Cursor.HAND)
            )
        );
        add(type(AbstractButton.class).group(Skin.QUIET_BUTTON), it ->
            lit(hover, raised(p, p.RAISED(), it)
                .foregroundColor(p.TEXT())
                .borderRadius(10)
                .border(1, p.BORDER())
                .padding(6, 13, 6, 13)
                .componentFont(f -> f.family(fonts.FONT()).size(12).color(p.TEXT()))
                .cursor(UI.Cursor.HAND)
            )
        );
        add(type(AbstractButton.class).group(Skin.ICON_BUTTON), it ->
            lit(hover, it
                .backgroundColor(p.TRANSPARENT())
                .foregroundColor(p.SUBTEXT())
                .borderRadius(9)
                .border(0, p.TRANSPARENT())
                .padding(3, 8, 3, 8)
                .componentFont(f -> f.family(fonts.FONT()).size(14).color(p.SUBTEXT()))
                .cursor(UI.Cursor.HAND)
            )
        );
        // A longer text stands in a box of its own, such as the composer, and only that is stamped.
        add(type(JTextComponent.class).group(Skin.INPUT), it -> {
            var field = it
                .backgroundColor(p.RAISED())
                .foregroundColor(p.TEXT())
                .borderRadius(10)
                .border(1, p.BORDER())
                .padding(6, 10, 6, 10)
                .componentFont(f -> f.family(fonts.FONT()).size(13).color(p.TEXT()));
            return it.component() instanceof JTextField ? stamped(p, field) : field;
        });
        add(group(Skin.COMPOSER), it -> stamped(p, it
            .backgroundColor(p.CARD())
            .borderRadius(14)
            .border(1, p.BORDER())
            .padding(8)
        ));
        // The schedule: choices as chips, the days of a calendar, jobs as tiles, and times.
        add(type(AbstractButton.class).group(Skin.CHIP), it ->
            lit(hover, outlined(p, it)
                .foregroundColor(p.TEXT())
                .borderRadius(chipArc(p))
                .border(1, p.BORDER())
                .padding(5, 12, 5, 12)
                .componentFont(f -> f.family(fonts.FONT()).size(12).color(p.TEXT()))
                .cursor(UI.Cursor.HAND)
            )
        );
        add(type(AbstractButton.class).group(Skin.DAY), it ->
            lit(hover, it
                .backgroundColor(p.TRANSPARENT())
                .borderRadius(9)
                .border(1, p.TRANSPARENT())
                .padding(0)
                .componentFont(f -> f.family(fonts.FONT()).size(12).color(p.TEXT()))
                .cursor(UI.Cursor.HAND)
            )
        );
        add(group(Skin.TILE), it -> it
            .backgroundColor(p.CARD())
            .borderRadius(14)
            .border(1, p.BORDER())
            .padding(12, 14, 12, 14)
        );
        add(group(Skin.CLOCK), it -> it
            .componentFont(f -> f.family(fonts.FONT()).size(12).weight(1.5f).color(p.SUBTEXT()))
        );
        add(group(Skin.PROBLEM), it -> it
            .componentFont(f -> f.family(fonts.FONT()).size(12).color(p.TROUBLE()))
        );
        add(group(Skin.FINE), it -> it
            .componentFont(f -> f.family(fonts.FONT()).size(12).color(p.CONTENT()))
        );
    }

    /// `it`, an island in the sea: on `ground`, its corners rounded, with no line around it. What
    /// stands it apart from its neighbours is the canal between them. The sea in its margin and
    /// its corners is the window's own, behind it: an island has no foundation colour.
    private static <C extends JComponent> ComponentStyleDelegate<C> island(Palette p, Color ground, ComponentStyleDelegate<C> it) {
        return it
            .backgroundColor(ground)
            .borderRadius(ARC)
            .border(0, p.TRANSPARENT());
    }

    // In an etched palette the light falls from the top left, on everything alike: what stands out
    // has its upper left edges lit and its lower right ones in shade, and what is stamped into the
    // surface the other way round. The surfaces themselves stay matt.
    //
    // Depth is for what the user works with: what can be pressed stands out, what is on is pressed
    // in, and what can be typed in is stamped. What is only read stays flat.

    /// `it`, a button of `ground`: in an etched palette standing out a little; flat otherwise.
    static <C extends JComponent> ComponentStyleDelegate<C> raised(Palette p, Color ground, ComponentStyleDelegate<C> it) {
        ComponentStyleDelegate<C> flat = it.backgroundColor(ground);
        if (!p.ETCHED()) return flat;
        // On a light metal, light has to be stronger to show; on a dark one, it soon looks like gloss.
        boolean dark = ContrastUtil.luminance(ground) < 0.18;
        return flat
            .gradient("matt", g -> g
                .span(UI.Span.TOP_LEFT_TO_BOTTOM_RIGHT)
                .colors(new Color(255, 255, 255, dark ? 8 : 40), new Color(255, 255, 255, 0))
                .clipTo(UI.ComponentArea.BODY)
            )
            .shadow("lit edge", s -> s
                .color(new Color(255, 255, 255, dark ? 20 : 120))
                .offset(1, 1).blurRadius(1).spreadRadius(0).isInset(true)
            );
    }

    /// `it`, a button that is only an outline: standing out like the others in an etched palette,
    /// and with no ground of its own otherwise.
    static <C extends JComponent> ComponentStyleDelegate<C> outlined(Palette p, ComponentStyleDelegate<C> it) {
        return p.ETCHED() ? raised(p, p.RAISED(), it) : it.backgroundColor(p.TRANSPARENT());
    }

    /// `it`, what the parts of a switch stand on: in an etched palette a plate that stands out, with
    /// the chosen part pressed into it as a [#part]; otherwise a well the chosen part is lit in.
    static <C extends JComponent> ComponentStyleDelegate<C> plate(Palette p, ComponentStyleDelegate<C> it) {
        return p.ETCHED() ? raised(p, p.RAISED(), it) : it.backgroundColor(p.SMOKE());
    }

    /// `it`, a part of a switch, `on` while it is the chosen one.
    static <C extends JComponent> ComponentStyleDelegate<C> part(boolean on, Palette p, ComponentStyleDelegate<C> it) {
        if (p.ETCHED()) return pressedIn(on, p, it.backgroundColor(p.TRANSPARENT()));
        return it.backgroundColor(on ? p.RAISED() : p.TRANSPARENT());
    }

    /// How round a chip is: as round as can be, or in an etched palette just round enough for its
    /// height, as a shadow in it follows its corners and would fill it otherwise.
    static int chipArc(Palette p) {
        return p.ETCHED() ? 22 : 999;
    }

    /// `it`, a chip, `on` while it is chosen: lit, or in an etched palette pressed in.
    static <C extends JComponent> ComponentStyleDelegate<C> chip(boolean on, Palette p, ComponentStyleDelegate<C> it) {
        // Said either way: a button keeps the weight it had where nothing gives it another.
        if (!on) return it.componentFont(f -> f.weight(1f));
        ComponentStyleDelegate<C> chosen = p.ETCHED() ? pressedIn(true, p, it) : it.backgroundColor(p.YOURS()).border(1, p.FLAME());
        return chosen.componentFont(f -> f.color(p.TEXT()).weight(2f));
    }

    /// `it`, a button that shows something, or keeps it shown: pressed in while `on`, for as long
    /// as what it shows is there, and as it is otherwise. Its ground is darker, and its border, if it
    /// has one, is lit with brass. In an etched palette its ground also lies lower than what is
    /// around it, with the shadow of its upper left edges on it; elsewhere nothing casts a shadow,
    /// so it stays flat. Its sign is for the caller to draw in [#ink]. Nothing of this changes its size.
    static <C extends JComponent> ComponentStyleDelegate<C> pressedIn(boolean on, Palette p, ComponentStyleDelegate<C> it) {
        if (!on) return it;
        ComponentStyleDelegate<C> flat = it
            .backgroundColor(ContrastUtil.mix(p.SMOKE(), Color.BLACK, p.isDark() ? 0.22 : 0.05))
            .borderColor(p.BRASS());
        if (!p.ETCHED()) return flat;
        return level(p, flat)
            .shadow("cut", s -> s
                .color(new Color(0, 0, 0, p.isDark() ? 130 : 60))
                .offset(1, 1).blurRadius(3).spreadRadius(0).isInset(true)
            );
    }

    /// `it`, a button that stands out no longer, as one that cannot be pressed for now.
    static <C extends JComponent> ComponentStyleDelegate<C> level(Palette p, ComponentStyleDelegate<C> it) {
        if (!p.ETCHED()) return it;
        Color none = p.TRANSPARENT();
        return it.gradient("matt", g -> g.colors(none, none)).shadow("lit edge", s -> s.color(none));
    }

    /// What the sign of a button that can be [#pressedIn] is drawn in: brass while it is, and
    /// `otherwise` while it is not.
    static Color ink(boolean on, Palette p, Color otherwise) {
        return on ? p.BRASS() : otherwise;
    }

    /// `it`, a field with a border: in an etched palette stamped into the surface, with the shadow of
    /// its upper left edges on its floor; as it is otherwise.
    static <C extends JComponent> ComponentStyleDelegate<C> stamped(Palette p, ComponentStyleDelegate<C> it) {
        if (!p.ETCHED()) return it;
        Color shade = ContrastUtil.mix(p.BORDER(), Color.BLACK, p.isDark() ? 0.45 : 0.14);
        Color lit = ContrastUtil.mix(p.BORDER(), Color.WHITE, p.isDark() ? 0.08 : 0.45);
        return it
            .borderColors(shade, lit, lit, shade)
            .shadow("cut", s -> s
                .color(new Color(0, 0, 0, p.isDark() ? 80 : 30))
                .offset(1, 1).blurRadius(3).spreadRadius(0).isInset(true)
            );
    }

    /// `it`, a page: in an etched palette lying a little lower than the surface around it, whose upper
    /// left edges cast a faint, wide shadow on it, and whose lower right ones catch a little light.
    private static <C extends JComponent> ComponentStyleDelegate<C> sunken(Palette p, ComponentStyleDelegate<C> it) {
        if (!p.ETCHED()) return it;
        return it
            .shadow("cut", s -> s
                .color(new Color(0, 0, 0, p.isDark() ? 95 : 38))
                .offset(2, 2).blurRadius(7).spreadRadius(0).isInset(true)
            )
            .shadow("lit edge", s -> s
                .color(new Color(255, 255, 255, p.isDark() ? 16 : 130))
                .offset(-1, -1).blurRadius(1).spreadRadius(0).isInset(true)
            );
    }

    /// `it`, a field in a box of its own, or one that only shows its text for now: not stamped.
    static <C extends JComponent> ComponentStyleDelegate<C> unstamped(Palette p, ComponentStyleDelegate<C> it) {
        return it.shadow("cut", s -> s.color(p.TRANSPARENT()));
    }

    /// `it`, with the lamp's glow from its top, a little left of the middle, fading out toward
    /// its far corner; in an etched palette, with the light from its top left.
    private static <C extends JComponent> ComponentStyleDelegate<C> lamplit(Palette p, ComponentStyleDelegate<C> it) {
        return it.gradient("lamplight", g -> g
            .type(UI.GradientType.RADIAL)
            .boundary(UI.ComponentBoundary.OUTER_TO_EXTERIOR)
            .span(UI.Span.TOP_LEFT_TO_BOTTOM_RIGHT)
            .offset(it.componentWidth() * (p.ETCHED() ? 0.05 : 0.35), 0)
            .size(Math.max(it.componentWidth(), it.componentHeight()) * 0.9f)
            // Light on metal fades out as light; fading to the black of TRANSPARENT leaves a grey ring.
            .colors(p.GLOW(), p.ETCHED() ? ViewPartsUtil.withAlpha(p.GLOW(), 0) : p.TRANSPARENT())
            .clipTo(UI.ComponentArea.BODY)
        );
    }

    /// `it`, a button, lit with `light` while the pointer is on it and darkened while it is
    /// pressed, so the user sees that it can be clicked; a button that cannot be clicked stays
    /// as it is. Painted anew whenever the button is painted, which the look-and-feel does each
    /// time the pointer comes or goes and the button is pressed or let go.
    private static ComponentStyleDelegate<AbstractButton> lit(Color light, ComponentStyleDelegate<AbstractButton> it) {
        ButtonModel model = it.component().getModel();
        int width = it.componentWidth(), height = it.componentHeight();
        return it.painter(UI.Layer.BACKGROUND, "hover", g -> {
            if (!model.isEnabled() || !model.isRollover()) return;
            g.setColor(model.isPressed() && model.isArmed() ? PRESSED : light);
            g.fillRect(0, 0, width, height);
        });
    }
}
