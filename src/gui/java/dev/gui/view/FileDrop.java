package dev.gui.view;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sprouts.From;
import sprouts.Val;
import sprouts.Var;
import swingtree.DragDropComponentConf;

import javax.swing.JComponent;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Point;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/// Files the user drags from their file manager onto a genie's conversation: a loose transfer
/// in the chat, or a draft attachment in the composer.
///
/// Every part of the conversation that should take files is made a drop site with [#on]. AWT
/// hands a drag to the innermost component under the pointer that has a site, and Swing gives
/// one to every text area, for text. Over the composer, the drag would leave the conversation
/// and be refused. The composer is therefore a site of this kind too, and still takes text in
/// where it is dropped.
///
/// While files are over a site that takes them, [#destination()] says what letting go does.
/// AWT may report entering the next site before leaving the previous one, so keep the most
/// recently entered site until it too is left.
///
/// A file the user drags out of the genie's outbox is refused, so the genie is not given back its
/// own file. It stays refused until it leaves the site or is dropped: when the user lets go of it
/// over the conversation, AWT ends the drag, and only then tells the site once more that it is
/// over it.
final class FileDrop {

    private static final Logger LOG = LoggerFactory.getLogger(FileDrop.class);

    private final Val<Boolean> open;
    private final Val<Boolean> outbound;
    private final Consumer<Path> give;
    enum Destination { NONE, INBOX, DRAFT }

    private final Var<Destination> destination = Var.of(Destination.NONE);
    /// The sites the dragged files are over, most recently entered last.
    private final LinkedHashMap<Component, Destination> over = new LinkedHashMap<>();
    /// The sites a file dragged out of the outbox is over, which refuse it.
    private final Set<Component> outboxOver = new HashSet<>();

    /// @param open     whether the genie can be given files now: awake, in a conversation
    /// @param outbound whether the user drags a file out of the genie's outbox now
    /// @param give     gives the genie one file, or tells the user why it cannot
    FileDrop(Val<Boolean> open, Val<Boolean> outbound, Consumer<Path> give) {
        this.open = open;
        this.outbound = outbound;
        this.give = give;
    }

    Val<Destination> destination() { return destination; }

    /// Makes `site` take the files dropped on it, and a text area the text too.
    <C extends JComponent> DragDropComponentConf<C> on(DragDropComponentConf<C> site) {
        return on(site, Destination.INBOX, open, give);
    }

    <C extends JComponent> DragDropComponentConf<C> onDraft(DragDropComponentConf<C> site, Val<Boolean> canAttach, Consumer<Path> attach) {
        return on(site, Destination.DRAFT, canAttach, attach);
    }

    private <C extends JComponent> DragDropComponentConf<C> on(
        DragDropComponentConf<C> site,
        Destination where,
        Val<Boolean> allowsFiles,
        Consumer<Path> receive
    ) {
        return site
            .onDragEnter(it -> {
                if (outbound.get()) outboxOver.add(it.getComponent());
                consider(it.getComponent(), it.getEvent(), where, allowsFiles.get());
            })
            .onDragOver(it -> consider(it.getComponent(), it.getEvent(), where, allowsFiles.get()))
            .onDropActionChanged(it -> consider(it.getComponent(), it.getEvent(), where, allowsFiles.get()))
            .onDragExit(it -> exit(it.getComponent()))
            .onDrop(it -> drop(it.getComponent(), it.getEvent(), allowsFiles.get(), receive));
    }

    private void exit(Component site) {
        outboxOver.remove(site);
        leave(site);
    }

    private void consider(Component site, DropTargetDragEvent drag, Destination where, boolean allowsFiles) {
        if (outboxOver.contains(site) || outbound.get()) {
            drag.rejectDrag();
            leave(site);
        } else if (allowsFiles && offersFiles(drag.getCurrentDataFlavors())) {
            drag.acceptDrag(DnDConstants.ACTION_COPY);
            over.put(site, where);
            showDestination();
        } else {
            if (takesText(site) && drag.isDataFlavorSupported(DataFlavor.stringFlavor))
                drag.acceptDrag(DnDConstants.ACTION_COPY);
            else
                drag.rejectDrag();
            leave(site);
        }
    }

