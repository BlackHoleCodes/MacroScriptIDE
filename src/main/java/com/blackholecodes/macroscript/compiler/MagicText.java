package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr.Operator;
import com.blackholecodes.macroscript.ast.Expr.StringPart;
import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.CommandEmitter.Suggestions;
import com.blackholecodes.macroscript.compiler.Compilation.LoopScope;
import com.blackholecodes.macroscript.compiler.Compilation.Reference;
import com.blackholecodes.macroscript.compiler.Compilation.Scope;
import com.blackholecodes.macroscript.compiler.Compilation.VariableSymbol;
import com.blackholecodes.macroscript.mapping.Mapping.SystemValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Writes MacroDroid "magic text": the codes in braces that MacroDroid replaces with a value
 * when the macro runs.
 *
 * <p>Where it fits: compiler → <b>MagicText</b> whenever text or a variable reference is
 * written → JSON.
 *
 * <p>For example, with a local variable {@code name} and a global {@code total}:
 * <pre>
 * "Hi ${name}!"       becomes   "Hi {lv=name}!"     (lv = local variable)
 * "${total}"          becomes   "{v=total}"         (v = global variable)
 * sys.battery         becomes   "{battery}"         (a system value from the mapping)
 * count * 2 + 1       becomes   "{lv=count}*2+1"    (arithmetic, for m_expression fields)
 * </pre>
 * Every method reports its own errors and returns {@code Optional.empty()} after an error.
 *
 * <p>Also in this file: {@link ReferenceResolver}.
 */
public final class MagicText {

    private final Compilation compilation;

    MagicText(Compilation compilation) {
        this.compilation = compilation;
    }

    // ----- references --------------------------------------------------------------------

    /** The magic text of a reference, for example {@code {lv=scores[lives]}}. */
    public Optional<String> reference(Reference reference) {
        if (reference instanceof Reference.System system) {
            return Optional.of(system.value().magicText());
        }
        if (reference instanceof Reference.LoopKey loopKey) {
            return Optional.of(loopKey.scope().keyMagicText());
        }
        if (reference instanceof Reference.LoopValue) {
            return Optional.of(LoopScope.valueMagicText());
        }
        Reference.Variable variable = (Reference.Variable) reference;
        Optional<String> path = keyPath(variable.keys());
        if (path.isEmpty()) {
            return Optional.empty();
        }
        VariableSymbol symbol = variable.symbol();
        return Optional.of("{" + symbol.magicTextPrefix() + "=" + symbol.name() + path.get() + "}");
    }

    /** Resolves an expression as a reference and returns its magic text. */
    public Optional<String> reference(Expr expr) {
        Optional<Reference> reference = compilation.references().resolve(expr);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        return reference(reference.get());
    }

    /** The {@code [a][b]} part of an entry reference. */
    private Optional<String> keyPath(List<Expr> keys) {
        StringBuilder path = new StringBuilder();
        for (Expr key : keys) {
            Optional<String> text = key(key);
            if (text.isEmpty()) {
                return Optional.empty();
            }
            path.append('[').append(text.get()).append(']');
        }
        return Optional.of(path.toString());
    }

    /**
     * The text of one dict or array key: a string or int literal, or the magic text of a
     * variable that holds the key.
     */
    public Optional<String> key(Expr key) {
        if (key instanceof Expr.StringLiteral string && !string.hasInterpolation()) {
            return string.plainText();
        }
        if (key instanceof Expr.IntLiteral number) {
            return Optional.of(Long.toString(number.value()));
        }
        if (key instanceof Expr.Name || key instanceof Expr.Index || key instanceof Expr.SysValue) {
            return reference(key);
        }
        compilation.error(key.range(), "A key must be a string, an int or a variable.");
        return Optional.empty();
    }

    // ----- strings -----------------------------------------------------------------------

    /** The magic text for a string literal with its {@code ${...}} parts filled in. */
    public Optional<String> text(Expr.StringLiteral literal) {
        StringBuilder out = new StringBuilder();
        boolean ok = true;
        List<StringPart> parts = literal.parts();
        for (int i = 0; i < parts.size(); i++) {
            StringPart part = parts.get(i);
            if (part instanceof StringPart.Text text) {
                out.append(text.text());
            } else if (part instanceof StringPart.Interpolation interpolation) {
                Optional<String> value = reference(interpolation.expression());
                if (value.isPresent()) {
                    out.append(value.get());
                } else {
                    ok = false;
                }
            } else {
                out.append(escapedBrace(parts, i));
            }
        }
        if (!ok) {
            return Optional.empty();
        }
        return Optional.of(out.toString());
    }

