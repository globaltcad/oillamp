package dev.gui.view;

import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.event.InputEvent;
import java.awt.font.FontRenderContext;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

import dev.gui.model.Genie;
import dev.gui.model.Lang;
import dev.gui.model.Palette;

import sprouts.From;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.UIForButton;
import swingtree.UIForLabel;
import swingtree.UIForScrollPane;
import swingtree.components.JBox;
import swingtree.api.Layout;
import swingtree.layout.LayoutConstraint;
import swingtree.style.StyledString;

import static swingtree.UI.*;

/// Small pieces the views share.
final class ViewPartsUtil {

    private ViewPartsUtil() {}

    private static final int PAGE_SWITCH_INSET = 2;
    private static final int PAGE_SWITCH_BORDER = 1;
    private static final int PAGE_SWITCH_GAP = 2;
    private static final int PAGE_SWITCH_FONT_SIZE = 12;
    private static final int PAGE_SWITCH_LABEL_GAP = 6;
    private static final int PAGE_SWITCH_BUTTON_INSET = 10;
    private static final FontRenderContext TEXT_METRICS = new FontRenderContext(null, true, true);

    static int textWidth(Font font, String text) {
        return (int) Math.ceil(font.getStringBounds(text, TEXT_METRICS).getWidth());
    }

    /// Width budget in layout units for a switch, with its localized labels or just its signs.
    static int pageSwitchWidth(String family, List<String> labels, boolean withLabels) {
        int count = labels.size();
        int signs = 2 * (PAGE_SWITCH_INSET + PAGE_SWITCH_BORDER) + (count - 1) * PAGE_SWITCH_GAP
            + count * (SignSvgUtil.SIGN_SIZE + 2 * PAGE_SWITCH_BUTTON_INSET);
        if (!withLabels) return signs;
        Font font = new Font(family, Font.BOLD, PAGE_SWITCH_FONT_SIZE);
        return signs + labels.stream().mapToInt(label -> PAGE_SWITCH_LABEL_GAP + textWidth(font, label)).sum();
    }

    /// The well shared by the switches between a genie's pages and between its Access tabs.
    static UIForBox<JBox> pageSwitch(Val<Palette> palette) {
        return box("ins " + PAGE_SWITCH_INSET + ", gap " + PAGE_SWITCH_GAP)
            .withStyle(palette, (p, it) -> Look.plate(p, it).border(PAGE_SWITCH_BORDER, p.BORDER()).borderRadius(11));
    }

    /// A segment of a page switch. Keep the weight fixed when selection must not resize the
    /// switch. A dot on the sign can mark unsaved changes.
    static UIForButton<JButton> pageSwitchButton(Val<Theme> theme, Val<String> text, String sign,
                                                 Val<Boolean> shown, Val<Boolean> changed, boolean fixedWeight) {
        Val<PageSegment> segment = Viewable.of(PageSegment.class, shown, changed, PageSegment::new);
        return button(text).group(Skin.ICON_BUTTON).withIconTextGap(PAGE_SWITCH_LABEL_GAP)
            .withStyle(Themed.of(segment, theme), (themed, it) -> {
                var now = themed.item();
                Palette p = themed.palette();
                Color ink = now.shown() ? p.TEXT() : p.SUBTEXT();
                return Look.part(now.shown(), p, it)
                    .borderRadius(9)
                    .padding(4, PAGE_SWITCH_BUTTON_INSET, 4, PAGE_SWITCH_BUTTON_INSET)
                    .icon(SignSvgUtil.sign(now.changed() ? SignSvgUtil.marked(sign, Optional.of(p.FLAME())) : sign, ink, p))
                    .componentFont(f -> f.family(themed.fonts().FONT()).size(PAGE_SWITCH_FONT_SIZE)
                        .weight(fixedWeight || now.shown() ? 2f : 1f).color(ink));
            });
    }

    private record PageSegment(boolean shown, boolean changed) {}

    /// The lamp of a genie in `phase`, drawn from SVG at `size`: of brass, or etched into what is
    /// behind it, as `palette` says.
    static UIForAnySwing<?, ?> lamp(Val<Genie.Phase> phase, Val<Palette> palette, int size) {
        Val<String> drawn = Viewable.of(String.class, phase, palette, (it, p) ->
            p.ETCHED() ? LampSvgUtil.etched(it, p.isDark()) : LampSvgUtil.lamp(it)
        );
        return
            box().withPrefSize(size, size).withMinSize(size, size)
            .withStyle(drawn, (svg, it) ->
                it.image(img -> img.svg(svg).fitMode(UI.FitComponent.MIN_DIM))
            );
    }