    private void leave(Component site) {
        over.remove(site);
        showDestination();
    }

    private void showDestination() {
        destination.set(From.VIEW, over.isEmpty() ? Destination.NONE : over.lastEntry().getValue());
    }

    /// Delivers dropped files to this site, or puts text on a text area where it fell.
    /// A drag that offered files but brings none, such as a link from a browser, can still be
    /// text.
    private void drop(Component site, DropTargetDropEvent drop, boolean allowsFiles, Consumer<Path> receive) {
        over.clear();
        showDestination();
        boolean ours = outboxOver.remove(site) || outbound.get();
        boolean files = !ours && allowsFiles && offersFiles(drop.getCurrentDataFlavors());
        boolean text = !ours && takesText(site) && drop.isDataFlavorSupported(DataFlavor.stringFlavor);
        if (!files && !text) {
            drop.rejectDrop();
            return;
        }
        drop.acceptDrop(DnDConstants.ACTION_COPY);
        try {
            Transferable dropped = drop.getTransferable();
            List<Path> given = files ? filesIn(dropped) : List.of();
            if (!given.isEmpty()) {
                given.forEach(receive);
                drop.dropComplete(true);
            } else if (text) {
                putText((JTextComponent) site, drop.getLocation(), (String) dropped.getTransferData(DataFlavor.stringFlavor));
                drop.dropComplete(true);
            } else {
                drop.dropComplete(false);
            }
        } catch (UnsupportedFlavorException | IOException | RuntimeException unreadable) {
            LOG.warn("Could not read what was dropped on the conversation", unreadable);
            drop.dropComplete(false);
        }
    }

    private static boolean takesText(Component site) {
        return site instanceof JTextComponent text && text.isEditable() && text.isEnabled();
    }

    private static boolean offersFiles(DataFlavor[] flavors) {
        for (DataFlavor flavor : flavors)
            if (flavor.equals(DataFlavor.javaFileListFlavor) || isUriList(flavor)) return true;
        return false;
    }

    /// A list of URIs, one per line, which file managers offer for the files they drag, as text.
    /// Java turns it into a [DataFlavor#javaFileListFlavor] on most desktops; it is read when
    /// Java does not.
    private static boolean isUriList(DataFlavor flavor) {
        return flavor.isMimeTypeEqual("text/uri-list") && flavor.getRepresentationClass() == String.class;
    }

    /// The local files among what was dropped, in the order they came.
    static List<Path> filesIn(Transferable dropped) throws UnsupportedFlavorException, IOException {
        if (dropped.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
            List<Path> files = new ArrayList<>();
            for (Object file : (List<?>) dropped.getTransferData(DataFlavor.javaFileListFlavor))
                if (file instanceof File it) files.add(it.toPath());
            return files;
        }
        for (DataFlavor flavor : dropped.getTransferDataFlavors())
            if (isUriList(flavor) && dropped.getTransferData(flavor) instanceof String uris) return filesIn(uris);
        return List.of();
    }

    /// The local files a `text/uri-list` names: one URI a line, comments starting with `#`.
    /// Anything that is not a `file:` URI is left out.
    static List<Path> filesIn(String uriList) {
        List<Path> files = new ArrayList<>();
        for (String line : uriList.lines().map(String::strip).toList()) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            try {
                URI uri = new URI(line);
                if ("file".equalsIgnoreCase(uri.getScheme())) files.add(Path.of(uri));
            } catch (Exception notALocalFile) {
                // Left out.
            }
        }
        return files;
    }

    /// Puts `text` into `area` where it was dropped, as the text area's own drop would.
    private static void putText(JTextComponent area, Point at, @Nullable String text) {
        if (text == null) return;
        int position = area.viewToModel2D(at);
        if (position >= 0) area.setCaretPosition(position);
        area.replaceSelection(text);
        area.requestFocusInWindow();
    }
}
