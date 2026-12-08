package com.blackholecodes.macroscript.kinds;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.compiler.Compilation.Reference;
import com.blackholecodes.macroscript.compiler.Items.ConstraintList;
import com.blackholecodes.macroscript.compiler.Items.DictionaryKeys;
import com.blackholecodes.macroscript.decompiler.Decompilation.ValueContext;
import com.blackholecodes.macroscript.decompiler.SourceWriter.JsonSource;
import com.blackholecodes.macroscript.decompiler.SourceWriter.StringLiterals;
import com.blackholecodes.macroscript.kinds.ParamKinds.ArgumentContext;
import com.blackholecodes.macroscript.kinds.ParamKinds.JsonValues;
import com.blackholecodes.macroscript.kinds.ParamKinds.ParamKindHandler;
import com.blackholecodes.macroscript.kinds.ParamKinds.ValueHelpers;
import com.blackholecodes.macroscript.kinds.ScalarKinds.EnumKind;
import com.blackholecodes.macroscript.kinds.ScalarKinds.FlagsKind;
import com.blackholecodes.macroscript.mapping.ParamSpec.ConstantSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.VariableEmit;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The handlers of the parameter kinds that hold a structure or refer to something: variables,
 * dict paths, apps, contacts, lists, objects, HTTP parameters, action blocks, nested triggers,
 * conditions and volume levels per stream. See {@link ParamKinds} for how handlers are used.
 *
 * <p>For example the APP handler turns {@code app("com.spotify.music", "Spotify")} into the
 * package name field plus a companion field with the name to show.
 *
 * <p>Also in this file: {@link VariableKind}, {@link VariableListKind}, {@link DictPathKind},
 * {@link AppKind}, {@link AppListKind}, {@link ContactKind}, {@link ContactListKind},
 * {@link ListKind}, {@link ObjectKind}, {@link ObjectListKind}, {@link HttpParamsKind},
 * {@link BlockRefKind}, {@link BlockRefListKind}, {@link TriggerListKind}, {@link ConditionKind},
 * {@link StreamMapKind}.
 */
final class CompositeKinds {

    private CompositeKinds() {
    }

    /**
     * A variable name, optionally with a path into a dict or array: {@code result} or
     * {@code data["a"]["b"]}. Depending on the parameter, the compiler writes the name, a
     * MacroDroidVariable object or a VariableWithDictionaryKeys object, and fills the companion
     * dictionary-path field.
     */
    static final class VariableKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Optional<Reference.Variable> resolved = argument.compilation().references().resolveVariable(argument.value());
            if (resolved.isEmpty()) {
                return;
            }
            Reference.Variable variable = resolved.get();
            Optional<List<String>> keys = DictionaryKeys.render(argument.compilation(), variable.keys());
            if (keys.isEmpty()) {
                return;
            }
            ParamSpec param = argument.param();
            VariableEmit emit = param.emit() != null ? param.emit() : VariableEmit.VARIABLE_NAME;

            if (emit == VariableEmit.VARIABLE_WITH_KEYS) {
                ObjectNode node = argument.json().objectNode();
                node.put("variableName", variable.symbol().name());
                if (!keys.get().isEmpty()) {
                    node.set("dictionaryKeys", DictionaryKeys.keysObject(keys.get()));
                }
                argument.write(node);
                return;
            }

