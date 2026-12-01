package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.ide.editor.MacroScriptLanguage;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Toolkit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Starts the IDE window. */
public final class IdeLauncher {

    private IdeLauncher() {
    }

    /**
     * @param args an optional project folder to open
     */
    public static void launch(String[] args) {
        Optional<Path> project = args.length > 0 && Files.isDirectory(Path.of(args[0]))
                ? Optional.of(Path.of(args[0]))
                : Optional.empty();
        // Start AWT on this thread first. On Linux, AWT names the app's windows after the
        // thread that starts it, and the menu entry made by install.sh looks for that name.
        Toolkit.getDefaultToolkit();
        FreezeReporter freezeReporter = new FreezeReporter(System.err);
        freezeReporter.watchEventThread();
        SwingUtilities.invokeLater(() -> {
            IdeSettings settings = new IdeSettings();
            Themes.apply(settings.darkTheme());
            MacroScriptLanguage.register();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> SwingUtilities.invokeLater(() ->
                    JOptionPane.showMessageDialog(null, "Something went wrong: " + error,
                            "MacroScript IDE", JOptionPane.ERROR_MESSAGE)));
            new IdeController(settings, freezeReporter).start(project.or(settings::lastProject));
        });
    }
}
