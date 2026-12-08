package com.blackholecodes.macroscript.decompiler;

import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.Items.JsonPaths;
import com.blackholecodes.macroscript.decompiler.ItemDecompiler.ActionBlockCalls;
import com.blackholecodes.macroscript.decompiler.MagicTextReader.ArithmeticReader;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.CommandSpec;
import com.blackholecodes.macroscript.mapping.Mapping;
import com.blackholecodes.macroscript.mapping.ParamSpec.VariableEmit;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Everything the decompiler knows while it decompiles one macro: the mapping, the variables
 * seen so far, the open for loops and the warnings. Like {@code Compilation} in the compiler,
 * it is the one "context object" every part of the decompiler gets.
 *
 * <p>Where it fits: created by {@link Decompiler} for each macro and handed to every part of
 * the decompiler.
 *
 * <p>Also in this file: {@link VariableRegistry}, {@link LoopAliases},
 * {@link UnrepresentableException}, {@link ValueContext}.
 */
public final class Decompilation {

    private final Mapping mapping;
    private final List<String> warnings;
    private final VariableRegistry variables = new VariableRegistry();
    private final LoopAliases loops = new LoopAliases();
    private final Map<Long, String> triggerLabels = new HashMap<>();

    private final MagicTextReader magicText = new MagicTextReader(this);
    private final ArithmeticReader arithmetic = new ArithmeticReader(magicText);
    private final ItemDecompiler items = new ItemDecompiler(this);
    private final ConditionDecompiler conditions = new ConditionDecompiler(this);

    Decompilation(Mapping mapping, List<String> warnings) {
        this.mapping = mapping;
        this.warnings = warnings;
    }

    public Mapping mapping() {
        return mapping;
    }

    /** A MacroScript string literal for a magic text value. */
    public String textLiteral(String magicTextValue) {
        return magicText.stringLiteral(magicTextValue);
    }

    /**
     * A variable argument, for example {@code data["a"]}.
     *
     * @param value the field value: a name, a MacroDroidVariable object or a
     *              VariableWithDictionaryKeys object
     * @param keys  the dictionary path field ({@code {"keys": [...]}} or a list), or null
     */
    public String variable(JsonNode value, VariableEmit emit, JsonNode keys) {
        String name;
        JsonNode path = keys;
        if (emit == VariableEmit.VARIABLE_OBJECT) {
            name = variables.register(value);
        } else if (emit == VariableEmit.VARIABLE_WITH_KEYS) {
            name = variables.registerName(value.path("variableName").asText());
            path = value.get("dictionaryKeys");
        } else {
            name = variables.registerName(value.asText());
        }
        return name + keySuffix(path);
    }

    /** {@code ["a"][0]} for a dictionary path, or an empty string for none. */
    public String keySuffix(JsonNode keys) {
        if (keys == null || keys.isNull()) {
            return "";
        }
        JsonNode list = keys.isObject() ? keys.path("keys") : keys;
        StringBuilder suffix = new StringBuilder();
        for (JsonNode key : list) {
            Optional<String> source = magicText.keySource(key.asText());
            if (source.isEmpty()) {
                throw new UnrepresentableException("The dictionary key " + key + " cannot be written.");
            }
            suffix.append('[').append(source.get()).append(']');
        }
        return suffix.toString();
    }

    /** A trigger call for a trigger nested in an action, such as the triggers of waitFor. */
    public String triggerCall(JsonNode trigger) {
        return items.call(trigger, CommandCategory.TRIGGER);
    }

    /** A condition for a list of constraint items, joined with AND. */
    public String condition(JsonNode constraints) {
        return conditions.list(constraints, false);
    }

    /** {@code block("Name", inputs: {...}, outputs: {...})} for an ActionBlockData object. */
    public String blockReference(JsonNode data) {
        return "block(" + ActionBlockCalls.arguments(this, data) + ")";
    }

    public void warn(String message) {
        warnings.add(message);
    }

    // ----- for the decompiler classes ----------------------------------------------------

    VariableRegistry variables() {
        return variables;
    }

    LoopAliases loops() {
        return loops;
    }

    MagicTextReader magicText() {
        return magicText;
    }

    ArithmeticReader arithmetic() {
        return arithmetic;
    }

    ItemDecompiler items() {
        return items;
    }

    ConditionDecompiler conditions() {
        return conditions;
    }

    Map<Long, String> triggerLabels() {
        return triggerLabels;
    }

    List<String> warnings() {
        return new ArrayList<>(warnings);
    }

