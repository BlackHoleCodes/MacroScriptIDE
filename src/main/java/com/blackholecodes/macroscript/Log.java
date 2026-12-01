package com.blackholecodes.macroscript;

import java.io.PrintStream;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Prints what the IDE is doing, as it does it, to the error output. The lines show when the
 * IDE runs from a terminal or from IntelliJ, and go nowhere when it starts from the menu.
 *
 * <p>Each line has the time, the thread and the message:
 * <pre>
 * 14:02:11.348 [AWT-EventQueue-0] Opening project /home/me/macros...
 * 14:02:11.352 [AWT-EventQueue-0] Opening project /home/me/macros: done in 4 ms
 * </pre>
 * A step that can take time is logged when it starts and when it ends, so after a hang the
 * last line names the step. The thread name tells whether a step ran on the event thread
 * ({@code AWT-EventQueue-0}), the one thread that draws the window.
 *
 * <p>Logging is off until {@link #enable()} is called. The IDE turns it on; the command line
 * does not, so its output stays clean.
 */
public final class Log {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private static volatile PrintStream out;

    private Log() {
    }

    /** Turns logging on, to the error output. */
    public static void enable() {
        enable(System.err);
    }

    /** Turns logging on, to the given stream. */
    public static void enable(PrintStream stream) {
        out = stream;
    }

    public static boolean isEnabled() {
        return out != null;
    }

    /** Logs one line. */
    public static void info(String message) {
        PrintStream stream = out;
        if (stream != null) {
            stream.println(LocalTime.now().format(TIME) + " [" + Thread.currentThread().getName() + "] " + message);
        }
    }

    /**
     * Logs that a step starts, and when the returned object is closed, that it ended and how
     * long it took. Use it with try-with-resources:
     * <pre>
     * try (Log.Step step = Log.step("Loading the mapping")) {
     *     ...
     * }
     * </pre>
     */
    public static Step step(String description) {
        info(description + "...");
        return new Step(description, System.nanoTime());
    }

    /** A step that is running. Closing it logs that it ended. */
    public static final class Step implements AutoCloseable {

        private final String description;
        private final long startNanos;

        private Step(String description, long startNanos) {
            this.description = description;
            this.startNanos = startNanos;
        }

        @Override
        public void close() {
            info(description + ": done in " + (System.nanoTime() - startNanos) / 1_000_000 + " ms");
        }
    }
}
