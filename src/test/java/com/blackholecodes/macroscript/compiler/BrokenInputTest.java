package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.compiler.Compiler.ActionBlockResolver;
import com.blackholecodes.macroscript.compiler.Compiler.SourceUnit;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The editor compiles the text after each pause in typing, so the compiler sees half-written
 * code all the time. It must report errors, never throw. This test compiles every prefix of
 * the example files (as if typed one character at a time) and many randomly damaged copies.
 */
class BrokenInputTest {

    private static final int DAMAGED_COPIES = 3000;
    private static final String NOISE = "(){}[];,.:\"=!<>&|+-*/%#@$\\ \n0123456789abcxyzif else while";

    private final Compiler compiler = new Compiler();

    @Test
    void compilingIncompleteOrDamagedCodeNeverThrows() throws IOException {
        List<String> sources = exampleSources();
        for (String source : sources) {
            for (int end = 0; end <= source.length(); end++) {
                compileWithoutThrowing(source.substring(0, end));
            }
        }
        Random random = new Random(42);
        for (int i = 0; i < DAMAGED_COPIES; i++) {
            compileWithoutThrowing(damage(sources.get(random.nextInt(sources.size())), random));
        }
    }

    private void compileWithoutThrowing(String source) {
        try {
            compiler.compile(new SourceUnit(null, source), ActionBlockResolver.NONE);
        } catch (RuntimeException | StackOverflowError e) {
            StringBuilder report = new StringBuilder("The compiler threw " + e + " for this source:\n" + source + "\n");
            for (StackTraceElement frame : e.getStackTrace()) {
                if (frame.getClassName().startsWith("com.blackholecodes")) {
                    report.append("  at ").append(frame).append('\n');
                }
            }
            fail(report.toString());
        }
    }

    /** A copy with a few characters deleted, replaced or inserted at random places. */
    private static String damage(String source, Random random) {
        StringBuilder text = new StringBuilder(source);
        int changes = 1 + random.nextInt(4);
        for (int i = 0; i < changes && !text.isEmpty(); i++) {
            int at = random.nextInt(text.length());
            char noise = NOISE.charAt(random.nextInt(NOISE.length()));
            switch (random.nextInt(3)) {
                case 0 -> text.deleteCharAt(at);
                case 1 -> text.setCharAt(at, noise);
                default -> text.insert(at, noise);
            }
        }
        return text.toString();
    }

    private static List<String> exampleSources() throws IOException {
        List<String> sources = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("examples"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".ms")).sorted().toList()) {
                sources.add(Files.readString(file));
            }
        }
        return sources;
    }
}
