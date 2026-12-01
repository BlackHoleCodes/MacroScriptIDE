package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.Log;
import com.blackholecodes.macroscript.ide.editor.MacroScriptLanguage;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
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
        Log.enable();
        Log.info("Starting MacroScript IDE");
        logEnvironment();
        Optional<Path> project = args.length > 0 && Files.isDirectory(Path.of(args[0]))
                ? Optional.of(Path.of(args[0]))
                : Optional.empty();
        project.ifPresent(folder -> Log.info("Project folder from the command line: " + folder));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> Log.info("Java is shutting down"), "shutdown log"));

        // Start AWT on this thread first. On Linux, AWT names the app's windows after the
        // thread that starts it, and the menu entry made by install.sh looks for that name.
        try (Log.Step step = Log.step("Starting AWT (the Java window system)")) {
            Toolkit.getDefaultToolkit();
        }
        logScreens();
        FreezeReporter freezeReporter = new FreezeReporter(System.err);
        freezeReporter.watchEventThread();
        SwingUtilities.invokeLater(() -> {
            IdeSettings settings = new IdeSettings();
            try (Log.Step step = Log.step("Setting the " + (settings.darkTheme() ? "dark" : "light") + " theme")) {
                Themes.apply(settings.darkTheme());
            }
            MacroScriptLanguage.register();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                Log.info("Unexpected error on thread " + thread.getName() + ": " + error);
                error.printStackTrace();
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null, "Something went wrong: " + error,
                        "MacroScript IDE", JOptionPane.ERROR_MESSAGE));
            });
            IdeController controller;
            try (Log.Step step = Log.step("Building the main window")) {
                controller = new IdeController(settings, freezeReporter);
            }
            controller.start(project.or(settings::lastProject));
        });
    }

    /** Logs the Java and desktop details that decide how the window behaves. */
    private static void logEnvironment() {
        Log.info("Java " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ") from "
                + System.getProperty("java.home"));
        Log.info("System: " + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + ", desktop " + env("XDG_CURRENT_DESKTOP") + ", session " + env("XDG_SESSION_TYPE")
                + ", DISPLAY " + env("DISPLAY") + ", WAYLAND_DISPLAY " + env("WAYLAND_DISPLAY"));
        Log.info("Scaling settings: GDK_SCALE " + env("GDK_SCALE") + ", QT_SCALE_FACTOR " + env("QT_SCALE_FACTOR")
                + ", sun.java2d.uiScale " + System.getProperty("sun.java2d.uiScale", "(not set)"));
    }

    /** Logs each screen's size and scale, as Java sees them. */
    private static void logScreens() {
        if (GraphicsEnvironment.isHeadless()) {
            Log.info("No screen: Java runs headless");
            return;
        }
        for (GraphicsDevice screen : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
            GraphicsConfiguration config = screen.getDefaultConfiguration();
            Log.info("Screen " + screen.getIDstring() + ": " + config.getBounds().width + "x" + config.getBounds().height
                    + ", scale " + config.getDefaultTransform().getScaleX());
        }
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? "(not set)" : value;
    }
}
