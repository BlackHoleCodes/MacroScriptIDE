package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.Declaration;
import com.blackholecodes.macroscript.ast.MacroFile.Modifier;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.CommandEmitter.HelperCalls;
import com.blackholecodes.macroscript.compiler.MacroCompiler.TriggerCompiler;
import com.blackholecodes.macroscript.compiler.MagicText.ReferenceResolver;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import com.blackholecodes.macroscript.kinds.ParamKinds;
import com.blackholecodes.macroscript.mapping.Mapping.SystemValue;
import com.blackholecodes.macroscript.mapping.Mapping;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Everything the compiler knows while it compiles one file: the mapping, the variables and
 * trigger labels declared so far, the errors found so far, and the parts of the compiler.
 *
 * <p>Where it fits: created by {@link Compiler} for each file and handed to every part of the
 * compiler.
 *
 * <p><b>Design: a "context object".</b> Instead of passing ten arguments around, each part of
 * the compiler gets this one object in its constructor and asks it for what it needs. For
 * example {@code ConditionCompiler} calls {@code compilation.magicText()} to write a variable
 * reference and {@code compilation.error(range, message)} to report a problem. So each part
 * stays small, and you can read one part without reading the others.
 *
 * <p>Also in this file: {@link Scope}, {@link VariableSymbol}, {@link LoopScope},
 * {@link TriggerLabel}, {@link GuidAllocator}, {@link Reference}.
 */
public final class Compilation {

    private final Mapping mapping;
    private final Diagnostics diagnostics;
    private final ActionBlockLinker actionBlocks;
    private final GuidAllocator guids;
    private final Scope scope = new Scope();

    private final ReferenceResolver references = new ReferenceResolver(this);
    private final MagicText magicText = new MagicText(this);
    private final CommandEmitter commands = new CommandEmitter(this);
    private final ConditionCompiler conditions = new ConditionCompiler(this);
    private final TriggerCompiler triggers = new TriggerCompiler(this);
    private final ActionCompiler actions = new ActionCompiler(this);
    private final AssignmentCompiler assignments = new AssignmentCompiler(this);
    private final HelperCalls helpers = new HelperCalls(this);

    Compilation(Mapping mapping, Diagnostics diagnostics, ActionBlockLinker actionBlocks, GuidAllocator guids) {
        this.mapping = mapping;
        this.diagnostics = diagnostics;
        this.actionBlocks = actionBlocks;
        this.guids = guids;
    }

    public Mapping mapping() {
        return mapping;
    }

    public Scope scope() {
        return scope;
    }

    public GuidAllocator guids() {
        return guids;
    }

    public ActionBlockLinker actionBlocks() {
        return actionBlocks;
    }

    public ParamKinds kinds() {
        return ParamKinds.instance();
    }

    public ReferenceResolver references() {
        return references;
    }

    public MagicText magicText() {
        return magicText;
    }

    public CommandEmitter commands() {
        return commands;
    }

    public ConditionCompiler conditions() {
        return conditions;
    }

    public TriggerCompiler triggers() {
        return triggers;
    }

    public ActionCompiler actions() {
        return actions;
    }

    public AssignmentCompiler assignments() {
        return assignments;
    }

    public HelperCalls helpers() {
        return helpers;
    }

    public void error(SourceRange range, String message) {
        diagnostics.error(range, message);
    }

    public void warning(SourceRange range, String message) {
        diagnostics.warning(range, message);
    }

    Diagnostics diagnostics() {
        return diagnostics;
    }

    /** The names that code in one file can refer to: variables, trigger labels and loop aliases. */
    public static final class Scope {

        private final Map<String, VariableSymbol> variables = new LinkedHashMap<>();
        private final Map<String, TriggerLabel> labels = new LinkedHashMap<>();
        private final Deque<LoopScope> loops = new ArrayDeque<>();

        /** Adds a variable. Returns false when the name is already declared. */
        boolean declare(VariableSymbol symbol) {
            return variables.putIfAbsent(symbol.name(), symbol) == null;
        }

        public Optional<VariableSymbol> variable(String name) {
            return Optional.ofNullable(variables.get(name));
        }

