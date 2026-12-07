package com.blackholecodes.macroscript.diagnostics;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Collects the errors and warnings of one compilation.
 *
 * <p>Also in this file: {@link Severity}, {@link SourceRange}, {@link Diagnostic}.
 */
public final class Diagnostics {

    private final List<Diagnostic> items = new ArrayList<>();

    public void error(SourceRange range, String message) {
        items.add(new Diagnostic(Severity.ERROR, message, range, null));
    }

    public void warning(SourceRange range, String message) {
        items.add(new Diagnostic(Severity.WARNING, message, range, null));
    }

    public void add(Diagnostic diagnostic) {
        items.add(diagnostic);
    }

    public void addAll(List<Diagnostic> diagnostics) {
        items.addAll(diagnostics);
    }

    public boolean hasErrors() {
        return items.stream().anyMatch(Diagnostic::isError);
    }

    public int errorCount() {
        return (int) items.stream().filter(Diagnostic::isError).count();
    }

    /** The messages in source order. */
    public List<Diagnostic> all() {
        List<Diagnostic> sorted = new ArrayList<>(items);
        sorted.sort((a, b) -> Integer.compare(a.range().start(), b.range().start()));
        return Collections.unmodifiableList(sorted);
    }

    public enum Severity {
        ERROR,
        WARNING
    }

    /**
     * A span of source text.
     *
     * @param start  offset of the first character (0-based)
     * @param end    offset after the last character
     * @param line   line of the first character (1-based)
     * @param column column of the first character (0-based)
     */
    public record SourceRange(int start, int end, int line, int column) {

        /** A range for things that have no place in the source, such as a missing block. */
        public static final SourceRange NONE = new SourceRange(0, 0, 1, 0);

        public int length() {
            return Math.max(0, end - start);
        }

        /** A range that covers this range and the other one. */
        public SourceRange to(SourceRange other) {
            return start <= other.start
                    ? new SourceRange(start, Math.max(end, other.end), line, column)
                    : other.to(this);
        }
    }

    /**
     * A compile error or warning.
     *
     * @param severity error or warning
     * @param message  the text shown to the user
     * @param range    the source text the message is about
     * @param file     the file the message is about, or null for the file being compiled
     */
    public record Diagnostic(Severity severity, String message, SourceRange range, Path file) {

        public boolean isError() {
            return severity == Severity.ERROR;
        }

        /** The same message, attributed to a file. */
        public Diagnostic inFile(Path newFile) {
            return file != null ? this : new Diagnostic(severity, message, range, newFile);
        }

        /** One line of text in the form {@code file:line:column: error: message}. */
        public String format() {
            String where = (file == null ? "" : file.getFileName() + ":") + range.line() + ":" + (range.column() + 1);
            return where + ": " + severity.name().toLowerCase(java.util.Locale.ROOT) + ": " + message;
        }
    }
}
