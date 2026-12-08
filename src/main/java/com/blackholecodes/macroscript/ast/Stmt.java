package com.blackholecodes.macroscript.ast;

import com.blackholecodes.macroscript.ast.Expr.Operator;
import com.blackholecodes.macroscript.ast.MacroFile.ItemMeta;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;

import java.util.List;
import java.util.Optional;

/**
 * A statement of the actions block, as a node of the syntax tree.
 *
 * <p>Where it fits: .ms text → Lexer → Parser → <b>syntax tree</b> → compiler → JSON.
 *
 * <p>For example
 * <pre>
 * if (sys.battery_int &lt; 20) {
 *     setWifi(TURN_OFF);
 * }
 * </pre>
 * becomes an {@link If} with one {@link Branch}, whose condition is an {@code Expr.Binary} and
 * whose body is a list with one {@link CallStatement}. The {@link
 * com.blackholecodes.macroscript.compiler.ActionCompiler} turns statements into MacroDroid
 * actions.
 *
 * <p>Every statement has its {@link MacroFile.ItemMeta} (the {@code @disabled} and
 * {@code @comment} settings) and its range in the source.
 *
 * <p>Also in this file: {@link AssignOp}.
 */
public interface Stmt {

    ItemMeta meta();

    SourceRange range();

    /** A call such as {@code setWifi(TURN_ON) when (flag);}. {@code when} is null when absent. */
    record CallStatement(Expr.Call call, Expr when, ItemMeta meta, SourceRange range) implements Stmt {
    }

    /** The left side of an assignment: a variable, optionally with dict or array keys. */
    record Target(String name, List<Expr> keys, SourceRange nameRange, SourceRange range) {

        public boolean isEntry() {
            return !keys.isEmpty();
        }
    }

    /** An assignment. {@code value} is null for {@code ++} and {@code --}. */
    record Assignment(Target target, AssignOp op, Expr value, ItemMeta meta, SourceRange range) implements Stmt {
    }

    /** One {@code if} or {@code else if} branch. */
    record Branch(Expr condition, List<Stmt> body, SourceRange range) {
    }

    /** An if chain. {@code elseBody} is null when there is no else. */
    record If(List<Branch> branches, List<Stmt> elseBody, ItemMeta meta, SourceRange range) implements Stmt {
    }

    record While(Expr condition, List<Stmt> body, ItemMeta meta, SourceRange range) implements Stmt {
    }

    record DoWhile(List<Stmt> body, Expr condition, ItemMeta meta, SourceRange range) implements Stmt {
    }

    /** {@code repeat (count)} or {@code repeat (duration)}. */
    record Repeat(Expr count, List<Stmt> body, ItemMeta meta, SourceRange range) implements Stmt {
    }

    /** {@code for (key, value : source)}. */
    record For(String keyAlias, String valueAlias, Expr source, List<Stmt> body, ItemMeta meta,
               SourceRange range) implements Stmt {
    }

    record Break(ItemMeta meta, SourceRange range) implements Stmt {
    }

    record Continue(ItemMeta meta, SourceRange range) implements Stmt {
    }

    record Return(ItemMeta meta, SourceRange range) implements Stmt {
    }

    /** The assignment operators. */
    public enum AssignOp {
        ASSIGN("=", null),
        ADD("+=", Operator.ADD),
        SUBTRACT("-=", Operator.SUBTRACT),
        MULTIPLY("*=", Operator.MULTIPLY),
        DIVIDE("/=", Operator.DIVIDE),
        MODULO("%=", Operator.MODULO),
        INCREMENT("++", Operator.ADD),
        DECREMENT("--", Operator.SUBTRACT);

        private final String symbol;
        private final Operator arithmetic;

        AssignOp(String symbol, Operator arithmetic) {
            this.symbol = symbol;
            this.arithmetic = arithmetic;
        }

        public String symbol() {
            return symbol;
        }

        /** The operator that a compound assignment applies, or null for plain {@code =}. */
        public Operator arithmetic() {
            return arithmetic;
        }

        public static Optional<AssignOp> fromSymbol(String symbol) {
            for (AssignOp op : values()) {
                if (op.symbol.equals(symbol)) {
                    return Optional.of(op);
                }
            }
            return Optional.empty();
        }
    }
}
