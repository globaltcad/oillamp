package dev.gui.view;

import dev.gui.model.Genie;

/// The pictures in Genies, drawn as SVG text so they stay sharp at any size: an oil lamp whose
/// flame shows how its genie is doing.
final class LampSvgUtil {

    private LampSvgUtil() {}

    /// Where the flame stands on the lamp, the wick, in the 64 units of the picture's width and
    /// height.
    static final double WICK_X = 33;
    static final double WICK_Y = 21;

    /// The outlines of the lamp's parts, of its flame and of its smoke, the same in every tone.
    private static final String BURNER = "M27 22 h12 a3 3 0 0 1 3 3 v4 h-18 v-4 a3 3 0 0 1 3 -3 Z";
    private static final String BOWL =
        "M6 34 C16 30 26 29 34 29 C43 29 50 31 55 27 C58 24 60 21 62 19 "
        + "C61 28 57 36 49 41 C44 45 39 47 33 47 C23 47 14 43 6 34 Z";
    private static final String FOOT = "M24 49 h18 a2 2 0 0 1 2 2 v3 h-22 v-3 a2 2 0 0 1 2 -2 Z";
    private static final String FLAME = "M33 4 C38 10 39 15 33 21 C27 15 28 10 33 4 Z";
    private static final String SMALL_FLAME = "M33 13 C36 16 36 18 33 21 C30 18 30 16 33 13 Z";
    private static final String SMOKE = "M33 20 C29 16 36 13 32 8 C30 5 33 3 34 1";

    /// The lamp of a genie in `phase`: lit while it is awake, flaring while it works, small and
    /// smoking while it is put out, a wisp of smoke while it sleeps, and red when something went
    /// wrong.
    static String lamp(Genie.Phase phase) {
        String flame = switch (phase) {
            case READY -> "#f0a940";
            case WORKING -> "#ffd166";
            case WAKING -> "#b8864a";
            case BROKEN -> "#e0645a";
            case ASLEEP -> "none";
            case FALLING_ASLEEP -> "#9a6e3e";
        };
        String smoke = phase == Genie.Phase.ASLEEP || phase == Genie.Phase.FALLING_ASLEEP
            ? "<path d='" + SMOKE + "' fill='none' stroke='#6f6479' stroke-width='2' stroke-linecap='round'/>"
            : "";
        String glow = phase == Genie.Phase.READY || phase == Genie.Phase.WORKING
            ? "<circle cx='33' cy='14' r='12' fill='" + flame + "' opacity='0.22'/>"
            : "";
        // Put out, the flame shrinks onto the wick, under the smoke rising from it.
        String body = phase == Genie.Phase.FALLING_ASLEEP
            ? "<path d='" + SMALL_FLAME + "' fill='" + flame + "'/>"
            : "<path d='" + FLAME + "' fill='" + flame + "'/>";
        return drawn(glow + body + smoke);
    }

    /// The lamp with no flame and no smoke, for a flame drawn by itself.
    static String cold() {
        return drawn("");
    }

    /// The lamp, with `flame` drawn above it.
    private static String drawn(String flame) {
        return """
            <svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 64 64'>
              %s
              <path d='%s' fill='#c8963e'/>
              <path d='%s' fill='#c8963e'/>
              <path d='M14 36 C22 40 30 41 38 40' fill='none' stroke='#e7c27a' stroke-width='2' stroke-linecap='round' opacity='0.7'/>
              <path d='%s' fill='#8f6a2a'/>
            </svg>
            """.formatted(flame, BURNER, BOWL, FOOT);
    }

