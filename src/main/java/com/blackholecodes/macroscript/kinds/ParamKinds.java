package com.blackholecodes.macroscript.kinds;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.compiler.Compilation;
import com.blackholecodes.macroscript.compiler.Items.JsonPaths;
import com.blackholecodes.macroscript.decompiler.Decompilation.ValueContext;
import com.blackholecodes.macroscript.kinds.CompositeKinds.AppKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.AppListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.BlockRefKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.BlockRefListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ConditionKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ContactKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ContactListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.DictPathKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.HttpParamsKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ObjectKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.ObjectListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.StreamMapKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.TriggerListKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.VariableKind;
import com.blackholecodes.macroscript.kinds.CompositeKinds.VariableListKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.BoolKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.ColorKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.ColorListKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.DecimalKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.DurationKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.EnumKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.FixedKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.FlagsKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.IntKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.StringKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.TextKind;
import com.blackholecodes.macroscript.mapping.CommandSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.ParamKind;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds the handler for each kind of command parameter. Every parameter in the mapping file has
 * a kind (bool, int, enum, duration, app, ...), and each kind has one handler class that knows
 * how to turn a MacroScript value into JSON and back.
 *
 * <p>Where it fits: compiler → CommandEmitter → <b>the handler of each argument's kind</b> → JSON
 * (and the other way round in the decompiler).
 *
 * <p><b>Design: the "Strategy" pattern.</b> Every handler implements the same interface,
 * {@link ParamKindHandler}, with two methods: {@code compile} and {@code decompile}. The
 * compiler never needs to know which kind it is dealing with; it asks
 * {@code ParamKinds.instance().handler(param.kind())} and calls the method. To support a new
 * kind, write one new handler class and register it in the constructor below.
 *
 * <p>For example, a DURATION parameter stored in seconds: the handler of DURATION turns the
 * MacroScript value {@code 1m30s} into the JSON number {@code 90}, and the decompiler turns
 * {@code 90} back into {@code 1m30s}.
 *
 * <p>Also in this file: {@link ParamKindHandler}, {@link ArgumentContext}, {@link JsonValues},
 * {@link ValueHelpers}.
 */
public final class ParamKinds {

    private static final ParamKinds INSTANCE = new ParamKinds();

    private final Map<ParamKind, ParamKindHandler> handlers = new EnumMap<>(ParamKind.class);

    private ParamKinds() {
        StringKind string = new StringKind();
        ObjectKind object = new ObjectKind();
        register(ParamKind.BOOL, new BoolKind());
        register(ParamKind.INT, new IntKind());
        register(ParamKind.DECIMAL, new DecimalKind());
        register(ParamKind.STRING, string);
        register(ParamKind.APP_NAME, string);
        register(ParamKind.TEXT, new TextKind());
        register(ParamKind.ENUM, new EnumKind());
        register(ParamKind.FLAGS, new FlagsKind());
        register(ParamKind.DURATION, new DurationKind());
        register(ParamKind.COLOR, new ColorKind());
        register(ParamKind.COLOR_LIST, new ColorListKind());
        register(ParamKind.VARIABLE, new VariableKind());
        register(ParamKind.VARIABLE_LIST, new VariableListKind());
        register(ParamKind.DICT_PATH, new DictPathKind());
        register(ParamKind.APP, new AppKind());
        register(ParamKind.APP_LIST, new AppListKind());
        register(ParamKind.CONTACT, new ContactKind());
        register(ParamKind.CONTACT_LIST, new ContactListKind());
        register(ParamKind.LIST, new ListKind());
        register(ParamKind.OBJECT, object);
        register(ParamKind.RAW_OBJECT, object);
        register(ParamKind.OBJECT_LIST, new ObjectListKind());
        register(ParamKind.HTTP_PARAMS, new HttpParamsKind());
        register(ParamKind.BLOCK_REF, new BlockRefKind());
        register(ParamKind.BLOCK_REF_LIST, new BlockRefListKind());
        register(ParamKind.TRIGGER_LIST, new TriggerListKind());
        register(ParamKind.CONDITION, new ConditionKind());
        register(ParamKind.STREAM_MAP, new StreamMapKind());
        register(ParamKind.FIXED, new FixedKind());
        for (ParamKind kind : ParamKind.values()) {
            if (!handlers.containsKey(kind)) {
                throw new IllegalStateException("No handler for parameter kind " + kind);
            }
        }
    }

    public static ParamKinds instance() {
        return INSTANCE;
    }

    public ParamKindHandler handler(ParamKind kind) {
        return handlers.get(kind);
    }

    private void register(ParamKind kind, ParamKindHandler handler) {
        handlers.put(kind, handler);
    }

    /**
     * Converts the value of one kind of parameter between MacroScript and MacroDroid JSON.
     *
     * <p>There is one handler for each {@link com.blackholecodes.macroscript.mapping.ParamSpec.ParamKind}.
     * To support a new kind, add the kind to the enum, write a handler, and register it in
     * {@link ParamKinds}.
     */
    public interface ParamKindHandler {

        /** Checks the MacroScript value of an argument and writes its JSON into the item. */
        void compile(ArgumentContext argument);

        /**
         * Writes the JSON value of the parameter as MacroScript source. It is called only when
         * the item has a value for the parameter (or, for a parameter with no field of its own,
         * always).
         *
         * @return the source text, or empty when the value is better left out
         * @throws com.blackholecodes.macroscript.decompiler.Decompilation.UnrepresentableException when the
         *         value cannot be written with normal syntax
         */
        Optional<String> decompile(ValueContext value);
    }

    /** One argument that is being compiled, and the item it is written into. */
    public static final class ArgumentContext {