    /**
     * MacroDroid shows a backslash that is not part of an escape. So {@code \{} is written only
     * when the text up to the next closing brace would otherwise be read as magic text.
     */
    private String escapedBrace(List<StringPart> parts, int index) {
        if (index + 1 < parts.size() && parts.get(index + 1) instanceof StringPart.Text next) {
            int close = next.text().indexOf('}');
            if (close >= 0 && isMagicTextName(next.text().substring(0, close))) {
                return "\\{";
            }
        }
        return "{";
    }

    /** True when {@code {name}} is magic text that MacroDroid would fill in. */
    public boolean isMagicTextName(String name) {
        return name.startsWith("v=") || name.startsWith("lv=")
                || compilation.mapping().systemValueByMagicText("{" + name + "}").isPresent();
    }

    /**
     * The magic text for a value that goes into a text field: a string literal, a bare
     * variable or sys value, or a number.
     */
    public Optional<String> textValue(Expr value) {
        if (value instanceof Expr.StringLiteral string) {
            return text(string);
        }
        if (value instanceof Expr.IntLiteral number) {
            return Optional.of(Long.toString(number.value()));
        }
        if (value instanceof Expr.DecimalLiteral number) {
            return Optional.of(formatDecimal(number.value()));
        }
        if (value instanceof Expr.BoolLiteral bool) {
            return Optional.of(Boolean.toString(bool.value()));
        }
        if (value instanceof Expr.Name || value instanceof Expr.SysValue || value instanceof Expr.Index) {
            return reference(value);
        }
        if (value instanceof Expr.Cast cast) {
            return textValue(cast.operand());
        }
        if (value instanceof Expr.Binary binary && binary.operator() == Operator.ADD) {
            return concatenation(binary);
        }
        compilation.error(value.range(), "Expected text here, for example \"Hello ${name}\".");
        return Optional.empty();
    }