    /// The same lamp stamped into the surface it is shown on, for the technical tone. It is only
    /// shade and light, each partly opaque, so the surface shows through, and it is drawn for a
    /// `dark` surface or for a light one. Only the flame has a colour, that of hot steel.
    static String etched(Genie.Phase phase, boolean dark) {
        String light = dark ? "#e4edf3" : "#466a82";
        String flame = switch (phase) {
            case READY -> flame(FLAME, light, 1);
            case WORKING -> "<radialGradient id='glow'><stop offset='0.25' stop-color='" + light + "' stop-opacity='0.4'/>"
                + "<stop offset='1' stop-color='" + light + "' stop-opacity='0'/></radialGradient>"
                + "<circle cx='33' cy='13' r='11.5' fill='url(#glow)'/>" + flame(FLAME, dark ? "#ffffff" : "#2f5a75", 1);
            case WAKING -> flame(FLAME, light, 0.45);
            case BROKEN -> flame(FLAME, dark ? "#e5776d" : "#b23a33", 1);
            case FALLING_ASLEEP -> flame(SMALL_FLAME, light, 0.7);
            case ASLEEP -> "";
        };
        String smoke = phase == Genie.Phase.ASLEEP || phase == Genie.Phase.FALLING_ASLEEP
            ? "<path d='" + SMOKE + "' fill='none' stroke='#000' stroke-width='2.8' stroke-linecap='round'/>"
            : "";
        return stamped(smoke, flame, dark);
    }

    private static String flame(String shape, String colour, double opacity) {
        return "<path d='" + shape + "' fill='" + colour + "' opacity='" + opacity + "'/>";
    }

    /// The lamp and `smoke` stamped into the surface, with `flame` standing on it.
    ///
    /// The light falls from the top left, as everywhere in the technical tone. So the upper left
    /// edges of the stamp cast a shadow into it, its floor grows lighter towards the lower right,
    /// where the light reaches it, and the lower right edges catch the light, inside the stamp and
    /// on the lip of the surface around it.
    private static String stamped(String smoke, String flame, boolean dark) {
        return """
            <svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 64 64'>
              <filter id='stamped' x='-0.15' y='-0.15' width='1.3' height='1.3' color-interpolation-filters='sRGB'>
                <feOffset in='SourceAlpha' dx='1.5' dy='2' result='lowered'/>
                <feGaussianBlur in='lowered' stdDeviation='1.3' result='loweredSoft'/>
                <feComposite in='SourceAlpha' in2='loweredSoft' operator='out' result='upperEdge'/>
                <feFlood flood-color='#000' flood-opacity='%s'/>
                <feComposite in2='upperEdge' operator='in' result='shadow'/>
                <feOffset in='SourceAlpha' dx='-3' dy='-4' result='far'/>
                <feGaussianBlur in='far' stdDeviation='3.5' result='farSoft'/>
                <feComposite in='SourceAlpha' in2='farSoft' operator='out' result='lowerHalf'/>
                <feFlood flood-color='#fff' flood-opacity='%s'/>
                <feComposite in2='lowerHalf' operator='in' result='sheen'/>
                <feOffset in='SourceAlpha' dx='-0.9' dy='-1.2' result='raised'/>
                <feGaussianBlur in='raised' stdDeviation='0.7' result='raisedSoft'/>
                <feComposite in='SourceAlpha' in2='raisedSoft' operator='out' result='lowerEdge'/>
                <feFlood flood-color='#fff' flood-opacity='%s'/>
                <feComposite in2='lowerEdge' operator='in' result='light'/>
                <feOffset in='SourceAlpha' dx='0.9' dy='1.2' result='below'/>
                <feComposite in='below' in2='SourceAlpha' operator='out' result='lipEdge'/>
                <feFlood flood-color='#fff' flood-opacity='%s'/>
                <feComposite in2='lipEdge' operator='in' result='lip'/>
                <feFlood flood-color='#000' flood-opacity='%s'/>
                <feComposite in2='SourceAlpha' operator='in' result='floor'/>
                <feMerge>
                  <feMergeNode in='lip'/>
                  <feMergeNode in='floor'/>
                  <feMergeNode in='sheen'/>
                  <feMergeNode in='shadow'/>
                  <feMergeNode in='light'/>
                </feMerge>
              </filter>
              <g filter='url(#stamped)'>%s<path d='%s'/><path d='%s'/><path d='%s'/></g>
              %s
            </svg>
            """.formatted(
                dark ? "0.8" : "0.5", dark ? "0.22" : "0.35", dark ? "0.12" : "0.3", dark ? "0.38" : "0.95", dark ? "0.22" : "0.2",
                smoke, BURNER, BOWL, FOOT, flame
            );
    }
}