    /// Reserve room below the chips for a horizontal scrollbar, even before the parent knows
    /// how narrow the strip will be. The bar itself still only appears when needed.
    static UIForScrollPane<JScrollPane> attachmentStrip() {
        JScrollPane strip = new JScrollPane() {
            @Override public Dimension getPreferredSize() {
                Dimension size = super.getPreferredSize();
                var insets = getInsets();
                int rowHeight = getViewport().getPreferredSize().height;
                int barHeight = getHorizontalScrollBar().getPreferredSize().height;
                size.height = Math.max(size.height, rowHeight + barHeight + insets.top + insets.bottom);
                return size;
            }
        };
        return UI.of(strip).withEmptyBorder(0)
            .withVerticalScrollBarPolicy(UI.Active.NEVER)
            .withHorizontalScrollBarPolicy(UI.Active.AS_NEEDED);
    }

    /// A thumbnail for a raster image, or a file card drawn with Genies' own signs.
    static UIForLabel<JLabel> attachment(Val<Theme> theme, dev.gui.model.ChatAttachment file) {
        // A file name is plain text, even if it happens to begin with <html>.
        var previewLabel = label("").peek(it -> {
            it.putClientProperty("html.disable", true);
            it.getAccessibleContext().setAccessibleName(file.name());
        }).withTooltip("<html>" + file.name().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</html>");
        return switch (file) {
            case dev.gui.model.ChatAttachment.Image image -> {
                byte[] preview = new byte[image.preview().size()];
                int index = 0;
                for (byte next : image.preview()) preview[index++] = next;
                yield previewLabel.peek(it -> it.setIcon(new javax.swing.ImageIcon(preview)));
            }
            case dev.gui.model.ChatAttachment.OtherFile other ->
                previewLabel.withText(other.name()).peek(it -> it.setIconTextGap(8))
                    .withStyle(theme, (now, it) -> it
                        .icon(SignSvgUtil.sign(SignSvgUtil.attachment(other.name()), now.palette().BRASS(), now.palette()))
                        .backgroundColor(now.palette().RAISED()).border(1, now.palette().BORDER()).borderRadius(9)
                        .padding(8, 10, 8, 10)
                        .componentFont(font -> font.family(now.fonts().FONT()).size(12).color(now.palette().TEXT())));
        };
    }

    /// A few lines of small print, wrapped to the width they are given.
    static UIForAnySwing<?, ?> note(Val<Theme> theme, Val<String> text, Val<Boolean> shown) {
        return
            box().withMinSize(0, 0).isVisibleIf(shown)
            // Some padding, on purpose: text painted by the style engine sets its component's
            // height when it is painted, and a component of no height is never painted.
            .withStyle(Themed.of(text, theme), (words, it) ->
                it.padding(2, 4, 2, 4)
                .text(t ->
                    t.content(StyledString.of(f -> f.family(words.fonts().FONT()).size(11).color(words.palette().SUBTEXT()), words.item()))
                    .placement(UI.Placement.TOP_LEFT)
                    .wrapLines(true)
                    .autoPreferredHeight(true)
                )
            );
    }

    /// Text that changes, such as a problem, wrapped to the width it is given rather than cut
    /// short: the end of a message is often the part that says what to do. In the `colour` of
    /// the theme's palette.
    static UIForAnySwing<?, ?> wrapped(Val<Theme> theme, Val<String> text, Function<Palette, Color> colour, Val<Boolean> shown) {
        return
            box().withMinSize(0, 0).isVisibleIf(shown)
            .withStyle(Themed.of(text, theme), (words, it) ->
                it.padding(2, 0, 2, 0)
                .text(t ->
                    t.content(StyledString.of(f -> f.family(words.fonts().FONT()).size(12).color(colour.apply(words.palette())), words.item()))
                    .placement(UI.Placement.TOP_LEFT)
                    .wrapLines(true)
                    .autoPreferredHeight(true)
                )
            );
    }

    /// Line wrapping for a text area, which has no SwingTree method, so this one Swing setter is
    /// called directly.
    static void softWrap(JTextArea area) {
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
    }

    /// Opens the `menu` of the button `pressed` came from, under it, its right edge on the
    /// button's: such a button is near the window's right edge, and a menu opening rightwards
    /// would leave the window. Pressing the button again closes the menu.
    ///
    /// Swing closes an open menu on a press anywhere outside it, before the button hears of the
    /// press. So the button notes when its menu closed, and the press that closed it opens nothing.
    ///
    /// @param open whether the menu is open, which this keeps up to date for the button's looks
    static void toggleBelow(InputEvent pressed, Var<Boolean> open, Supplier<JPopupMenu> menu) {
        if (!(pressed.getComponent() instanceof JComponent button)) return;
        if (Objects.equals(button.getClientProperty(MENU_CLOSED_AT), pressed.getWhen())) return;
        JPopupMenu shown = menu.get();
        shown.addPopupMenuListener(new PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(PopupMenuEvent event) { open.set(From.VIEW, true); }
            @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
                button.putClientProperty(MENU_CLOSED_AT, EventQueue.getMostRecentEventTime());
                open.set(From.VIEW, false);
            }
            @Override public void popupMenuCanceled(PopupMenuEvent event) {}
        });
        shown.show(button, button.getWidth() - shown.getPreferredSize().width, button.getHeight());
    }

    private static final String MENU_CLOSED_AT = "genies.menuClosedAt";

    static JMenuItem item(String text, boolean enabled, Runnable action) {
        JMenuItem item = new JMenuItem(text);
        item.setEnabled(enabled);
        item.addActionListener(_ -> action.run());
        return item;
    }

    /// A round dot of `size`.
    static UIForBox<JBox> dot(Val<Color> colour, int size) {
        return
            box().withPrefSize(size, size).withMinSize(size, size).withMaxSize(size, size)
            .withStyle(colour, (c, it) -> it.backgroundColor(c).borderRadius(size));
    }

    /// Text painted by the style engine, wrapped to the width it gets, in the `colour` of the
    /// theme's palette.
    static UIForBox<JBox> words(Val<Theme> theme, String text, int size, float weight, Function<Palette, Color> colour) {
        return words(theme, Val.of(text), size, weight, colour);
    }

    /// Text that changes, such as with the language, painted by the style engine, wrapped to the
    /// width it gets, in the `colour` of the theme's palette.
    static UIForBox<JBox> words(Val<Theme> theme, Val<String> text, int size, float weight, Function<Palette, Color> colour) {
        return
            box().withMinSize(0, 0)
            .withStyle(Themed.of(text, theme), (now, it) ->
                it.padding(1, 0, 1, 0)
                .text(t ->
                    t.content(StyledString.of(f -> f.family(now.fonts().FONT()).size(size).weight(weight).color(colour.apply(now.palette())), now.item()))
                    .placement(UI.Placement.TOP_LEFT)
                    .wrapLines(true)
                    .autoPreferredHeight(true)
                )
            );
    }

    /// A few words on a small rounded patch, such as "added by Rex".
    static UIForLabel<JLabel> tag(Val<Theme> theme, Val<String> text) {
        return
            label(text)
            .withStyle(theme, (now, it) -> it
                .backgroundColor(now.palette().RAISED())
                .borderRadius(8)
                .padding(2, 8, 2, 8)
                .componentFont(f -> f.family(now.fonts().FONT()).size(11).color(now.palette().SUBTEXT()))
            );
    }

    /// A button that reads as a link, in brass.
    static UIForButton<JButton> link(Val<Theme> theme, Val<String> text) {
        return
            button(text).group(Skin.ICON_BUTTON)
            .withStyle(theme, (now, it) -> it.padding(2, 0, 2, 0).componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().BRASS())));
    }

    /// A switch of two parts, No and Yes, as the one between a genie's pages in the header. The
    /// chosen part is lit; both are greyed while it cannot be changed.
    static UIForAnySwing<?, ?> yesOrNo(
        final Val<Theme> theme,
        final Val<Lang.Parts> words,
        final Val<Boolean> yes,
        final Val<Boolean> changeable,
        final Consumer<Boolean> choose
    ) {
        return eitherOr(theme, words.viewAsString(Lang.Parts::NO), words.viewAsString(Lang.Parts::YES), yes, changeable, choose);
    }

    /// A switch of two parts, `first` and `second`, such as No and Yes: `second` is chosen while
    /// `chosen` holds, and choosing a part says whether it was the second.
    static UIForAnySwing<?, ?> eitherOr(
        final Val<Theme> theme,
        final Val<String> first,
        final Val<String> second,
        final Val<Boolean> chosen,
        final Val<Boolean> changeable,
        final Consumer<Boolean> choose
    ) {
        return oneOf(theme, List.of(Choice.of(false, first), Choice.of(true, second)), chosen, changeable, Val.of(true), choose);
    }

    /// One part of a switch: the value choosing it chooses, its words, and what it says to a
    /// pointer that rests on it, if anything.
    record Choice<T>(T value, Val<String> words, Optional<Val<String>> tooltip) {
        static <T> Choice<T> of(T value, Val<String> words) { return new Choice<>(value, words, Optional.empty()); }
        static <T> Choice<T> of(T value, Val<String> words, Val<String> tooltip) { return new Choice<>(value, words, Optional.of(tooltip)); }
    }

    /// A switch of parts, one for each of `choices`, as the one between a genie's pages in the
    /// header: the part of the value `chosen` holds is lit, and choosing a part gives its value
    /// to `choose`. All are greyed while it cannot be changed.
    ///
    /// The parts stand in a row while `inARow` holds, and one under the other, as wide as each
    /// other, otherwise. The caller decides that from the width of the page, as the state has
    /// it: the switch never measures itself to choose.
    static <T> UIForBox<JBox> oneOf(
        final Val<Theme> theme,
        final List<Choice<T>> choices,
        final Val<T> chosen,
        final Val<Boolean> changeable,
        final Val<Boolean> inARow,
        final Consumer<T> choose
    ) {
        UIForBox<JBox> well =
            box().withLayout(inARow.viewAs(Layout.class, it -> it ? PARTS_IN_A_ROW : PARTS_ONE_UNDER_THE_OTHER))
            .withStyle(Themed.of(changeable, theme), (can, it) -> {
                Palette p = can.palette();
                // What cannot be changed cannot be pressed either, so it lies flat.
                return (can.item() ? Look.plate(p, it).border(1, p.BORDER()) : it.backgroundColor(p.SMOKE()).border(1, p.SMOKE())).borderRadius(11);
            });
        for (Choice<T> choice : choices) {
            UIForButton<JButton> part = part(theme, choice.words(), chosen.viewAs(Boolean.class, it -> it.equals(choice.value())), changeable, () -> choose.accept(choice.value()));
            well = well.add(choice.tooltip().map(part::withTooltip).orElse(part));
        }
        return well;
    }

    private static final Layout PARTS_IN_A_ROW =
        Layout.mig(LayoutConstraint.of("ins 2, gap 2"), LayoutConstraint.of(""), LayoutConstraint.of(""));
    private static final Layout PARTS_ONE_UNDER_THE_OTHER =
        Layout.mig(LayoutConstraint.of("fillx, wrap 1, ins 2, gap 2"), LayoutConstraint.of("[grow, fill]"), LayoutConstraint.of(""));

    /// How a part of a switch looks: whether it is chosen, and whether it can be changed.
    private record Part(boolean chosen, boolean changeable) {}

    /// One part of a switch: lit while chosen, and greyed, chosen or not, while it cannot be changed.
    private static UIForButton<JButton> part(Val<Theme> theme, Val<String> text, Val<Boolean> chosen, Val<Boolean> changeable, Runnable choose) {
        Val<Part> looks = Viewable.of(Part.class, chosen, changeable, Part::new);
        return
            button(text).group(Skin.ICON_BUTTON)
            .isEnabledIf(changeable)
            .withStyle(Themed.of(looks, theme), (themed, it) -> {
                Part part = themed.item();
                Palette p = themed.palette();
                return (part.changeable() ? Look.part(part.chosen(), p, it) : it.backgroundColor(part.chosen() ? p.CARD() : p.TRANSPARENT()))
                    .borderRadius(9)
                    .padding(4, 12, 4, 12)
                    .cursor(part.changeable() ? UI.Cursor.HAND : UI.Cursor.DEFAULT)
                    .componentFont(f -> f
                        .family(themed.fonts().FONT())
                        .size(12)
                        .weight(part.chosen() ? 2f : 1f)
                        .color(part.changeable() ? (part.chosen() ? p.TEXT() : p.SUBTEXT()) : dim(p.SUBTEXT()))
                    );
            })
            .onClick(_ -> choose.run());
    }

    /// `colour`, faded to step back.
    static Color dim(Color colour) {
        return withAlpha(colour, 110);
    }

    static Color withAlpha(Color colour, int alpha) {
        return new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), Math.max(0, Math.min(255, alpha)));
    }
}