        private final Compilation compilation;
        private final CommandSpec command;
        private final ParamSpec param;
        private final Expr value;
        private final ObjectNode item;

        public ArgumentContext(Compilation compilation, CommandSpec command, ParamSpec param, Expr value, ObjectNode item) {
            this.compilation = compilation;
            this.command = command;
            this.param = param;
            this.value = value;
            this.item = item;
        }

        public Compilation compilation() {
            return compilation;
        }

        public CommandSpec command() {
            return command;
        }

        public ParamSpec param() {
            return param;
        }

        /** The MacroScript expression given for the argument. */
        public Expr value() {
            return value;
        }

        public JsonNodeFactory json() {
            return JsonNodeFactory.instance;
        }

        /** Writes the value of the parameter to its output field. */
        public void write(JsonNode node) {
            JsonPaths.put(item, param.outputPath(), node);
        }

        /** Writes a companion field, such as the display name that goes with a package name. */
        public void writeCompanion(String jsonField, JsonNode node) {
            String path = param.outputPath() == null ? jsonField : JsonPaths.sibling(param.outputPath(), jsonField);
            JsonPaths.put(item, path, node);
        }

        /** Reports an error about the argument. The message is prefixed with the argument name. */
        public void error(String message) {
            error(value, message);
        }

        /** Reports an error about one part of the argument value. */
        public void error(Expr part, String message) {
            compilation.error(part.range(), "'" + param.name() + "' " + message);
        }
    }

    /** Converts MacroScript literals to JSON values. */
    public static final class JsonValues {

        private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

        private JsonValues() {
        }

        /** An int node when the value fits in an int, otherwise a long node. */
        public static JsonNode number(long value) {
            return value == (int) value ? JSON.numberNode((int) value) : JSON.numberNode(value);
        }

        /**
         * Converts a literal, list or object to JSON with no knowledge of the target field.
         *
         * @param magicText true when strings and bare variable names become magic text
         */
        public static Optional<JsonNode> convert(Compilation compilation, Expr value, boolean magicText) {
            if (value instanceof Expr.IntLiteral number) {
                return Optional.of(number(number.value()));
            }
            if (value instanceof Expr.DecimalLiteral number) {
                return Optional.of(JSON.numberNode(number.value()));
            }
            if (value instanceof Expr.BoolLiteral bool) {
                return Optional.of(JSON.booleanNode(bool.value()));
            }
            if (value instanceof Expr.NullLiteral) {
                return Optional.of(JSON.nullNode());
            }
            if (value instanceof Expr.ColorLiteral color) {
                return Optional.of(JSON.numberNode(color.argb()));
            }
            if (value instanceof Expr.StringLiteral literal) {
                return textNode(string(compilation, literal, magicText));
            }
            if (value instanceof Expr.ListLiteral list) {
                ArrayNode array = JSON.arrayNode();
                for (Expr element : list.elements()) {
                    Optional<JsonNode> converted = convert(compilation, element, magicText);
                    if (converted.isEmpty()) {
                        return Optional.empty();
                    }
                    array.add(converted.get());
                }
                return Optional.of(array);
            }
            if (value instanceof Expr.ObjectLiteral object) {
                ObjectNode node = JSON.objectNode();
                for (Expr.ObjectEntry entry : object.entries()) {
                    Optional<JsonNode> converted = convert(compilation, entry.value(), magicText);
                    if (converted.isEmpty()) {
                        return Optional.empty();
                    }
                    node.set(entry.key(), converted.get());
                }
                return Optional.of(node);
            }
            boolean isReference = value instanceof Expr.Name || value instanceof Expr.SysValue
                    || value instanceof Expr.Index;
            if (magicText && isReference) {
                return textNode(compilation.magicText().reference(value));
            }
            compilation.error(value.range(), "Expected a literal value here (a number, string, bool, list or object).");
            return Optional.empty();
        }

        /** The text as a JSON string node, or empty when there is no text (after an error). */
        private static Optional<JsonNode> textNode(Optional<String> text) {
            if (text.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(JSON.textNode(text.get()));
        }

        /** The text of a string literal, as magic text or as plain text with no ${...} parts. */
        public static Optional<String> string(Compilation compilation, Expr.StringLiteral literal, boolean magicText) {
            if (magicText) {
                return compilation.magicText().text(literal);
            }
            if (literal.hasInterpolation()) {
                compilation.error(literal.range(), "This value does not support ${...}. Write plain text.");
                return Optional.empty();
            }
            return literal.plainText();
        }
    }

    /** Reads the small value helpers {@code app(...)} and {@code contact(...)}. */
    static final class ValueHelpers {

        private ValueHelpers() {
        }

        /**
         * Reads a helper call whose arguments are 1 to {@code maxArguments} plain strings.
         *
         * @return the strings, or empty after an error was reported
         */
        static Optional<List<String>> strings(ArgumentContext argument, Expr.Call call, int maxArguments, String example) {
            int count = call.arguments().size();
            if (count < 1 || count > maxArguments) {
                argument.error(call, "needs " + example + ".");
                return Optional.empty();
            }
            List<String> values = new ArrayList<>();
            for (Expr.Argument arg : call.arguments()) {
                if (arg.name() != null || !(arg.value() instanceof Expr.StringLiteral literal) || literal.hasInterpolation()) {
                    argument.error(arg.value(), "needs " + example + ".");
                    return Optional.empty();
                }
                values.add(literal.plainText().orElseThrow());
            }
            return Optional.of(values);
        }

        /** The elements of a list literal, or the value itself as a list of one. */
        static List<Expr> elements(Expr value) {
            return value instanceof Expr.ListLiteral list ? list.elements() : List.of(value);
        }
    }
}