            JsonNode node = emit == VariableEmit.VARIABLE_OBJECT
                    ? variable.symbol().toReference()
                    : argument.json().textNode(variable.symbol().name());
            argument.write(node);
            if (keys.get().isEmpty()) {
                return;
            }
            if (param.dictPathField() == null) {
                argument.error("takes a whole variable, not a dict or array entry.");
                return;
            }
            boolean keysObject = true;
            Optional<ParamSpec> pathParam = argument.command().paramByJsonField(param.dictPathField());
            if (pathParam.isPresent()) {
                keysObject = pathParam.get().usesKeysObject();
            }
            argument.writeCompanion(param.dictPathField(), DictionaryKeys.toJson(keys.get(), keysObject));
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (value.isTextual() && value.asText().isEmpty()) {
                return Optional.empty();
            }
            ParamSpec param = context.param();
            VariableEmit emit = param.emit() != null ? param.emit() : VariableEmit.VARIABLE_NAME;
            JsonNode keys = param.dictPathField() == null ? null : context.companion(param.dictPathField());
            return Optional.of(context.decompilation().variable(value, emit, keys));
        }
    }

    /** A list of variable names. The compiler writes the names as strings. */
    static final class VariableListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Expr value = argument.value();
            List<Expr> names = value instanceof Expr.ListLiteral list ? list.elements() : List.of(value);
            ArrayNode array = argument.json().arrayNode();
            for (Expr name : names) {
                if (name instanceof Expr.NullLiteral) {
                    array.addNull();
                    continue;
                }
                Optional<Reference.Variable> variable = argument.compilation().references().resolveVariable(name);
                if (variable.isEmpty()) {
                    return;
                }
                array.add(variable.get().symbol().name());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of variable names");
            }
            List<String> names = new ArrayList<>();
            for (JsonNode name : value) {
                if (name.isNull()) {
                    names.add("null");
                } else if (name.isTextual()) {
                    names.add(context.decompilation().variable(name, VariableEmit.VARIABLE_NAME, null));
                } else {
                    throw context.unrepresentable("expected variable names");
                }
            }
            return Optional.of("[" + String.join(", ", names) + "]");
        }
    }

    /**
     * The path into a dict or array. It is normally filled from the variable argument
     * ({@code data["a"]}), but a list of keys can also be given.
     */
    static final class DictPathKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.ListLiteral list)) {
                argument.error("needs a list of keys, for example [\"a\", \"b\"].");
                return;
            }
            List<String> keys = new ArrayList<>();
            for (Expr key : list.elements()) {
                Optional<String> text = argument.compilation().magicText().key(key);
                if (text.isEmpty()) {
                    return;
                }
                keys.add(text.get());
            }
            argument.write(DictionaryKeys.toJson(keys, argument.param().usesKeysObject()));
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            JsonNode keys = value.isObject() ? value.path("keys") : value;
            if (!keys.isArray() || keys.isEmpty()) {
                return Optional.empty();
            }
            List<String> quoted = new ArrayList<>();
            for (JsonNode key : keys) {
                quoted.add(StringLiterals.quote(key.asText()));
            }
            return Optional.of("[" + String.join(", ", quoted) + "]");
        }
    }

    /**
     * An app: {@code app("com.whatsapp", "WhatsApp")} or a package name string. The compiler
     * fills the package field and its companion name field.
     */
    static final class AppKind implements ParamKindHandler {

        static final String EXAMPLE = "app(\"com.whatsapp\", \"WhatsApp\")";

        @Override
        public void compile(ArgumentContext argument) {
            Optional<App> app = read(argument, argument.value());
            if (app.isEmpty()) {
                return;
            }
            argument.write(argument.json().textNode(app.get().packageName()));
            if (argument.param().companion() != null) {
                argument.writeCompanion(argument.param().companion(), argument.json().textNode(app.get().displayName()));
            }
        }

        /** A package name and the name to show for it. */
        record App(String packageName, String displayName) {
        }

        static Optional<App> read(ArgumentContext argument, Expr value) {
            if (value instanceof Expr.StringLiteral literal && !literal.hasInterpolation()) {
                String packageName = literal.plainText().orElseThrow();
                return Optional.of(new App(packageName, packageName));
            }
            if (value instanceof Expr.Call call && call.name().equals("app")) {
                Optional<List<String>> strings = ValueHelpers.strings(argument, call, 2, EXAMPLE);
                if (strings.isEmpty()) {
                    return Optional.empty();
                }
                String packageName = strings.get().get(0);
                // Without a display name, the package name is shown.
                String displayName = strings.get().size() > 1 ? strings.get().get(1) : packageName;
                return Optional.of(new App(packageName, displayName));
            }
            argument.error(value, "needs an app, for example " + EXAMPLE + ".");
            return Optional.empty();
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            JsonNode name = context.param().companion() == null ? null : context.companion(context.param().companion());
            return Optional.of(source(value.asText(), name == null || name.isNull() ? null : name.asText()));
        }

        /** {@code app("pkg")} or {@code app("pkg", "Name")}. */
        static String source(String packageName, String displayName) {
            if (displayName == null || displayName.equals(packageName)) {
                return "app(" + StringLiterals.quote(packageName) + ")";
            }
            return "app(" + StringLiterals.quote(packageName) + ", " + StringLiterals.quote(displayName) + ")";
        }
    }

    /**
     * A list of apps: {@code [app("com.whatsapp", "WhatsApp"), app("org.telegram.messenger")]}.
     * The compiler fills the package list and the parallel name list.
     */
    static final class AppListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            ArrayNode packages = argument.json().arrayNode();
            ArrayNode names = argument.json().arrayNode();
            for (Expr element : ValueHelpers.elements(argument.value())) {
                Optional<AppKind.App> app = AppKind.read(argument, element);
                if (app.isEmpty()) {
                    return;
                }
                packages.add(app.get().packageName());
                names.add(app.get().displayName());
            }
            argument.write(packages);
            if (argument.param().companion() != null) {
                argument.writeCompanion(argument.param().companion(), names);
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode packages = context.value();
            if (!packages.isArray()) {
                throw context.unrepresentable("expected a list of package names");
            }
            JsonNode names = context.param().companion() == null ? null : context.companion(context.param().companion());
            List<String> apps = new ArrayList<>();
            for (int i = 0; i < packages.size(); i++) {
                if (!packages.get(i).isTextual()) {
                    throw context.unrepresentable("expected package names");
                }
                JsonNode name = names != null && names.isArray() && i < names.size() ? names.get(i) : null;
                apps.add(AppKind.source(packages.get(i).asText(), name == null || !name.isTextual() ? null : name.asText()));
            }
            return Optional.of("[" + String.join(", ", apps) + "]");
        }
    }

    /**
     * A contact: {@code contact("Mom")} or {@code contact("Mom", "+15551234567")}. The compiler
     * writes a Contact object with placeholder IDs that MacroDroid resolves on the phone.
     */
    static final class ContactKind implements ParamKindHandler {

        private static final String EXAMPLE = "contact(\"Mom\") or contact(\"Mom\", \"+15551234567\")";

        @Override
        public void compile(ArgumentContext argument) {
            Optional<ObjectNode> contact = read(argument, argument.value());
            if (contact.isPresent()) {
                argument.write(contact.get());
            }
        }

        static Optional<ObjectNode> read(ArgumentContext argument, Expr value) {
            if (!(value instanceof Expr.Call call) || !call.name().equals("contact")) {
                argument.error(value, "needs " + EXAMPLE + ".");
                return Optional.empty();
            }
            Optional<List<String>> strings = ValueHelpers.strings(argument, call, 2, EXAMPLE);
            if (strings.isEmpty()) {
                return Optional.empty();
            }
            ObjectNode contact = argument.json().objectNode();
            contact.put("m_id", "-1");
            contact.put("m_lookupKey", "-1");
            contact.put("m_name", strings.get().get(0));
            contact.put("m_number", strings.get().size() > 1 ? strings.get().get(1) : "");
            return Optional.of(contact);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            return Optional.of(source(context, value));
        }

        static String source(ValueContext context, JsonNode contact) {
            if (!contact.isObject() || !contact.path("m_name").isTextual()) {
                throw context.unrepresentable("expected a contact object");
            }
            String number = contact.path("m_number").asText("");
            String name = StringLiterals.quote(contact.path("m_name").asText());
            return number.isEmpty() ? "contact(" + name + ")" : "contact(" + name + ", " + StringLiterals.quote(number) + ")";
        }
    }

    /** A list of contacts: {@code [contact("Mom"), contact("Dad")]}. */
    static final class ContactListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : ValueHelpers.elements(argument.value())) {
                Optional<ObjectNode> contact = ContactKind.read(argument, element);
                if (contact.isEmpty()) {
                    return;
                }
                array.add(contact.get());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            List<String> contacts = new ArrayList<>();
            for (JsonNode contact : value) {
                contacts.add(ContactKind.source(context, contact));
            }
            return Optional.of("[" + String.join(", ", contacts) + "]");
        }
    }

    /** A list literal. A single value is taken as a list of one. */
    static final class ListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            boolean magicText = argument.param().interpolation();
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : ValueHelpers.elements(argument.value())) {
                Optional<JsonNode> converted = JsonValues.convert(argument.compilation(), element, magicText);
                if (converted.isEmpty()) {
                    return;
                }
                array.add(converted.get());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list");
            }
            boolean magicText = context.param().interpolation();
            List<String> elements = new ArrayList<>();
            for (JsonNode element : value) {
                elements.add(magicText && element.isTextual()
                        ? context.decompilation().textLiteral(element.asText())
                        : JsonSource.literal(element));
            }
            return Optional.of("[" + String.join(", ", elements) + "]");
        }
    }

    /** An object literal, copied to JSON as written. Used for object and rawObject parameters. */
    static final class ObjectKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.ObjectLiteral)) {
                argument.error("needs an object, for example {\"key\": \"value\"}.");
                return;
            }
            Optional<JsonNode> json = JsonValues.convert(argument.compilation(), argument.value(), true);
            if (json.isPresent()) {
                argument.write(json.get());
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isObject()) {
                throw context.unrepresentable("expected an object");
            }
            return Optional.of(JsonSource.literal(value));
        }
    }

    /** A list of object literals. */
    static final class ObjectListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : ValueHelpers.elements(argument.value())) {
                if (!(element instanceof Expr.ObjectLiteral)) {
                    argument.error(element, "needs a list of objects, for example [{\"name\": \"a\"}].");
                    return;
                }
                Optional<JsonNode> converted = JsonValues.convert(argument.compilation(), element, true);
                if (converted.isEmpty()) {
                    return;
                }
                array.add(converted.get());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of objects");
            }
            for (JsonNode element : value) {
                if (!element.isObject()) {
                    throw context.unrepresentable("expected objects");
                }
            }
            return Optional.of(JsonSource.literal(value));
        }
    }

    /**
     * HTTP headers or query parameters: {@code {"Accept": "application/json"}}. The compiler
     * writes {@code [{"paramName": ..., "paramValue": ...}]}. Values support magic text.
     */
    static final class HttpParamsKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.ObjectLiteral object)) {
                argument.error("needs an object of names and values, for example {\"Accept\": \"application/json\"}.");
                return;
            }
            ArrayNode array = argument.json().arrayNode();
            for (Expr.ObjectEntry entry : object.entries()) {
                Optional<String> value = argument.compilation().magicText().textValue(entry.value());
                if (value.isEmpty()) {
                    return;
                }
                ObjectNode param = array.addObject();
                param.put("paramName", entry.key());
                param.put("paramValue", value.get());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of parameters");
            }
            if (value.isEmpty()) {
                return Optional.of("{}");
            }
            List<String> entries = new ArrayList<>();
            for (JsonNode param : value) {
                if (!param.path("paramName").isTextual()) {
                    throw context.unrepresentable("expected paramName and paramValue");
                }
                entries.add(StringLiterals.quote(param.path("paramName").asText()) + ": "
                        + context.decompilation().textLiteral(param.path("paramValue").asText("")));
            }
            return Optional.of("{" + String.join(", ", entries) + "}");
        }
    }

    /**
     * An action block to run from a button or a click: {@code block("Name", inputs: {...},
     * outputs: {...})}. The compiler exports the block and writes an ActionBlockData object.
     */
    static final class BlockRefKind implements ParamKindHandler {

        static final String EXAMPLE = "block(\"Block Name\", inputs: {...}, outputs: {...})";

        @Override
        public void compile(ArgumentContext argument) {
            if (argument.value() instanceof Expr.Call call && call.name().equals("block")) {
                Optional<ObjectNode> data = argument.compilation().actionBlocks().blockData(argument.compilation(), call);
                if (data.isPresent()) {
                    argument.write(data.get());
                }
            } else {
                argument.error("needs " + EXAMPLE + ".");
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isObject()) {
                throw context.unrepresentable("expected an action block reference");
            }
            return Optional.of(context.decompilation().blockReference(value));
        }
    }

    /** A list of {@code block(...)} values or {@code null}, one per button. */
    static final class BlockRefListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.ListLiteral list)) {
                argument.error("needs a list of " + BlockRefKind.EXAMPLE + " or null.");
                return;
            }
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : list.elements()) {
                if (element instanceof Expr.NullLiteral) {
                    array.addNull();
                } else if (element instanceof Expr.Call call && call.name().equals("block")) {
                    Optional<ObjectNode> data = argument.compilation().actionBlocks().blockData(argument.compilation(), call);
                    if (data.isEmpty()) {
                        return;
                    }
                    array.add(data.get());
                } else {
                    argument.error(element, "needs " + BlockRefKind.EXAMPLE + " or null here.");
                    return;
                }
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of action block references");
            }
            List<String> elements = new ArrayList<>();
            for (JsonNode element : value) {
                elements.add(element.isNull() ? "null" : context.decompilation().blockReference(element));
            }
            return Optional.of("[" + String.join(", ", elements) + "]");
        }
    }

    /** One trigger call or a list of them, nested inside an action (for example waitFor). */
    static final class TriggerListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : ValueHelpers.elements(argument.value())) {
                if (!(element instanceof Expr.Call call)) {
                    argument.error(element, "needs a trigger call, for example shakeDevice().");
                    return;
                }
                Optional<ObjectNode> trigger = argument.compilation().triggers().compileCall(call);
                if (trigger.isEmpty()) {
                    return;
                }
                array.add(trigger.get());
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray() || value.isEmpty()) {
                return Optional.empty();
            }
            List<String> triggers = new ArrayList<>();
            for (JsonNode trigger : value) {
                triggers.add(context.decompilation().triggerCall(trigger));
            }
            return Optional.of(triggers.size() == 1 ? triggers.get(0) : "[" + String.join(", ", triggers) + "]");
        }
    }

    /** A condition expression, compiled to a list of constraints. */
    static final class ConditionKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Optional<ConstraintList> constraints = argument.compilation().conditions().compile(argument.value());
            if (constraints.isPresent()) {
                argument.write(constraints.get().toJson());
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray() || value.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(context.decompilation().condition(value));
        }
    }

    /**
     * Volume levels per audio stream: {@code {MUSIC: 0, RINGER: 50}}. The compiler fills two
     * parallel arrays with one entry per stream: which streams to change, and their levels.
     */
    static final class StreamMapKind implements ParamKindHandler {

        /** The parameter that says which streams change. */
        static final String INDEX_PARAM = "streamIndexArray";
        /** The parameter that holds the volume percent of each stream. */
        static final String VOLUME_PARAM = "streamVolumeArray";

        @Override
        public void compile(ArgumentContext argument) {
            ParamSpec param = argument.param();
            if (!(argument.value() instanceof Expr.ObjectLiteral object)) {
                argument.error("needs stream levels, for example {MUSIC: 50, RINGER: 80}.");
                return;
            }
            int streamCount = param.constants().size();
            boolean[] changed = new boolean[streamCount];
            int[] volumes = new int[streamCount];
            for (Expr.ObjectEntry entry : object.entries()) {
                Optional<ConstantSpec> stream = param.constant(entry.key());
                if (stream.isEmpty()) {
                    argument.error(entry.value(), "has no stream " + entry.key() + ". Use one of: "
                            + EnumKind.listed(param.constantNames()) + ".");
                    return;
                }
                if (!(entry.value() instanceof Expr.IntLiteral level) || level.value() < 0 || level.value() > 100) {
                    argument.error(entry.value(), "needs a volume percent from 0 to 100.");
                    return;
                }
                int index = stream.get().value().asInt();
                changed[index] = true;
                volumes[index] = (int) level.value();
            }
            ArrayNode changedArray = argument.json().arrayNode();
            ArrayNode volumeArray = argument.json().arrayNode();
            for (int i = 0; i < streamCount; i++) {
                changedArray.add(changed[i]);
                volumeArray.add(volumes[i]);
            }
            writeTo(argument, INDEX_PARAM, changedArray);
            writeTo(argument, VOLUME_PARAM, volumeArray);
        }

        private static void writeTo(ArgumentContext argument, String paramName, ArrayNode value) {
            Optional<ParamSpec> target = argument.command().param(paramName);
            if (target.isPresent()) {
                argument.writeCompanion(target.get().jsonField(), value);
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode changed = companionArray(context, INDEX_PARAM);
            JsonNode volumes = companionArray(context, VOLUME_PARAM);
            if (changed == null || volumes == null) {
                return Optional.empty();
            }
            List<String> entries = new ArrayList<>();
            for (int i = 0; i < changed.size() && i < volumes.size(); i++) {
                if (changed.get(i).asBoolean()) {
                    ConstantSpec stream = FlagsKind.constantWithValue(context.param(), i);
                    if (stream == null) {
                        throw context.unrepresentable("stream " + i + " has no name");
                    }
                    entries.add(stream.name() + ": " + volumes.get(i).asInt());
                }
            }
            return entries.isEmpty() ? Optional.empty() : Optional.of("{" + String.join(", ", entries) + "}");
        }

        private static JsonNode companionArray(ValueContext context, String paramName) {
            Optional<ParamSpec> param = context.command().param(paramName);
            if (param.isEmpty()) {
                return null;
            }
            JsonNode node = context.companion(param.get().jsonField());
            if (node == null || !node.isArray()) {
                return null;
            }
            return node;
        }
    }
}
