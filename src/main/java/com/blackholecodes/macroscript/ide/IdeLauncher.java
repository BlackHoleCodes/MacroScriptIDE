package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.Log;
import com.blackholecodes.macroscript.ide.IdeSettings.Themes;
import com.blackholecodes.macroscript.ide.editor.MacroScriptTokenMaker.MacroScriptLanguage;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Starts the IDE window. {@link com.blackholecodes.macroscript.Main} calls {@link #launch} when
 * the program is not run as a command line tool.
 *
 * <p>Where it fits: the IDE is a window around the same compiler and decompiler that the command
 * line uses. This class sets up the look (FlatLaf), creates the {@link IdeController} and shows
 * the window. It also turns on the terminal log ({@link com.blackholecodes.macroscript.Log}).
 *
 * <p><b>About Swing threads.</b> Swing draws the window and handles clicks on one thread, the
 * "event dispatch thread". Code that touches the window must run there, which is what
 * {@code SwingUtilities.invokeLater(() -> ...)} does: it queues the code in the
 * {@code () -> ...} (a lambda, a small function written in place) to run on that thread. If
 * that thread is busy for long, the window freezes; {@link FreezeReporter} prints what it is
 * doing when that happens.
 *
 * <p>Also in this file: {@link FreezeReporter}.
 */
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
        if (project.isPresent()) {
            Log.info("Project folder from the command line: " + project.get());
        }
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

    /**
     * Reports when the IDE stops responding, so the cause can be found on any machine.
     *
     * <p>Swing draws the window and handles clicks on one thread, the event dispatch thread.
     * When something blocks that thread, the window turns gray. This class watches it from a
     * background thread. When it has not responded for {@link #THRESHOLD}, the class prints what
     * the thread is doing to the error output (the Run window in IntelliJ). It also reports a
     * slow shutdown, which runs on other threads. When everything is quick it prints nothing.
     */
    static final class FreezeReporter {

        /** How long the window may be unresponsive before it is reported. */
        static final Duration THRESHOLD = Duration.ofSeconds(3);
        private static final Duration CHECK_INTERVAL = Duration.ofMillis(500);

        private final PrintStream out;
        /** When the event thread last answered a check, from System.nanoTime(). */
        private final AtomicLong lastAnswer = new AtomicLong(System.nanoTime());
        private volatile Thread eventThread;

        FreezeReporter(PrintStream out) {
            this.out = out;
        }

        /** Starts watching the event dispatch thread. */
        void watchEventThread() {
            Thread watcher = new Thread(this::watch, "MacroScript freeze reporter");
            watcher.setDaemon(true);
            watcher.start();
        }

        /**
         * Prints every thread's stack if the program has not ended after {@link #THRESHOLD}.
         * Call it just before {@code System.exit}.
         */
        void watchShutdown() {
            Thread watcher = new Thread(() -> {
                sleep(THRESHOLD);
                out.println("[MacroScript] Closing has taken more than " + THRESHOLD.toSeconds()
                        + " s. What each thread is doing:");
                for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
                    printStack(entry.getKey(), entry.getValue());
                }
            }, "MacroScript shutdown reporter");
            watcher.setDaemon(true);
            watcher.start();
        }

        private void watch() {
            boolean frozen = false;
            long frozenSince = 0;
            while (true) {
                SwingUtilities.invokeLater(() -> {
                    eventThread = Thread.currentThread();
                    lastAnswer.set(System.nanoTime());
                });
                sleep(CHECK_INTERVAL);
                long silentNanos = System.nanoTime() - lastAnswer.get();
                if (!frozen && silentNanos > THRESHOLD.toNanos()) {
                    frozen = true;
                    frozenSince = lastAnswer.get();
                    Thread thread = eventThread;
                    out.println("[MacroScript] The window has not responded for " + THRESHOLD.toSeconds()
                            + " s. The event thread is doing this:");
                    if (thread != null) {
                        printStack(thread, thread.getStackTrace());
                    } else {
                        // Swing has not started yet, so the cause is on another thread.
                        out.println("  It has not started yet. What each thread is doing:");
                        Thread.getAllStackTraces().forEach(this::printStack);
                    }
                } else if (frozen && silentNanos < CHECK_INTERVAL.toNanos() * 2) {
                    frozen = false;
                    long seconds = Duration.ofNanos(lastAnswer.get() - frozenSince).toSeconds();
                    out.println("[MacroScript] The window responds again, after about " + seconds + " s.");
                }
            }
        }

        private void printStack(Thread thread, StackTraceElement[] stack) {
            out.println("  Thread \"" + thread.getName() + "\" (" + thread.getState() + ")");
            for (StackTraceElement frame : stack) {
                out.println("    at " + frame);
            }
        }

        private static void sleep(Duration duration) {
            try {
                Thread.sleep(duration.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
