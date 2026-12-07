package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.ide.IdeLauncher.FreezeReporter;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class FreezeReporterTest {

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final FreezeReporter reporter = new FreezeReporter(new PrintStream(output, true, StandardCharsets.UTF_8));

    @Test
    void reportsWhatBlocksTheEventThreadAndWhenItRecovers() throws Exception {
        reporter.watchEventThread();
        Thread.sleep(1000);
        SwingUtilities.invokeAndWait(FreezeReporterTest::blockForFiveSeconds);
        Thread.sleep(1500);

        String report = output.toString(StandardCharsets.UTF_8);
        assertTrue(report.contains("The window has not responded"), report);
        assertTrue(report.contains("FreezeReporterTest.blockForFiveSeconds"), "the report names the blocking method:\n" + report);
        assertTrue(report.contains("The window responds again"), report);
    }

    @Test
    void reportsNothingWhileTheEventThreadIsFree() throws Exception {
        reporter.watchEventThread();
        Thread.sleep(4000);
        assertTrue(output.toString(StandardCharsets.UTF_8).isEmpty());
    }

    private static void blockForFiveSeconds() {
        try {
            Thread.sleep(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
