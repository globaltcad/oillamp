package dev.gui.view;

import java.io.File;
import java.util.function.BiPredicate;

import javax.swing.JFileChooser;

/// Asks where to save a file, and never settles on one that exists without asking about it.
/// Swing's own chooser approves an existing file without a word, and saving would then replace it.
///
/// While the answer is no, the chooser stays open, where the user can type another name.
final class SaveFileChooser extends JFileChooser {

    private final BiPredicate<SaveFileChooser, File> mayReplace;

    /// @param mayReplace asks the user, over this chooser, whether the file that exists may be replaced
    SaveFileChooser(BiPredicate<SaveFileChooser, File> mayReplace) {
        this.mayReplace = mayReplace;
    }

    @Override public void approveSelection() {
        File chosen = getSelectedFile();
        if (getDialogType() == SAVE_DIALOG && chosen != null && chosen.exists() && !mayReplace.test(this, chosen)) return;
        super.approveSelection();
    }
}
