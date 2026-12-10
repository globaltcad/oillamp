package dev.gui.view;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Line2D;

import javax.swing.JLayeredPane;

import dev.gui.model.ChatAttachment;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.UI;
import swingtree.UIForAnySwing;

/// A draft attachment with a remove button in its upper right corner, above the preview.
final class DraftAttachmentChip {

    private DraftAttachmentChip() {}

    static UIForAnySwing<?, ?> view(
        Val<Theme> theme,
        ChatAttachment file,
        Val<Boolean> removable,
        Val<String> removeLabel,
        Runnable remove
    ) {
        var hovered = Var.of(false);
        var focused = Var.of(false);
        var appearance = Themed.of(Viewable.of(Boolean.class, hovered, focused, (over, focus) -> over || focus), theme);
        return UI.of(new JLayeredPane())
            .withLayout("ins 0, gap 0")
            .onMouseEnter(UI.ComponentArea.ALL, _ -> hovered.set(true))
            .onMouseExit(UI.ComponentArea.ALL, _ -> hovered.set(false))
            .add("wmin 16, hmin 16", ViewPartsUtil.attachment(theme, file))
            .add("pos null 0 100% null",
                UI.button("")
                    .peek(it -> JLayeredPane.putLayer(it, JLayeredPane.PALETTE_LAYER))
                    .isEnabledIf(removable)
                    .withTooltip(removeLabel)
                    .peek(it -> it.getAccessibleContext().setAccessibleName(removeLabel.get()))
                    .onView(Viewable.cast(removeLabel), it ->
                        it.getComponent().getAccessibleContext().setAccessibleName(removeLabel.get())
                    )
                    .onFocusGain(_ -> focused.set(true))
                    .onFocusLoss(_ -> focused.set(false))
                    // Hide only the paint, so the remove button stays in the tab order.
                    .withStyle(appearance, (now, it) -> {
                        var p = now.palette();
                        var styled = it.prefSize(16, 16).minSize(16, 16).maxSize(16, 16)
                            .padding(0).borderRadius(6)
                            .border(0, p.TRANSPARENT())
                            .foundationColor(p.TRANSPARENT())
                            .backgroundColor(now.item() ? ViewPartsUtil.withAlpha(p.BORDER(), 128) : p.TRANSPARENT())
                            .cursor(UI.Cursor.HAND);
                        return now.item()
                                ? styled.painter(UI.Layer.FOREGROUND, g -> paintCross(g, it.componentWidth(), it.componentHeight(), p.SUBTEXT()))
                                : styled;
                    })
                    .onClick(_ -> remove.run())
            );
    }

    /// Draw the mark around the geometric centre in SwingTree's logical units.
    private static void paintCross(Graphics2D g, int width, int height, Color colour) {
        double x = width / 2.0, y = height / 2.0, arm = Math.min(width, height) * 0.15;
        g.setColor(colour);
        g.setStroke(new BasicStroke((float) (arm * 0.6), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x - arm, y - arm, x + arm, y + arm));
        g.draw(new Line2D.Double(x - arm, y + arm, x + arm, y - arm));
    }
}
