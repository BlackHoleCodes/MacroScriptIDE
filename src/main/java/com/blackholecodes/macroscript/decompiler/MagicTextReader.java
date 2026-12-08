package com.blackholecodes.macroscript.decompiler;

import com.blackholecodes.macroscript.decompiler.Decompilation.LoopAliases;
import com.blackholecodes.macroscript.decompiler.Decompilation.UnrepresentableException;
import com.blackholecodes.macroscript.decompiler.SourceWriter.StringLiterals;
import com.blackholecodes.macroscript.mapping.Mapping.SystemValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns MacroDroid magic text back into MacroScript: the reverse of the compiler's MagicText.
 *
 * <p>For example {@code "Hi {lv=name}"} becomes {@code "Hi ${name}"} and
 * {@code "{lv=count}*2"} becomes {@code count * 2}. Codes that MacroScript cannot name stay as
 * they are, because the compiler copies text in braces to the output unchanged.
 *
 * <p>Also in this file: {@link ArithmeticReader}.
 */
final class MagicTextReader {

    private final Decompilation decompilation;

    MagicTextReader(Decompilation decompilation) {
        this.decompilation = decompilation;
    }

    /** A MacroScript string literal for a magic text value. */
    String stringLiteral(String magicText) {
        StringBuilder out = new StringBuilder("\"");
        int i = 0;
        while (i < magicText.length()) {
            char c = magicText.charAt(i);
            if (c == '\\' && i + 1 < magicText.length() && magicText.charAt(i + 1) == '{') {
                out.append("\\{");
                i += 2;
            } else if (c == '{') {
                int close = matchingBrace(magicText, i);
                Optional<String> reference = close < 0 ? Optional.empty() : reference(magicText.substring(i + 1, close));
                if (reference.isPresent()) {
                    out.append("${").append(reference.get()).append('}');
                    i = close + 1;
                } else {
                    out.append('{');
                    i++;
                }
            } else {
                StringLiterals.appendEscaped(out, magicText, i);
                i++;
            }
        }
        return out.append('"').toString();
    }

    /**
     * The MacroScript expression for text that is exactly one magic text code, for example
     * {@code count} for {@code {lv=count}} or {@code sys.battery} for {@code {battery}}.
     */
    Optional<String> wholeReference(String magicText) {
        if (magicText.length() < 2 || magicText.charAt(0) != '{' || matchingBrace(magicText, 0) != magicText.length() - 1) {
            return Optional.empty();
        }
        return reference(magicText.substring(1, magicText.length() - 1));
    }

    /** The expression for the text inside one pair of braces, or empty when it has none. */
    Optional<String> reference(String code) {
        if (code.startsWith("lv=") || code.startsWith("v=")) {
            return variableReference(code);
        }
        LoopAliases.Loop loop = decompilation.loops().innermost();
        if (loop != null) {
            if (code.equals("iterator_value")) {
                return Optional.of(loop.value());
            }
            if (code.equals(loop.isArray() ? "iterator_array_index" : "iterator_dictionary_key")) {
                return Optional.of(loop.key());
            }
        }
        Optional<SystemValue> systemValue = decompilation.mapping().systemValueByMagicText("{" + code + "}");
        if (systemValue.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("sys." + systemValue.get().name());
    }

    private Optional<String> variableReference(String code) {
        boolean global = code.startsWith("v=");
        String rest = code.substring(global ? 2 : 3);
        int bracket = rest.indexOf('[');
        String name = bracket < 0 ? rest : rest.substring(0, bracket);
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return Optional.empty();
        }
        if (global) {
            decompilation.variables().registerName(name);
        } else if (!decompilation.variables().isLocal(name)) {
            return Optional.empty();
        }
        if (bracket < 0) {
            return Optional.of(name);
        }
        Optional<List<String>> keys = keys(rest.substring(bracket));
        if (keys.isEmpty()) {
            return Optional.empty();
        }
        StringBuilder reference = new StringBuilder(name);
        for (String key : keys.get()) {
            reference.append('[').append(key).append(']');
        }
        return Optional.of(reference.toString());
    }

    /** Splits {@code [a][{lv=k}]} into key expressions: {@code "a"} and {@code k}. */
    private Optional<List<String>> keys(String path) {
        List<String> keys = new ArrayList<>();
        int i = 0;
        while (i < path.length()) {
            if (path.charAt(i) != '[') {
                return Optional.empty();
            }
            int close = matchingBracket(path, i);
            if (close < 0) {
                return Optional.empty();
            }
            Optional<String> key = keySource(path.substring(i + 1, close));
            if (key.isEmpty()) {
                return Optional.empty();
            }
            keys.add(key.get());
            i = close + 1;
        }
        return Optional.of(keys);
    }

    /** One dict key as MacroScript: an int, a string, or the reference that holds the key. */
    Optional<String> keySource(String key) {
        if (key.startsWith("{")) {
            return wholeReference(key);
        }
        if (key.matches("0|[1-9]\\d{0,8}")) {
            return Optional.of(key);
        }
        if (key.contains("{")) {
            return Optional.empty();
        }
        return Optional.of(StringLiterals.quote(key));
    }

    private static int matchingBrace(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int matchingBracket(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '[' || c == '{') {
                depth++;
            } else if ((c == ']' || c == '}') && --depth == 0) {
                return c == ']' ? i : -1;
            }
        }
        return -1;
    }

    /**
     * Turns an {@code m_expression} such as {@code {lv=j}*2+1} back into MacroScript:
     * {@code j * 2 + 1}.
     */
    static final class ArithmeticReader {

        private final MagicTextReader magicText;

        ArithmeticReader(MagicTextReader magicText) {
            this.magicText = magicText;
        }

        String read(String expression) {
            StringBuilder out = new StringBuilder();
            int i = 0;
            while (i < expression.length()) {
                char c = expression.charAt(i);
                if (c == '{') {
                    int close = expression.indexOf('}', i);
                    // A code with keys has nested braces, so find the brace that matches.
                    int depth = 0;
                    for (int j = i; j < expression.length(); j++) {
                        if (expression.charAt(j) == '{') {
                            depth++;
                        } else if (expression.charAt(j) == '}' && --depth == 0) {
                            close = j;
                            break;
                        }
                    }
                    if (close < 0) {
                        throw new UnrepresentableException("Unbalanced braces in the expression " + expression);
                    }
                    Optional<String> reference = magicText.reference(expression.substring(i + 1, close));
                    if (reference.isEmpty()) {
                        throw new UnrepresentableException("Unknown magic text in the expression " + expression);
                    }
                    out.append(reference.get());
                    i = close + 1;
                } else if ("+-*/%".indexOf(c) >= 0) {
                    boolean unary = out.isEmpty() || out.toString().endsWith("(") || out.toString().endsWith(" ");
                    out.append(unary ? String.valueOf(c) : " " + c + " ");
                    i++;
                } else if (Character.isDigit(c) || c == '.' || c == '(' || c == ')') {
                    out.append(c);
                    i++;
                } else if (Character.isWhitespace(c)) {
                    i++;
                } else {
                    throw new UnrepresentableException("The expression " + expression + " has text MacroScript cannot write.");
                }
            }
            return out.toString();
        }
    }
}
