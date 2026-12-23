package dev.gui.view;

import java.awt.Color;
import java.awt.Font;
import java.util.List;
import java.util.function.Function;

import javax.swing.JButton;

import dev.gui.model.Palette;

import sprouts.Val;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.UIForButton;
import swingtree.api.Layout;
import swingtree.components.JBox;
import swingtree.layout.LayoutConstraint;
import swingtree.layout.MigAddConstraint;

import static swingtree.UI.*;

/// The settings pages' way to explain something at length: a small round `?` beside what it
/// explains, which unfolds a panel of a few paragraphs under it, and folds it away again. For
/// how a mechanism works, what a technical word means, and when a setting is needed at all, so
/// that the page itself can stay short.
///
/// The panel unfolds in the two acts of [Unfolding]: it opens, then its words fade in; folding
/// away plays the same backwards. The `?` is pressed in while the panel is open.
///
/// <pre>
///   WEB PAGES THAT MAY USE IT (?)          ← [#headed], or [#button] beside a title of its own
///   ┌──────────────────────────────────┐
///   │ WHAT IS THIS                     │   ← [Paragraph#heading]
///   │ A web page's origin is …         │   ← [Paragraph#strong], [Paragraph#plain]
///   └──────────────────────────────────┘
/// </pre>
///
/// One explanation explains one thing: each `?` has its own, and its own state of unfolding.
final class Explanation {

    static final int SIZE = 22;
    /// The gap between what is explained and its `?`.
    static final int GAP = 10;
    /// The size of the font of a section's heading, by which [#headed] measures it.
    static final int HEADING_SIZE = 11;
    static final float HEADING_SPACING = 0.14f;

    /// One paragraph of an explanation: its words, their size, weight and colour.
    record Paragraph(Val<String> text, int size, float weight, Function<Palette, Color> colour) {
        /// A small heading over what follows, such as "How it works".
        static Paragraph heading(Val<String> text) { return new Paragraph(text, 11, 2f, Palette::SUBTEXT); }
        /// The gist, which stands out.
        static Paragraph strong(Val<String> text) { return new Paragraph(text, 12, 2f, Palette::BRASS); }
        static Paragraph plain(Val<String> text) { return new Paragraph(text, 12, 1f, Palette::TEXT); }
    }

    private final Val<Theme> theme;
    private final Val<Palette> palette;
    /// What the `?` says to a pointer, by whether the panel is open; held as a field, as a view
    /// is observed only weakly by what it views.
    private final Val<String> tooltip;
    /// Whether the user wants it unfolded, and how far it has unfolded on its way there.
    private final Folding fold = new Folding();

    /// What the `?` says to a pointer that rests on it, while the panel is folded and while it is open.
    private record Tooltips(String unfoldIt, String foldItAway) {}

    /// @param unfoldIt   what the `?` says while the panel is folded, such as "How host access works"
    /// @param foldItAway what it says while the panel is open
    Explanation(Val<Theme> theme, Val<Palette> palette, Val<String> unfoldIt, Val<String> foldItAway) {
        this.theme = theme;
        this.palette = palette;
        Val<Tooltips> both = Viewable.of(Tooltips.class, unfoldIt, foldItAway, Tooltips::new);
        this.tooltip = Viewable.of(String.class, fold.open(), both, (open, said) -> open ? said.foldItAway() : said.unfoldIt());
    }

    /// The `?`, which unfolds the explanation, and folds it away again. Pressed in while it is unfolded.
    UIForButton<JButton> button() {
        return
            UI.button("?").group(Skin.ICON_BUTTON)
            .withTooltip(tooltip)
            .withStyle(Themed.of(fold.open(), theme), (themed, it) -> {
                boolean open = themed.item();
                Palette p = themed.palette();
                return Look.pressedIn(open, p, it
                    .prefSize(SIZE, SIZE).minSize(SIZE, SIZE).maxSize(SIZE, SIZE)
                    .padding(0)
                    .borderRadius(11)
                    .border(1, p.BORDER())
                    .backgroundColor(p.TRANSPARENT())
                    .cursor(UI.Cursor.HAND)
                    .componentFont(f -> f.family(themed.fonts().FONT()).size(12).weight(2f).color(Look.ink(open, p, p.SUBTEXT()))));
            })
            .onClick(_ -> fold.toggle());
    }

    /// The explanation, in a panel that opens as tall as its words, as far as it has unfolded;
    /// the words are laid out as tall as they are all along, and the panel shows as much of
    /// them as it is tall. The gap above it opens with it, so that it does not come at once either.
    UIForBox<JBox> panel(List<Paragraph> paragraphs) {
        UIForBox<JBox> words = box("fillx, wrap 1, ins 14 16 16 16, gap 10", "[grow]");
        for (Paragraph paragraph : paragraphs) words = words.add("growx, wmin 0", faded(paragraph));
        return fold.around(words, 8, it -> it.withStyle(palette, (p, style) -> style.backgroundColor(p.SMOKE()).borderRadius(12)));
    }

    /// A section's `heading` with the `?` right after its words, and the explanation under both.
    /// The heading wraps on a page too narrow for it, and the `?` stays beside it: the heading's
    /// column is as wide as its words in the font of a section's heading, measured from the font, never from the page.
    UIForBox<JBox> headed(UIForAnySwing<?, ?> heading, Val<String> headingText, List<Paragraph> paragraphs) {
        Val<Layout> beside = Viewable.of(Layout.class, headingText, theme, (text, now) -> {
            // Headings are spaced out by HEADING_SPACING of their size between letters, which
            // the font's own widths do not know of.
            Font font = new Font(now.fonts().FONT(), Font.BOLD, HEADING_SIZE);
            int wide = (int) Math.ceil(ViewPartsUtil.textWidth(font, text) + text.length() * HEADING_SIZE * HEADING_SPACING) + 6;
            return Layout.mig(
                LayoutConstraint.of("ins 0, gap " + GAP + " 0"), LayoutConstraint.of("[0:" + wide + ":" + wide + "][]"), LayoutConstraint.of("")
            ).withChildConstraints(MigAddConstraint.of("growx, wmin 0, aligny bottom"), MigAddConstraint.of("aligny bottom, gapbottom -5"));
        });
        return
            box("fillx, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
            .add("growx, wmin 0", box().withLayout(beside).add(heading).add(button()))
            .add("growx, wmin 0", panel(paragraphs));
    }

    /// A paragraph, as faded in as it has unfolded, wrapped to the width it gets. A text area
    /// that cannot be typed in, rather than words painted by the style engine: it knows how tall
    /// its words are from its width alone, before they were ever painted, and so the panel knows
    /// from the start how far to open.
    private UIForAnySwing<?, ?> faded(Paragraph paragraph) {
        return
            textArea(paragraph.text()).peek(ViewPartsUtil::softWrap)
            .isEditableIf(false)
            .isFocusableIf(false)
            .withStyle(Themed.of(fold.unfolding(), theme), (themed, it) -> {
                Color shade = ViewPartsUtil.withAlpha(paragraph.colour().apply(themed.palette()), (int) Math.round(255 * themed.item().words()));
                return it
                    .backgroundColor(themed.palette().TRANSPARENT())
                    .border(0, themed.palette().TRANSPARENT())
                    .padding(0)
                    .cursor(UI.Cursor.DEFAULT)
                    .componentFont(f -> f.family(themed.fonts().FONT()).size(paragraph.size()).weight(paragraph.weight()).color(shade));
            });
    }
}
