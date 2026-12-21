package dev.gui.model;

import java.awt.Color;

/// The colours of Genies. [#DARK] is a lamp burning at night: deep plum for the dark, brass for
/// the lamp, and the amber of its flame for whatever is alive or asks to be clicked. [#LIGHT] is
/// the same lamp by day: warm paper, plum ink, and the flame a deeper amber, so that it still
/// reads against the light.
///
/// [#GRAPHITE] and [#STEEL] are the same two for the technical tone, dark and light: the oil and
/// the metal of the lamp instead of its flame, as on the wallpaper of a lamp's desktop. Their
/// flame is polished steel, and what is drawn on them looks etched into the surface.
///
/// The palette is a value, so that Genies can be shown in more than one: a light one beside the
/// dark, say. It is the only part of the model that knows [java.awt]; a [Color] is as immutable
/// as any other value here, and a palette of anything else would only be turned into one by
/// every view that paints with it.
///
/// @param CODE_TEXT       inline code in an answer: warm, so it stands out from the text around it
/// @param SELECTION       behind the characters the user selected in an answer: the flame, thin
///                        enough that the text on it stays readable
/// @param SELECTION_EDGE  the edge of that selection
/// @param SELECTION_ASIDE the selection while the keyboard is elsewhere, as when the user went
///                        back to the composer
/// @param ETCHED          whether signs, lamps and fields look stamped into the surface, as the name
///                        on the wallpaper of a lamp's desktop does, rather than lying on it
public record Palette(
    Color NIGHT,
    Color SIDEBAR,
    Color CARD,
    Color RAISED,
    Color BORDER,
    Color TEXT,
    Color SUBTEXT,
    Color FLAME,
    Color ON_FLAME,
    Color BRASS,
    Color CODE_TEXT,
    Color YOURS,
    Color GENIES,
    Color SMOKE,
    Color TROUBLE,
    Color TROUBLE_WASH,
    Color CONTENT,
    Color GLOW,
    Color SELECTION,
    Color SELECTION_EDGE,
    Color SELECTION_ASIDE,
    Color TRANSPARENT,
    boolean ETCHED
) {

    public static final Palette DARK = new Palette(
        new Color(0x15, 0x12, 0x1c),
        new Color(0x1a, 0x16, 0x22),
        new Color(0x22, 0x1d, 0x2c),
        new Color(0x2b, 0x25, 0x37),
        new Color(0x3a, 0x32, 0x48),
        new Color(0xef, 0xe6, 0xd8),
        new Color(0xa8, 0x9c, 0x8a),
        new Color(0xf0, 0xa9, 0x40),
        new Color(0x1d, 0x14, 0x06),
        new Color(0xc8, 0x96, 0x3e),
        new Color(0xf3, 0xc6, 0x77),
        new Color(0x3b, 0x2d, 0x18),
        new Color(0x26, 0x20, 0x33),
        new Color(0x1d, 0x19, 0x26),
        new Color(0xe0, 0x64, 0x5a),
        new Color(0x3a, 0x1c, 0x1e),
        new Color(0x8f, 0xd1, 0x9e),
        new Color(0xf0, 0xa9, 0x40, 38),
        new Color(0xf0, 0xa9, 0x40, 64),
        new Color(0xf0, 0xa9, 0x40, 120),
        new Color(0xa8, 0x9c, 0x8a, 48),
        new Color(0, 0, 0, 0),
        false
    );

    public static final Palette LIGHT = new Palette(
        new Color(0xf4, 0xef, 0xe6),
        new Color(0xec, 0xe5, 0xd9),
        new Color(0xff, 0xfb, 0xf4),
        new Color(0xf0, 0xe9, 0xdd),
        new Color(0xdc, 0xd1, 0xc1),
        new Color(0x2b, 0x23, 0x33),
        new Color(0x6e, 0x63, 0x57),
        new Color(0xad, 0x66, 0x0c),
        new Color(0xff, 0xfa, 0xf2),
        new Color(0x8f, 0x64, 0x20),
        new Color(0x9a, 0x4a, 0x12),
        new Color(0xf5, 0xe4, 0xc6),
        new Color(0xec, 0xe6, 0xf1),
        new Color(0xe9, 0xe2, 0xd6),
        new Color(0xb8, 0x3a, 0x2e),
        new Color(0xf7, 0xe0, 0xdb),
        new Color(0x2f, 0x7a, 0x4a),
        new Color(0xe8, 0x9a, 0x30, 46),
        new Color(0xe8, 0x9a, 0x30, 80),
        new Color(0xc2, 0x74, 0x10, 140),
        new Color(0x6e, 0x63, 0x57, 40),
        new Color(0, 0, 0, 0),
        false
    );

    /// The technical tone's dark: graphite, with polished steel for what is alive. It
    /// is not as dark as [#DARK]: on black, no shadow shows, and nothing would look etched.
    public static final Palette GRAPHITE = new Palette(
        new Color(0x21, 0x23, 0x25),
        new Color(0x2a, 0x2d, 0x30),
        new Color(0x30, 0x33, 0x37),
        new Color(0x39, 0x3d, 0x41),
        new Color(0x4a, 0x4f, 0x54),
        new Color(0xe6, 0xe8, 0xea),
        new Color(0xa9, 0xaf, 0xb5),
        new Color(0xbf, 0xc9, 0xd1),
        new Color(0x17, 0x1b, 0x1e),
        new Color(0xa0, 0xac, 0xb5),
        new Color(0xc8, 0xd4, 0xdc),
        new Color(0x38, 0x41, 0x4a),
        new Color(0x2d, 0x30, 0x33),
        new Color(0x29, 0x2c, 0x2f),
        new Color(0xe5, 0x77, 0x6d),
        new Color(0x45, 0x2b, 0x2b),
        new Color(0x9a, 0xcb, 0xaf),
        new Color(0xea, 0xf0, 0xf4, 24),
        new Color(0xbf, 0xc9, 0xd1, 60),
        new Color(0xbf, 0xc9, 0xd1, 120),
        new Color(0xa9, 0xaf, 0xb5, 48),
        new Color(0, 0, 0, 0),
        true
    );

    /// The technical tone's light: brushed steel, with dark, blued steel for what is alive.
    public static final Palette STEEL = new Palette(
        new Color(0xdf, 0xe2, 0xe4),
        new Color(0xe2, 0xe5, 0xe6),
        new Color(0xf8, 0xf9, 0xf9),
        new Color(0xe7, 0xea, 0xeb),
        new Color(0xc9, 0xce, 0xd1),
        new Color(0x1e, 0x22, 0x25),
        new Color(0x52, 0x5a, 0x60),
        new Color(0x3e, 0x56, 0x65),
        new Color(0xf7, 0xf9, 0xfa),
        new Color(0x4c, 0x5c, 0x67),
        new Color(0x35, 0x56, 0x6a),
        new Color(0xd9, 0xe0, 0xe4),
        new Color(0xe6, 0xea, 0xec),
        new Color(0xd3, 0xd8, 0xdb),
        new Color(0xb2, 0x3a, 0x30),
        new Color(0xf3, 0xdf, 0xdc),
        new Color(0x2f, 0x73, 0x52),
        new Color(0xff, 0xff, 0xff, 190),
        new Color(0x7f, 0x9d, 0xae, 80),
        new Color(0x4f, 0x71, 0x85, 140),
        new Color(0x52, 0x5a, 0x60, 40),
        new Color(0, 0, 0, 0),
        true
    );

    /// This palette as `tone` shows it, as dark or as light as it is.
    public Palette in(Lang.Tone tone) {
        return switch (tone) {
            case PLAYFUL -> isDark() ? DARK : LIGHT;
            case TECHNICAL -> isDark() ? GRAPHITE : STEEL;
        };
    }

    /// The sea the window's parts float in as islands, the sidebar, the genie's header, its page
    /// and its desktop: the ground of a card, which the window's title bar has too, so that the
    /// islands stand apart from it and from each other without lines between them.
    public Color SEA() {
        return CARD;
    }

    /// Whether this is a palette for the dark: its night is darker than the middle grey, so
    /// text and light are painted on dark ground. What the palette does not name follows it,
    /// such as the look-and-feel Genies builds on and the shadows under its cards.
    public boolean isDark() {
        return NIGHT.getRed() * 299 + NIGHT.getGreen() * 587 + NIGHT.getBlue() * 114 < 128_000;
    }

    /// The colour of a branch on the history page, one of [Lines#COLOURS]. Each is the flame at
    /// another hue, softened, so they all stand out against the night as the flame does, in
    /// whatever the night is; and none comes nearer the flame's own hue than a ninth of the circle,
    /// which stays the genie's, and says where it lives. A flame of steel has hardly any colour to
    /// soften, so a branch keeps enough of its own to be told from the others.
    public Color branch(int colour) {
        float[] flame = Color.RGBtoHSB(FLAME.getRed(), FLAME.getGreen(), FLAME.getBlue(), null);
        float hue = flame[0] + (1 + Math.floorMod(colour, Lines.COLOURS)) / (Lines.COLOURS + 1f);
        return Color.getHSBColor(hue % 1f, Math.max(0.34f, flame[1] * 0.55f), flame[2] * 0.95f);
    }
}
