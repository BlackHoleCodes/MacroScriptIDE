package com.blackholecodes.macroscript.decompiler;

import com.blackholecodes.macroscript.decompiler.Decompilation.UnrepresentableException;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds MacroScript source text line by line, with four-space indentation. The decompiler
 * writes all its output through this class.
 * <pre>
 * SourceWriter out = new SourceWriter();
 * out.open("actions {");      // writes the line and indents what follows
 * out.line("vibrate(SHORT_BUZZ);");
 * out.close("}");             // un-indents and writes the line
 * </pre>
 *
 * <p>Also in this file: {@link StringLiterals}, {@link JsonSource}, {@link DictionaryLiterals},
 * {@link MetaLines}.
 */
public final class SourceWriter {

    private static final String INDENT = "    ";

    private final StringBuilder text = new StringBuilder();
    private int depth;

    SourceWriter line(String line) {
        text.append(INDENT.repeat(depth)).append(line).append('\n');
        return this;
    }

    SourceWriter blankLine() {
        text.append('\n');
        return this;
    }

    /** Writes a line that ends with an opening brace, and indents the lines after it. */
    SourceWriter open(String line) {
        line(line);
        depth++;
        return this;
    }

    /** Ends an indented part with a line such as "}" or "} else {". */
    SourceWriter close(String line) {
        depth = Math.max(0, depth - 1);
        return line(line);
    }

    /** Ends an indented part and starts the next one, as for "} else {". */
    SourceWriter reopen(String line) {
        close(line);
        depth++;
        return this;
    }

    /** Adds text that was written by another writer, indented to the current depth. */
    SourceWriter append(SourceWriter other) {
        for (String line : other.toString().split("\n", -1)) {
            if (!line.isEmpty()) {
                line(line);
            }
        }
        return this;
    }

    boolean isEmpty() {
        return text.isEmpty();
    }

    @Override
    public String toString() {
        return text.toString();
    }

    /** Writes MacroScript string literals. */
    public static final class StringLiterals {

        private StringLiterals() {
        }

        /**
         * A string literal whose value is exactly {@code text}: quotes, backslashes, line breaks,
         * tabs and {@code ${} are escaped.
         */
        public static String quote(String text) {
            StringBuilder out = new StringBuilder(text.length() + 2).append('"');
            for (int i = 0; i < text.length(); i++) {
                appendEscaped(out, text, i);
            }
            return out.append('"').toString();
        }

        /** Appends one character of plain text with the escapes a string literal needs. */
        static void appendEscaped(StringBuilder out, String text, int index) {
            char c = text.charAt(index);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                case '$' -> out.append(index + 1 < text.length() && text.charAt(index + 1) == '{' ? "\\$" : "$");
                default -> out.append(c);
            }
        }
    }

    /** Writes JSON values as MacroScript literals, for {@code raw(...)} and object parameters. */
    public static final class JsonSource {

        private JsonSource() {
        }

        public static String literal(JsonNode node) {
            if (node == null || node.isNull()) {
                return "null";
            }
            if (node.isTextual()) {
                return StringLiterals.quote(node.asText());
            }
            if (node.isBoolean()) {
                return Boolean.toString(node.booleanValue());
            }
            if (node.isIntegralNumber()) {
                return node.bigIntegerValue().toString();
            }
            if (node.isNumber()) {
                return decimal(node.doubleValue());
            }
            if (node.isArray()) {
                List<String> elements = new ArrayList<>();
                for (JsonNode element : node) {
                    elements.add(literal(element));
                }
                return "[" + String.join(", ", elements) + "]";
            }
            List<String> entries = new ArrayList<>();
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                entries.add(StringLiterals.quote(field.getKey()) + ": " + literal(field.getValue()));
            }
            return entries.isEmpty() ? "{}" : "{" + String.join(", ", entries) + "}";
        }

        /** A decimal literal. It always has a decimal point, so it reads back as a decimal. */
        public static String decimal(double value) {
            String text = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
            return text.contains(".") ? text : text + ".0";
        }
    }

    /** Writes the {@code dictionary} value of a dict or array variable as a MacroScript literal. */
    static final class DictionaryLiterals {

        private DictionaryLiterals() {
        }

        /** {@code {"a": 1}} or {@code [1, 2]} for {@code {"entries": [...], "isArray": ...}}. */
        static String literal(JsonNode dictionary) {
            boolean isArray = dictionary.path("isArray").asBoolean();
            List<String> parts = new ArrayList<>();
            for (JsonNode entry : dictionary.path("entries")) {
                String value = value(entry.path("variable"));
                parts.add(isArray ? value : StringLiterals.quote(entry.path("key").asText()) + ": " + value);
            }
            return isArray ? "[" + String.join(", ", parts) + "]" : "{" + String.join(", ", parts) + "}";
        }

        private static String value(JsonNode variable) {
            return switch (variable.path("type").asText()) {
                case "StringValue" -> StringLiterals.quote(variable.path("textValue").asText());
                case "IntegerValue" -> Long.toString(variable.path("intValue").asLong());
                case "DecimalValue" -> JsonSource.decimal(variable.path("decimalValue").asDouble());
                case "BooleanValue" -> Boolean.toString(variable.path("booleanValue").asBoolean());
                case "Dictionary" -> literal(variable);
                default -> throw new UnrepresentableException("Unknown dictionary entry type " + variable.path("type").asText());
            };
        }
    }

    /** Writes the comment and {@code @disabled} of an item on the lines before its statement. */
    static final class MetaLines {

        private MetaLines() {
        }

        static void write(JsonNode item, SourceWriter out) {
            String comment = item.path("m_comment").asText("");
            if (!comment.isBlank()) {
                if (comment.contains("*/")) {
                    out.line("@comment(" + StringLiterals.quote(comment) + ")");
                } else if (comment.contains("\n")) {
                    out.line("/**");
                    for (String line : comment.split("\n")) {
                        out.line(" * " + line);
                    }
                    out.line(" */");
                } else {
                    out.line("/** " + comment + " */");
                }
            }
            if (item.path("m_isDisabled").asBoolean()) {
                out.line("@disabled");
            }
        }
    }
}