        public Collection<VariableSymbol> variables() {
            return variables.values();
        }

        /** Adds a trigger label. Returns false when the label is already used. */
        boolean addLabel(TriggerLabel label) {
            return labels.putIfAbsent(label.name(), label) == null;
        }

        public Optional<TriggerLabel> label(String name) {
            return Optional.ofNullable(labels.get(name));
        }

        public Collection<String> labelNames() {
            return labels.keySet();
        }

        void enterLoop(LoopScope loop) {
            loops.push(loop);
        }

        void exitLoop() {
            loops.pop();
        }

        /** The for loop that the current statement is directly inside, if any. */
        public Optional<LoopScope> innermostLoop() {
            return Optional.ofNullable(loops.peek());
        }

        /** True when an outer for loop (not the innermost one) uses the name as an alias. */
        public boolean isOuterLoopAlias(String name) {
            boolean first = true;
            for (LoopScope loop : loops) {
                if (!first && (loop.keyAlias().equals(name) || loop.valueAlias().equals(name))) {
                    return true;
                }
                first = false;
            }
            return false;
        }
    }

    /** A declared variable. */
    public record VariableSymbol(String name, VarType type, Declaration declaration) {

        public boolean isGlobal() {
            return declaration.has(Modifier.GLOBAL);
        }

        public boolean isInput() {
            return declaration.has(Modifier.IN);
        }

        public boolean isOutput() {
            return declaration.has(Modifier.OUT);
        }

        /** The magic text prefix: {@code lv} for local variables, {@code v} for global ones. */
        public String magicTextPrefix() {
            return isGlobal() ? "v" : "lv";
        }

        /** The MacroDroidVariable reference object: {@code {m_name, m_type, isLocalVar}}. */
        public ObjectNode toReference() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put("m_name", name);
            node.put("m_type", type.typeCode());
            node.put("isLocalVar", !isGlobal());
            return node;
        }
    }

    /**
     * The aliases of one {@code for (key, value : source)} loop.
     *
     * @param isArray true when the loop walks an array, so the key is the index
     */
    public record LoopScope(String keyAlias, String valueAlias, boolean isArray) {

        /** The magic text MacroDroid uses for the key of the innermost loop. */
        public String keyMagicText() {
            return isArray ? "{iterator_array_index}" : "{iterator_dictionary_key}";
        }

        public static String valueMagicText() {
            return "{iterator_value}";
        }
    }

    /** A trigger named with {@code as label}, so that {@code triggeredBy(label)} can refer to it. */
    public record TriggerLabel(String name, long guid) {
    }

    /**
     * Gives out the placeholder IDs that MacroDroid replaces at import: 11223344556677
     * followed by a counter (112233445566771, 112233445566772, ...). Labeled triggers and
     * exported action blocks use them. Items that nothing refers to get 0.
     */
    public static final class GuidAllocator {

        private static final String PREFIX = "11223344556677";

        private int counter;

        public long next() {
            counter++;
            return Long.parseLong(PREFIX + counter);
        }
    }

    /**
     * Something an expression can read a value from: a variable (optionally a dict or array
     * entry), a system value, or the key or value of the innermost for loop.
     */
    public interface Reference {

        /** A variable, or an entry of a dict or array variable when {@code keys} is not empty. */
        record Variable(VariableSymbol symbol, List<Expr> keys) implements Reference {

            public boolean isEntry() {
                return !keys.isEmpty();
            }
        }

        record System(SystemValue value) implements Reference {
        }

        /** The key alias of a for loop. */
        record LoopKey(LoopScope scope) implements Reference {
        }

        /** The value alias of a for loop. */
        record LoopValue(LoopScope scope) implements Reference {
        }

        /** The type of the value, or null when the compiler cannot know it. */
        default VarType knownType() {
            if (this instanceof Variable variable && !variable.isEntry()) {
                return variable.symbol().type();
            }
            if (this instanceof LoopKey loopKey) {
                // The key of an array loop is the index; the key of a dict loop is text.
                return loopKey.scope().isArray() ? VarType.INT : VarType.STRING;
            }
            return null;
        }
    }
}