    /** The magic text for {@code "a" + name + "b"}: the parts joined with no separator. */
    public Optional<String> concatenation(Expr expr) {
        if (expr instanceof Expr.Binary binary && binary.operator() == Operator.ADD) {
            Optional<String> left = concatenation(binary.left());
            Optional<String> right = concatenation(binary.right());
            if (left.isEmpty() || right.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(left.get() + right.get());
        }
        return textValue(expr);
    }

    // ----- arithmetic --------------------------------------------------------------------

    /**
     * The text of an int or decimal expression for an {@code m_expression} field, for
     * example {@code {lv=j}*2+1}.
     */
    public Optional<String> arithmetic(Expr expr) {
        return arithmetic(expr, 0);
    }

    /**
     * @param parentPrecedence the precedence of the operator around this expression. When it
     *                         binds more tightly than this expression's operator, the text gets
     *                         parentheses: {@code (a + b) * 2}.
     */
    private Optional<String> arithmetic(Expr expr, int parentPrecedence) {
        if (expr instanceof Expr.IntLiteral number) {
            return Optional.of(Long.toString(number.value()));
        }
        if (expr instanceof Expr.DecimalLiteral number) {
            return Optional.of(formatDecimal(number.value()));
        }
        if (expr instanceof Expr.Negate negate) {
            Optional<String> operand = arithmetic(negate.operand(), Operator.MULTIPLY.precedence() + 1);
            if (operand.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("-" + operand.get());
        }
        if (expr instanceof Expr.Name || expr instanceof Expr.Index) {
            return numericReference(expr);
        }
        if (expr instanceof Expr.SysValue) {
            return reference(expr);
        }
        if (expr instanceof Expr.Cast cast) {
            return arithmetic(cast.operand(), parentPrecedence);
        }
        if (expr instanceof Expr.Binary binary && binary.operator().isArithmetic()) {
            int precedence = binary.operator().precedence();
            Optional<String> left = arithmetic(binary.left(), precedence);
            // The right side needs parentheses at equal precedence: a - (b - c).
            Optional<String> right = arithmetic(binary.right(), precedence + 1);
            if (left.isEmpty() || right.isEmpty()) {
                return Optional.empty();
            }
            String text = left.get() + binary.operator().symbol() + right.get();
            if (precedence < parentPrecedence) {
                text = "(" + text + ")";
            }
            return Optional.of(text);
        }
        compilation.error(expr.range(), "Expected a number, a number variable or arithmetic (+ - * / %) here.");
        return Optional.empty();
    }

    private Optional<String> numericReference(Expr expr) {
        Optional<Reference> reference = compilation.references().resolve(expr);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        VarType type = reference.get().knownType();
        if (type != null && type != VarType.INT && type != VarType.DECIMAL) {
            compilation.error(expr.range(), "'" + describe(expr) + "' is " + type.withArticle()
                    + ", so it cannot be used in arithmetic.");
            return Optional.empty();
        }
        return reference(reference.get());
    }

    private static String describe(Expr expr) {
        return expr instanceof Expr.Name n ? n.name() : "this value";
    }

    /** Writes a decimal the way Java does, for example 1.5 or 2.0. */
    public static String formatDecimal(double value) {
        return Double.toString(value);
    }

    /** Finds out what a name, a {@code sys.} value or an indexed name in an expression refers to. */
    public static final class ReferenceResolver {

        private final Compilation compilation;

        ReferenceResolver(Compilation compilation) {
            this.compilation = compilation;
        }

        /** True when the expression has the form of a reference (a name, sys value or index). */
        public static boolean looksLikeReference(Expr expr) {
            if (expr instanceof Expr.Name || expr instanceof Expr.SysValue) {
                return true;
            }
            if (expr instanceof Expr.Index index) {
                return looksLikeReference(index.target());
            }
            if (expr instanceof Expr.Cast cast) {
                return looksLikeReference(cast.operand());
            }
            return false;
        }

        /**
         * Resolves a reference and reports an error when it cannot.
         *
         * @return the reference, or empty after an error was reported
         */
        public Optional<Reference> resolve(Expr expr) {
            if (expr instanceof Expr.Name name) {
                return resolveName(name);
            }
            if (expr instanceof Expr.SysValue sys) {
                return resolveSystem(sys);
            }
            if (expr instanceof Expr.Index index) {
                return resolveIndex(index);
            }
            if (expr instanceof Expr.Cast cast) {
                return resolve(cast.operand());
            }
            compilation.error(expr.range(), "Expected a variable name or a sys value here.");
            return Optional.empty();
        }

        /** Resolves a reference that must be a declared variable (optionally with keys). */
        public Optional<Reference.Variable> resolveVariable(Expr expr) {
            Optional<Reference> reference = resolve(expr);
            if (reference.isEmpty()) {
                return Optional.empty();
            }
            if (reference.get() instanceof Reference.Variable variable) {
                return Optional.of(variable);
            }
            compilation.error(expr.range(), "Expected a declared variable here.");
            return Optional.empty();
        }

        private Optional<Reference> resolveName(Expr.Name name) {
            Scope scope = compilation.scope();
            Optional<LoopScope> loop = scope.innermostLoop();
            if (loop.isPresent()) {
                if (loop.get().keyAlias().equals(name.name())) {
                    return Optional.of(new Reference.LoopKey(loop.get()));
                }
                if (loop.get().valueAlias().equals(name.name())) {
                    return Optional.of(new Reference.LoopValue(loop.get()));
                }
            }
            if (scope.isOuterLoopAlias(name.name())) {
                compilation.error(name.range(), "'" + name.name() + "' belongs to an outer for loop. Inside a nested loop "
                        + "MacroDroid gives only the key and value of the innermost loop. Copy the value to a variable first.");
                return Optional.empty();
            }
            Optional<VariableSymbol> symbol = scope.variable(name.name());
            if (symbol.isPresent()) {
                return Optional.of(new Reference.Variable(symbol.get(), List.of()));
            }
            List<String> known = new ArrayList<>();
            for (VariableSymbol variable : scope.variables()) {
                known.add(variable.name());
            }
            compilation.error(name.range(), "'" + name.name() + "' is not declared. Declare it in the variables block."
                    + Suggestions.didYouMean(name.name(), known));
            return Optional.empty();
        }

        private Optional<Reference> resolveSystem(Expr.SysValue sys) {
            Optional<SystemValue> value = compilation.mapping().systemValue(sys.name());
            if (value.isPresent()) {
                return Optional.of(new Reference.System(value.get()));
            }
            List<String> names = new ArrayList<>();
            for (SystemValue systemValue : compilation.mapping().systemValues()) {
                names.add(systemValue.name());
            }
            compilation.error(sys.range(), "Unknown system value 'sys." + sys.name() + "'."
                    + Suggestions.didYouMean(sys.name(), names));
            return Optional.empty();
        }

        private Optional<Reference> resolveIndex(Expr.Index index) {
            List<Expr> keys = new ArrayList<>();
            Expr base = index;
            while (base instanceof Expr.Index inner) {
                keys.add(inner.index());
                base = inner.target();
            }
            Collections.reverse(keys);
            if (!(base instanceof Expr.Name name)) {
                compilation.error(base.range(), "Only a dict or array variable can be indexed.");
                return Optional.empty();
            }
            Optional<Reference> target = resolveName(name);
            if (target.isEmpty()) {
                return Optional.empty();
            }
            if (!(target.get() instanceof Reference.Variable variable) || !variable.symbol().type().isCollection()) {
                compilation.error(name.range(), "'" + name.name() + "' is not a dict or array, so it cannot be indexed.");
                return Optional.empty();
            }
            return Optional.of(new Reference.Variable(variable.symbol(), List.copyOf(keys)));
        }
    }
}
