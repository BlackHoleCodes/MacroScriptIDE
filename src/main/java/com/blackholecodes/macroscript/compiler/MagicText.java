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
 * Writes MacroDroid magic text: the {@code {lv=name}} and {@code {battery}} codes that
 * MacroDroid fills in when the macro runs.
 *
 * <p>Every method reports its own errors and returns empty after an error.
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
        return switch (reference) {
            case Reference.System s -> Optional.of(s.value().magicText());
            case Reference.LoopKey k -> Optional.of(k.scope().keyMagicText());
            case Reference.LoopValue v -> Optional.of(LoopScope.valueMagicText());
            case Reference.Variable v -> keyPath(v.keys())
                    .map(path -> "{" + v.symbol().magicTextPrefix() + "=" + v.symbol().name() + path + "}");
        };
    }

    /** Resolves an expression as a reference and returns its magic text. */
    public Optional<String> reference(Expr expr) {
        return compilation.references().resolve(expr).flatMap(this::reference);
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
        return switch (key) {
            case Expr.StringLiteral s when !s.hasInterpolation() -> s.plainText();
            case Expr.IntLiteral i -> Optional.of(Long.toString(i.value()));
            case Expr.Name n -> reference(n);
            case Expr.Index i -> reference(i);
            case Expr.SysValue s -> reference(s);
            default -> {
                compilation.error(key.range(), "A key must be a string, an int or a variable.");
                yield Optional.empty();
            }
        };
    }

    // ----- strings -----------------------------------------------------------------------

    /** The magic text for a string literal with its {@code ${...}} parts filled in. */
    public Optional<String> text(Expr.StringLiteral literal) {
        StringBuilder out = new StringBuilder();
        boolean ok = true;
        List<StringPart> parts = literal.parts();
        for (int i = 0; i < parts.size(); i++) {
            switch (parts.get(i)) {
                case StringPart.Text t -> out.append(t.text());
                case StringPart.Interpolation in -> {
                    Optional<String> value = reference(in.expression());
                    ok &= value.isPresent();
                    value.ifPresent(out::append);
                }
                case StringPart.EscapedBrace b -> out.append(escapedBrace(parts, i));
            }
        }
        return ok ? Optional.of(out.toString()) : Optional.empty();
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
        return switch (value) {
            case Expr.StringLiteral s -> text(s);
            case Expr.IntLiteral i -> Optional.of(Long.toString(i.value()));
            case Expr.DecimalLiteral d -> Optional.of(formatDecimal(d.value()));
            case Expr.BoolLiteral b -> Optional.of(Boolean.toString(b.value()));
            case Expr.Name n -> reference(n);
            case Expr.SysValue s -> reference(s);
            case Expr.Index i -> reference(i);
            case Expr.Cast c -> textValue(c.operand());
            case Expr.Binary b when b.operator() == Operator.ADD -> concatenation(b);
            default -> {
                compilation.error(value.range(), "Expected text here, for example \"Hello ${name}\".");
                yield Optional.empty();
            }
        };
    }

    /** The magic text for {@code "a" + name + "b"}: the parts joined with no separator. */
    public Optional<String> concatenation(Expr expr) {
        if (expr instanceof Expr.Binary binary && binary.operator() == Operator.ADD) {
            Optional<String> left = concatenation(binary.left());
            Optional<String> right = concatenation(binary.right());
            return left.isPresent() && right.isPresent() ? Optional.of(left.get() + right.get()) : Optional.empty();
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

    private Optional<String> arithmetic(Expr expr, int parentPrecedence) {
        return switch (expr) {
            case Expr.IntLiteral i -> Optional.of(Long.toString(i.value()));
            case Expr.DecimalLiteral d -> Optional.of(formatDecimal(d.value()));
            case Expr.Negate n -> arithmetic(n.operand(), Operator.MULTIPLY.precedence() + 1).map(text -> "-" + text);
            case Expr.Name n -> numericReference(n);
            case Expr.SysValue s -> reference(s);
            case Expr.Index i -> numericReference(i);
            case Expr.Cast c -> arithmetic(c.operand(), parentPrecedence);
            case Expr.Binary b when b.operator().isArithmetic() -> {
                int precedence = b.operator().precedence();
                Optional<String> left = arithmetic(b.left(), precedence);
                // The right side needs parentheses at equal precedence: a - (b - c).
                Optional<String> right = arithmetic(b.right(), precedence + 1);
                if (left.isEmpty() || right.isEmpty()) {
                    yield Optional.empty();
                }
                String text = left.get() + b.operator().symbol() + right.get();
                yield Optional.of(precedence < parentPrecedence ? "(" + text + ")" : text);
            }
            default -> {
                compilation.error(expr.range(), "Expected a number, a number variable or arithmetic (+ - * / %) here.");
                yield Optional.empty();
            }
        };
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
            return switch (expr) {
                case Expr.Name n -> true;
                case Expr.SysValue s -> true;
                case Expr.Index i -> looksLikeReference(i.target());
                case Expr.Cast c -> looksLikeReference(c.operand());
                default -> false;
            };
        }

        /**
         * Resolves a reference and reports an error when it cannot.
         *
         * @return the reference, or empty after an error was reported
         */
        public Optional<Reference> resolve(Expr expr) {
            return switch (expr) {
                case Expr.Name name -> resolveName(name);
                case Expr.SysValue sys -> resolveSystem(sys);
                case Expr.Index index -> resolveIndex(index);
                case Expr.Cast cast -> resolve(cast.operand());
                default -> {
                    compilation.error(expr.range(), "Expected a variable name or a sys value here.");
                    yield Optional.empty();
                }
            };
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
            scope.variables().forEach(v -> known.add(v.name()));
            compilation.error(name.range(), "'" + name.name() + "' is not declared. Declare it in the variables block."
                    + Suggestions.didYouMean(name.name(), known));
            return Optional.empty();
        }

        private Optional<Reference> resolveSystem(Expr.SysValue sys) {
            Optional<SystemValue> value = compilation.mapping().systemValue(sys.name());
            if (value.isPresent()) {
                return Optional.of(new Reference.System(value.get()));
            }
            List<String> names = compilation.mapping().systemValues().stream().map(SystemValue::name).toList();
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