    /**
     * The variables of the macro being decompiled. Local variables come from
     * {@code localVariables}. Global variables are found where the macro uses them, because
     * MacroDroid exports do not list them.
     */
    static final class VariableRegistry {

        private final Map<String, VarType> locals = new LinkedHashMap<>();
        private final Map<String, VarType> globals = new LinkedHashMap<>();
        private final java.util.Set<String> guessedGlobalTypes = new java.util.HashSet<>();

        void addLocal(String name, VarType type) {
            locals.put(name, type);
        }

        boolean isLocal(String name) {
            return locals.containsKey(name);
        }

        /** Records a global variable. A known type replaces a guessed one. */
        void addGlobal(String name, VarType type, boolean typeKnown) {
            if (typeKnown) {
                globals.put(name, type);
                guessedGlobalTypes.remove(name);
            } else if (!globals.containsKey(name)) {
                globals.put(name, type);
                guessedGlobalTypes.add(name);
            }
        }

        /** True when the export did not say the type of a global variable, so it was guessed. */
        boolean isTypeGuessed(String name) {
            return guessedGlobalTypes.contains(name);
        }

        Optional<VarType> type(String name) {
            VarType type = locals.get(name);
            return Optional.ofNullable(type != null ? type : globals.get(name));
        }

        boolean isDeclared(String name) {
            return locals.containsKey(name) || globals.containsKey(name);
        }

        Map<String, VarType> globals() {
            return globals;
        }

        /**
         * Records the variable of a MacroDroidVariable object ({@code {m_name, m_type, isLocalVar}})
         * and returns its name.
         */
        String register(JsonNode reference) {
            String name = reference.path("m_name").asText();
            boolean local = reference.path("isLocalVar").asBoolean(true);
            Optional<VarType> type = VarType.fromTypeCode(reference.path("m_type").asInt(-1));
            if (!local || !isLocal(name)) {
                if (!local) {
                    addGlobal(name, type.orElse(VarType.STRING), type.isPresent());
                } else if (!isDeclared(name)) {
                    throw new UnrepresentableException("The local variable '" + name + "' is not in localVariables.");
                }
            }
            return name;
        }

        /** Records a variable known only by name, for example in {@code variableName} fields. */
        String registerName(String name) {
            if (!isDeclared(name)) {
                addGlobal(name, VarType.STRING, false);
            }
            return name;
        }
    }

    /** The key and value names of the for loops around the statement being written. */
    static final class LoopAliases {

        /** The names of one for loop. */
        record Loop(String key, String value, boolean isArray) {
        }

        private final Deque<Loop> loops = new ArrayDeque<>();

        void push(Loop loop) {
            loops.push(loop);
        }

        void pop() {
            loops.pop();
        }

        Loop innermost() {
            return loops.peek();
        }

        int depth() {
            return loops.size();
        }
    }

    /**
     * Thrown inside the decompiler when an item has a value that MacroScript cannot write
     * with normal syntax. The item is then written as {@code raw(...)}, which keeps every field.
     */
    public static final class UnrepresentableException extends RuntimeException {

        public UnrepresentableException(String reason) {
            super(reason, null, false, false);
        }
    }

    /** One parameter value that is being decompiled, and the item it comes from. */
    public static final class ValueContext {

        private final Decompilation decompilation;
        private final CommandSpec command;
        private final ParamSpec param;
        private final JsonNode item;

        ValueContext(Decompilation decompilation, CommandSpec command, ParamSpec param, JsonNode item) {
            this.decompilation = decompilation;
            this.command = command;
            this.param = param;
            this.item = item;
        }

        public Decompilation decompilation() {
            return decompilation;
        }

        public CommandSpec command() {
            return command;
        }

        public ParamSpec param() {
            return param;
        }

        /** The value of the parameter in the item, or null when the item does not have it. */
        public JsonNode value() {
            return param.hasOutputField() ? JsonPaths.get(item, param.outputPath()) : null;
        }

        /** A companion field next to the parameter's field, or null. */
        public JsonNode companion(String jsonField) {
            String path = param.outputPath() == null ? jsonField : JsonPaths.sibling(param.outputPath(), jsonField);
            return JsonPaths.get(item, path);
        }

        /** Stops the decompilation of the item, which is then written with raw(...). */
        public UnrepresentableException unrepresentable(String reason) {
            return new UnrepresentableException(command.name() + "." + param.name() + ": " + reason);
        }
    }
}
