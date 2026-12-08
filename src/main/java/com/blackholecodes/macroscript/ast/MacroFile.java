package com.blackholecodes.macroscript.ast;

import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The syntax tree of a whole {@code .ms} file: its annotations and its four blocks. A block that
 * is not in the file is null.
 *
 * <p>Where it fits: .ms text → Lexer → Parser → <b>syntax tree (this record)</b> → compiler → JSON.
 *
 * <p>For example
 * <pre>
 * &#64;name("Hello")
 * triggers { shakeDevice(); }
 * actions  { vibrate(SHORT_BUZZ); }
 * </pre>
 * becomes a MacroFile with one annotation ({@code name}), a triggers block with one
 * {@link TriggerStatement}, no variables or constraints block (null), and an actions block with
 * one statement.
 *
 * <p>Also in this file: {@link Annotation}, {@link Block}, {@link Declaration}, {@link Modifier},
 * {@link TriggerStatement}, {@link ConstraintStatement}, {@link ItemMeta}.
 */
public record MacroFile(List<Annotation> annotations,
                        Block<Declaration> variables,
                        Block<TriggerStatement> triggers,
                        Block<ConstraintStatement> constraints,
                        Block<Stmt> actions) {

    public Optional<Annotation> annotation(String name) {
        for (Annotation annotation : annotations) {
            if (annotation.name().equals(name)) {
                return Optional.of(annotation);
            }
        }
        return Optional.empty();
    }

    /** True when the file has {@code @actionBlock}. */
    public boolean isActionBlock() {
        return annotation("actionBlock").isPresent();
    }

    /** The text of {@code @name("...")}, if the file has one with a plain string. */
    public Optional<String> declaredName() {
        Optional<Annotation> name = annotation("name");
        if (name.isPresent() && name.get().argument() instanceof Expr.StringLiteral string) {
            return string.plainText();
        }
        return Optional.empty();
    }

    public List<Declaration> declarations() {
        return variables == null ? List.of() : variables.items();
    }

    /**
     * An annotation such as {@code @name("My Macro")}.
     *
     * @param name     the name without the at sign
     * @param argument the value in parentheses, or null
     */
    public record Annotation(String name, Expr argument, SourceRange range) {
    }

    /**
     * A top-level block of a file.
     *
     * @param range the range of the block keyword, used for messages about the block
     */
    public record Block<T>(List<T> items, SourceRange range) {
    }

    /**
     * One declared variable. {@code int a, b;} gives two declarations.
     *
     * @param initializer the initial value, or null
     */
    public record Declaration(Set<Modifier> modifiers, VarType type, String name, Expr initializer,
                              SourceRange nameRange, SourceRange range) {

        public boolean has(Modifier modifier) {
            return modifiers.contains(modifier);
        }
    }

    /** The declaration modifiers: global, secure, in and out. */
    public enum Modifier {
        GLOBAL,
        SECURE,
        IN,
        OUT
    }

    /**
     * One statement of the triggers block.
     *
     * @param label      the name after {@code as}, or null
     * @param when       the condition after {@code when}, or null
     */
    public record TriggerStatement(Expr.Call call, String label, SourceRange labelRange, Expr when,
                                   ItemMeta meta, SourceRange range) {
    }

    /** One statement of the constraints block. */
    public record ConstraintStatement(Expr condition, ItemMeta meta, SourceRange range) {
    }

    /**
     * Settings that a statement annotation or a doc comment puts on one MacroDroid item.
     *
     * @param disabled true when the statement has {@code @disabled}
     * @param comment  the text of {@code @comment(...)} or a doc comment, or null
     */
    public record ItemMeta(boolean disabled, String comment) {

        public static final ItemMeta NONE = new ItemMeta(false, null);
    }
}
