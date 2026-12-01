package com.blackholecodes.macroscript.ide;

import javax.swing.SwingUtilities;
import java.io.PrintStream;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reports when the IDE stops responding, so the cause can be found on any machine.
 *
 * <p>Swing draws the window and handles clicks on one thread, the event dispatch thread.
 * When something blocks that thread, the window turns gray. This class watches it from a
 * background thread. When it has not responded for {@link #THRESHOLD}, the class prints what
 * the thread is doing to the error output (the Run window in IntelliJ). It also reports a
 * slow shutdown, which runs on other threads. When everything is quick it prints nothing.
 */
final class FreezeReporter {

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
