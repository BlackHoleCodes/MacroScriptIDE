package com.blackholecodes.macroscript;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class LogTest {

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    @AfterEach
    void turnLoggingOff() {
        Log.enable(null);
    }

    @Test
    void writesNothingUntilEnabled() {
        Log.enable(null);
        Log.info("hidden");
        assertTrue(output.toString(StandardCharsets.UTF_8).isEmpty());
    }

    @Test
    void stepLogsItsStartAndEndWithTheThreadName() {
        Log.enable(new PrintStream(output, true, StandardCharsets.UTF_8));
        try (Log.Step step = Log.step("Loading things")) {
            Log.info("inside");
        }
        String[] lines = output.toString(StandardCharsets.UTF_8).split("\\R");
        String thread = "[" + Thread.currentThread().getName() + "] ";
        assertTrue(lines[0].matches("\\d\\d:\\d\\d:\\d\\d\\.\\d{3} .*") && lines[0].endsWith(thread + "Loading things..."), lines[0]);
        assertTrue(lines[1].endsWith(thread + "inside"), lines[1]);
        assertTrue(lines[2].matches(".*Loading things: done in \\d+ ms"), lines[2]);
    }
}
