package dev.gui.view;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.io.Serial;
import java.util.Optional;
import javax.swing.JComponent;

import io.nayuki.qrcodegen.QrCode;

/// A QR code of one text, such as a new AG-UI token, for a phone to read off the screen: dark
/// modules on a light ground, with the quiet zone of four modules around them that a reader
/// needs, each module a whole number of pixels so that none blurs.
final class QrCodeView extends JComponent {

    @Serial private static final long serialVersionUID = 1L;

    /// The modules of light ground around the code, as the standard asks.
    private static final int QUIET_ZONE = 4;
    /// The pixels of a module the view asks for.
    private static final int MODULE = 4;
    private static final Color DARK = new Color(0x14, 0x12, 0x1C);
    private static final Color LIGHT = new Color(0xFA, 0xF8, 0xF2);

    private transient Optional<QrCode> code = Optional.empty();

    /// Shows the code of `text`, or none while it is empty.
    void show(String text) {
        code = text.isEmpty() ? Optional.empty() : Optional.of(QrCode.encodeText(text, QrCode.Ecc.MEDIUM));
        revalidate();
        repaint();
    }

    private int modules() { return code.map(it -> it.size + 2 * QUIET_ZONE).orElse(0); }

    @Override public Dimension getPreferredSize() { return new Dimension(modules() * MODULE, modules() * MODULE); }
    @Override public Dimension getMinimumSize() { return getPreferredSize(); }
    @Override public Dimension getMaximumSize() { return getPreferredSize(); }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (code.isEmpty()) return;
        QrCode qr = code.get();
        int modules = modules();
        int scale = Math.max(1, Math.min(getWidth(), getHeight()) / modules);
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setColor(LIGHT);
        g.fillRect(0, 0, modules * scale, modules * scale);
        g.setColor(DARK);
        for (int y = 0; y < qr.size; y++)
            for (int x = 0; x < qr.size; x++)
                if (qr.getModule(x, y))
                    g.fillRect((x + QUIET_ZONE) * scale, (y + QUIET_ZONE) * scale, scale, scale);
        g.dispose();
    }
}
