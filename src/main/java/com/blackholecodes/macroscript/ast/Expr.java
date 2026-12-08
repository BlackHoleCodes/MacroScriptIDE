package com.blackholecodes.macroscript.ast;

import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;

import java.util.List;
import java.util.Optional;

/**
 * An expression in MacroScript code: a value, a name, a call or a calculation. The records in
 * this file are the nodes of the syntax tree that the {@link com.blackholecodes.macroscript.parser.Parser}
 * builds and the compiler reads.
 *
 * <p>Where it fits: .ms text → Lexer → Parser → <b>syntax tree</b> → compiler → JSON.
 *
 * <p>For example {@code count + 1 > 5} becomes
 * <pre>
 * Binary(GREATER,
 *        Binary(ADD, Name("count"), IntLiteral(1)),
 *        IntLiteral(5))
 * </pre>
 * Each record is one kind of expression. Code that handles expressions checks which kind it
 * has with {@code instanceof}: {@code if (expr instanceof Expr.Name name) { ... name.name() ... }}.
 *
 * <p>Every node has a {@link #range()}: where it is in the source file, so error messages can
 * point at it.
 *
 * <p>Also in this file: {@link StringPart}, {@link Operator}.
 */
public interface Expr {

    SourceRange range();

    record IntLiteral(long value, SourceRange range) implements Expr {
    }

    record DecimalLiteral(double value, SourceRange range) implements Expr {
    }

    record BoolLiteral(boolean value, SourceRange range) implements Expr {
    }

    record NullLiteral(SourceRange range) implements Expr {
    }

    /** A string literal. Use {@link #plainText()} when the string has no interpolation. */
    record StringLiteral(List<StringPart> parts, SourceRange range) implements Expr {

        public boolean hasInterpolation() {
            for (StringPart part : parts) {
                if (part instanceof StringPart.Interpolation) {
                    return true;
                }
            }
            return false;
        }

        /** The text of the string, with escaped braces as plain braces and no interpolation. */
        public Optional<String> plainText() {
            StringBuilder text = new StringBuilder();
            for (StringPart part : parts) {
                if (part instanceof StringPart.Text plain) {
                    text.append(plain.text());
                } else if (part instanceof StringPart.EscapedBrace) {
                    text.append('{');
                } else {
                    return Optional.empty(); // an interpolation: the text is only known when the macro runs
                }
            }
            return Optional.of(text.toString());
        }
    }

    /** A duration such as {@code 1m30s}, stored in milliseconds. */
    record DurationLiteral(long millis, SourceRange range) implements Expr {
    }

    /** A color such as {@code #FF2196F3}, stored as a signed ARGB int. */
    record ColorLiteral(int argb, String text, SourceRange range) implements Expr {
    }

    record ListLiteral(List<Expr> elements, SourceRange range) implements Expr {
    }

    record ObjectLiteral(List<ObjectEntry> entries, SourceRange range) implements Expr {
    }

    record ObjectEntry(String key, Expr value, SourceRange keyRange) {
    }

    /** A bare name: a variable, a constant, a trigger label or a loop alias. */
    record Name(String name, SourceRange range) implements Expr {
    }

    /** A system value such as {@code sys.battery}. */
    record SysValue(String name, SourceRange range) implements Expr {
    }

    /** A call such as {@code setWifi(TURN_ON)}. */
    record Call(String name, List<Argument> arguments, SourceRange nameRange, SourceRange range) implements Expr {
    }

    /** One argument of a call. The name is null for an argument written without a name. */
    record Argument(String name, Expr value, SourceRange range) {
    }

    /** An index into a dict or array, for example {@code d["key"]}. */
    record Index(Expr target, Expr index, SourceRange range) implements Expr {
    }

    /** A method call such as {@code s.contains("a")}. */
    record MethodCall(Expr target, String method, List<Argument> arguments, SourceRange range) implements Expr {
    }

    record Cast(VarType type, Expr operand, SourceRange range) implements Expr {
    }

    record Not(Expr operand, SourceRange range) implements Expr {
    }

    record Negate(Expr operand, SourceRange range) implements Expr {
    }

    record Binary(Operator operator, Expr left, Expr right, SourceRange range) implements Expr {
    }

    /** One piece of a string literal: plain text, an interpolation or an escaped brace. */
    public interface StringPart {

        /** Plain text, with escapes already resolved. */
        record Text(String text) implements StringPart {
        }

        /** A {@code ${expression}} part. */
        record Interpolation(Expr expression) implements StringPart {
        }

        /** A brace written as {@code \{}. It shows as a literal brace in MacroDroid. */
        record EscapedBrace() implements StringPart {
        }
    }

    /** The binary operators of MacroScript expressions. */
    public enum Operator {
        MULTIPLY("*", 6),
        DIVIDE("/", 6),
        MODULO("%", 6),
        ADD("+", 5),
        SUBTRACT("-", 5),
        LESS("<", 4),
        GREATER(">", 4),
        LESS_OR_EQUAL("<=", 4),
        GREATER_OR_EQUAL(">=", 4),
        EQUAL("==", 3),
        NOT_EQUAL("!=", 3),
        AND("&&", 2),
        OR("||", 1);

        private final String symbol;
        private final int precedence;

        Operator(String symbol, int precedence) {
            this.symbol = symbol;
            this.precedence = precedence;
        }

        public String symbol() {
            return symbol;
        }

        /** Higher numbers bind more tightly. */
        public int precedence() {
            return precedence;
        }

        public boolean isArithmetic() {
            return precedence >= 5;
        }

        public boolean isComparison() {
            return precedence == 3 || precedence == 4;
        }

        public boolean isLogical() {
            return this == AND || this == OR;
        }

        /** The operator that gives the same result with the operands swapped: 5 < x is x > 5. */
        public Operator mirrored() {
            return switch (this) {
                case LESS -> GREATER;
                case GREATER -> LESS;
                case LESS_OR_EQUAL -> GREATER_OR_EQUAL;
                case GREATER_OR_EQUAL -> LESS_OR_EQUAL;
                default -> this;
            };
        }

        /** The comparison that is true exactly when this one is false: !(a < b) is a >= b. */
        public Operator negated() {
            return switch (this) {
                case LESS -> GREATER_OR_EQUAL;
                case GREATER -> LESS_OR_EQUAL;
                case LESS_OR_EQUAL -> GREATER;
                case GREATER_OR_EQUAL -> LESS;
                case EQUAL -> NOT_EQUAL;
                case NOT_EQUAL -> EQUAL;
                default -> throw new IllegalStateException(this + " is not a comparison");
            };
        }

        public static Optional<Operator> fromSymbol(String symbol) {
            for (Operator op : values()) {
                if (op.symbol.equals(symbol)) {
                    return Optional.of(op);
                }
            }
            return Optional.empty();
        }
    }
}
