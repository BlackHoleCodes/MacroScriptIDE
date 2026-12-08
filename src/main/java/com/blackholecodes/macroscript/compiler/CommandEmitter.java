package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.compiler.Compilation.Reference;
import com.blackholecodes.macroscript.compiler.Items.DictionaryKeys;
import com.blackholecodes.macroscript.compiler.Items.JsonPaths;
import com.blackholecodes.macroscript.kinds.ParamKinds.ArgumentContext;
import com.blackholecodes.macroscript.kinds.ParamKinds.JsonValues;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandStatus;
import com.blackholecodes.macroscript.mapping.CommandSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.ConstantSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.ParamKind;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiles a call of a command from the mapping file into one MacroDroid item.
 *
 * <p>Where it fits: syntax tree → compiler → <b>CommandEmitter</b> for each command call → JSON.
 *
 * <p>For example {@code setWifi(TURN_OFF)}: the mapping says the action {@code setWifi} has the
 * class type {@code SetWifiAction} and a positional parameter {@code state} of kind ENUM whose
 * constant {@code TURN_OFF} has the value 1, stored in the field {@code m_state}. So the result is
 * <pre>
 * {"m_classType": "SetWifiAction", "m_state": 1, ...the fields every item has...}
 * </pre>
 * This class matches the arguments to the parameters, checks required ones, and leaves the
 * writing of each value to the handler of its parameter kind (see
 * {@link com.blackholecodes.macroscript.kinds.ParamKinds}).
 *
 * <p>Also in this file: {@link ParamCondition}, {@link HelperCalls}, {@link Suggestions}.
 */
public final class CommandEmitter {

    private final Compilation compilation;

    CommandEmitter(Compilation compilation) {
        this.compilation = compilation;
    }

    /** Finds the command for a call and reports an error when there is none. */
    public Optional<CommandSpec> lookup(CommandCategory category, Expr.Call call) {
        Optional<CommandSpec> spec = compilation.mapping().command(category, call.name());
        if (spec.isEmpty()) {
            compilation.error(call.nameRange(), unknownCommandMessage(category, call.name()));
            return Optional.empty();
        }
        CommandSpec command = spec.get();
        if (command.status() == CommandStatus.SYNTAX) {
            compilation.error(call.nameRange(), "'" + call.name() + "' cannot be called. Write it with the syntax "
                    + command.syntax() + ".");
            return Optional.empty();
        }
        if (command.status() == CommandStatus.DEPRECATED) {
            String reason = command.notes().isEmpty() ? "" : " " + command.notes().get(0);
            compilation.warning(call.nameRange(), "'" + call.name() + "' is deprecated." + reason);
        }
        if (command.warning() != null) {
            compilation.warning(call.nameRange(), command.warning());
        }
        return spec;
    }

    /** Compiles a call to a new item. Returns empty after an error was reported. */
    public Optional<ObjectNode> compileCall(CommandCategory category, Expr.Call call) {
        Optional<CommandSpec> spec = lookup(category, call);
        if (spec.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = Items.create(spec.get().classType());
        if (!writeArguments(spec.get(), call, item)) {
            return Optional.empty();
        }
        return Optional.of(item);
    }

    /**
     * Checks the arguments of a call against a command and writes them into an item.
     *
     * @return false when there was an error
     */
    public boolean writeArguments(CommandSpec spec, Expr.Call call, ObjectNode item) {
        return writeArguments(spec, call, item, true);
    }

    /**
     * Writes the arguments of a call into an item.
     *
     * @param checkRequired false when the call gives only some of the command's fields, as
     *                      {@code prompt(...)} does for SetVariableAction
     * @return false when there was an error
     */
    public boolean writeArguments(CommandSpec spec, Expr.Call call, ObjectNode item, boolean checkRequired) {
        int errorsBefore = compilation.diagnostics().errorCount();
        Map<ParamSpec, Expr.Argument> bound = bind(spec, call);

        // Compile the given arguments first, so required-when conditions can see their values.
        for (ParamSpec param : spec.params()) {
            Expr.Argument argument = bound.get(param);
            if (argument != null) {
                compileArgument(spec, param, argument, item);
            }
        }
        for (ParamSpec param : spec.params()) {
            if (checkRequired && !bound.containsKey(param)) {
                writeMissing(spec, param, call, item);
            }
        }
        for (Map.Entry<ParamSpec, Expr.Argument> entry : bound.entrySet()) {
            warnIfUnused(spec, entry.getKey(), entry.getValue(), item);
        }
        return compilation.diagnostics().errorCount() == errorsBefore;
    }

    /** Matches each argument of the call to a parameter. */
    private Map<ParamSpec, Expr.Argument> bind(CommandSpec spec, Expr.Call call) {
        Map<ParamSpec, Expr.Argument> bound = new LinkedHashMap<>();
        boolean unnamedSeen = false;
        for (Expr.Argument argument : call.arguments()) {
            Optional<ParamSpec> param;
            if (argument.name() == null) {
                if (unnamedSeen) {
                    compilation.error(argument.range(), "Only one argument can be written without a name. Write the "
                            + "others as name: value. " + spec.name() + " takes: " + describeArguments(spec) + ".");
                    continue;
                }
                unnamedSeen = true;
                param = spec.positionalParam();
                if (param.isEmpty()) {
                    compilation.error(argument.range(), spec.name() + " has no argument that can be written without a name. "
                            + "Write name: value. " + spec.name() + " takes: " + describeArguments(spec) + ".");
                    continue;
                }
            } else {
                param = spec.param(argument.name());
                if (param.isEmpty()) {
                    compilation.error(argument.range(), spec.name() + " has no argument '" + argument.name() + "'."
                            + Suggestions.didYouMean(argument.name(), spec.argumentNames())
                            + " It takes: " + describeArguments(spec) + ".");
                    continue;
                }
            }
            if (bound.containsKey(param.get())) {
                compilation.error(argument.range(), "The argument '" + param.get().name() + "' is given twice.");
                continue;
            }
            bound.put(param.get(), argument);
        }
        return bound;
    }

    private void compileArgument(CommandSpec spec, ParamSpec param, Expr.Argument argument, ObjectNode item) {
        if (argument.value() instanceof Expr.NullLiteral) {
            if (param.hasOutputField()) {
                JsonPaths.put(item, param.outputPath(), item.nullNode());
            }
            return;
        }
        ArgumentContext context = new ArgumentContext(compilation, spec, param, argument.value(), item);
        compilation.kinds().handler(param.kind()).compile(context);
        omitIfDefault(param, item);
    }

    /** Leaves out an optional argument that holds the value MacroDroid uses anyway. */
    private void omitIfDefault(ParamSpec param, ObjectNode item) {
        if (param.required() || !param.hasOutputField()) {
            return;
        }
        if (param.isDefault(JsonPaths.get(item, param.outputPath()))) {
            JsonPaths.remove(item, param.outputPath());
        }
    }

    private void writeMissing(CommandSpec spec, ParamSpec param, Expr.Call call, ObjectNode item) {
        if (!param.hasOutputField()) {
            return;
        }
        if (param.kind() == ParamKind.FIXED) {
            JsonPaths.put(item, param.outputPath(), param.defaultJson());
            return;
        }
        if (param.isFilledByCompiler() || JsonPaths.get(item, param.outputPath()) != null) {
            return;
        }
        boolean required = param.required()
                || ParamCondition.evaluate(param.requiredWhen(), spec, p -> currentValue(p, item)).orElse(false);
        if (!required) {
            return;
        }
        if (param.required() && param.defaultValue() != null) {
            JsonPaths.put(item, param.outputPath(), param.defaultJson());
            return;
        }
        if (param.required()) {
            compilation.error(call.nameRange(), spec.name() + " needs the argument '" + param.name() + "'."
                    + describeParam(param));
        } else {
            // The mapping's conditions do not know every alternative a command has (playSound
            // can use all-files access instead of a dynamic file name), so this is a warning.
            compilation.warning(call.nameRange(), spec.name() + " probably needs the argument '" + param.name()
                    + "' when " + param.requiredWhen() + "." + describeParam(param));
        }
    }

    private void warnIfUnused(CommandSpec spec, ParamSpec param, Expr.Argument argument, ObjectNode item) {
        Optional<Boolean> used = ParamCondition.evaluate(param.usedWhen(), spec, p -> currentValue(p, item));
        if (used.isPresent() && !used.get()) {
            compilation.warning(argument.range(), "'" + param.name() + "' is used only when " + param.usedWhen()
                    + ". MacroDroid ignores it here.");
        }
    }

    /** The JSON value a parameter has in the item, or its default when it is not written. */
    private static JsonNode currentValue(ParamSpec param, ObjectNode item) {
        JsonNode written = param.hasOutputField() ? JsonPaths.get(item, param.outputPath()) : null;
        return written != null ? written : param.defaultJson();
    }

    private String unknownCommandMessage(CommandCategory category, String name) {
        for (CommandCategory other : CommandCategory.values()) {
            if (other != category && compilation.mapping().command(other, name).isPresent()) {
                return "'" + name + "' is " + article(other) + " " + other.displayName() + ", not "
                        + article(category) + " " + category.displayName() + ". " + hintFor(category, other);
            }
        }
        List<String> names = new ArrayList<>(compilation.mapping().commandNames(category));
        return "Unknown " + category.displayName() + " '" + name + "'." + Suggestions.didYouMean(name, names);
    }

    private static String hintFor(CommandCategory wanted, CommandCategory found) {
        if (wanted == CommandCategory.CONSTRAINT && found == CommandCategory.TRIGGER) {
            return "A condition needs a constraint. Look for the constraint that checks the same state.";
        }
        return "Put it in the " + found.sectionName() + " block.";
    }

    private static String article(CommandCategory category) {
        return category == CommandCategory.ACTION ? "an" : "a";
    }

    private static String describeArguments(CommandSpec spec) {
        List<String> names = spec.argumentNames();
        return names.isEmpty() ? "no arguments" : String.join(", ", names);
    }

    /** A hint about what to write for a missing argument. */
    private static String describeParam(ParamSpec param) {
        if (param.constants().isEmpty() || param.constants().size() > 8) {
            return "";
        }
        return " Use one of: " + String.join(", ", param.constantNames()) + ".";
    }

    /**
     * Evaluates the {@code requiredWhen} and {@code usedWhen} conditions of the mapping file,
     * for example {@code "m_option=1"}, {@code "m_btState=2 or m_btState=3"} or
     * {@code "m_useVariable && !useUri"}.
     *
     * <p>Some conditions in the mapping are written in words ("m_intRandom && integer type").
     * Those cannot be evaluated, and the result is then empty, so the compiler does not enforce
     * them.
     */
    public static final class ParamCondition {

        private static final Pattern OR = Pattern.compile("\\s*(\\|\\||\\bor\\b|,)\\s*");
        private static final Pattern AND = Pattern.compile("\\s*(&&|\\band\\b)\\s*");
        private static final Pattern COMPARISON = Pattern.compile("([A-Za-z_][\\w.]*)\\s*(!=|=)\\s*(\\S+)");
        private static final Pattern FLAG = Pattern.compile("(!?)\\s*([A-Za-z_][\\w.]*)");

        private ParamCondition() {
        }

        /**
         * @param condition the condition text from the mapping
         * @param command   the command, used to find the parameters the condition names
         * @param valueOf   gives the current JSON value of a parameter, or null when it has none
         * @return the result, or empty when the condition cannot be evaluated
         */
        public static Optional<Boolean> evaluate(String condition, CommandSpec command, Function<ParamSpec, JsonNode> valueOf) {
            if (condition == null || condition.isBlank()) {
                return Optional.empty();
            }
            boolean any = false;
            for (String alternative : OR.split(condition.trim())) {
                boolean all = true;
                for (String term : AND.split(alternative.trim())) {
                    Optional<Boolean> result = evaluateTerm(term.trim(), command, valueOf);
                    if (result.isEmpty()) {
                        return Optional.empty();
                    }
                    all &= result.get();
                }
                any |= all;
            }
            return Optional.of(any);
        }

        private static Optional<Boolean> evaluateTerm(String term, CommandSpec command, Function<ParamSpec, JsonNode> valueOf) {
            Matcher comparison = COMPARISON.matcher(term);
            if (comparison.matches()) {
                Optional<ParamSpec> param = find(command, comparison.group(1));
                if (param.isEmpty()) {
                    return Optional.empty();
                }
                JsonNode actual = valueOf.apply(param.get());
                boolean equal = false;
                for (String expected : comparison.group(3).split("\\|")) {
                    equal |= matches(param.get(), actual, expected);
                }
                return Optional.of(comparison.group(2).equals("=") == equal);
            }
            Matcher flag = FLAG.matcher(term);
            if (flag.matches()) {
                Optional<ParamSpec> param = find(command, flag.group(2));
                if (param.isEmpty()) {
                    return Optional.empty();
                }
                JsonNode actual = valueOf.apply(param.get());
                boolean set = actual != null && !actual.isNull() && (!actual.isBoolean() || actual.booleanValue());
                return Optional.of(flag.group(1).isEmpty() == set);
            }
            return Optional.empty();
        }

        private static boolean matches(ParamSpec param, JsonNode actual, String expected) {
            if (expected.equals("null")) {
                return actual == null || actual.isNull();
            }
            if (actual == null || actual.isNull()) {
                return false;
            }
            Optional<ConstantSpec> constant = param.constant(expected);
            if (constant.isPresent()) {
                return constant.get().value().equals(actual);
            }
            if (actual.isBoolean()) {
                return expected.equals(Boolean.toString(actual.booleanValue()));
            }
            if (actual.isNumber()) {
                try {
                    return Double.parseDouble(expected) == actual.doubleValue();
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            return expected.equals(actual.asText());
        }

        /** Finds a parameter by MacroScript name or JSON field, with or without the m_ prefix. */
        private static Optional<ParamSpec> find(CommandSpec command, String name) {
            String bare = name.startsWith("m_") ? name.substring(2) : name;
            for (ParamSpec param : command.params()) {
                if (name.equals(param.jsonField()) || name.equals(param.name()) || bare.equals(param.name())
                        || ("m_" + bare).equals(param.jsonField())) {
                    return Optional.of(param);
                }
            }
            return Optional.empty();
        }
    }

    /**
     * The built-in helpers that are shorter forms of mapped commands: {@code wait},
     * {@code waitFor}, {@code confirm} and {@code raw}. {@code callBlock} is in
     * {@link ActionBlockLinker}; {@code random} and {@code prompt} are in {@link AssignmentCompiler}.
     */
    public static final class HelperCalls {

        /** waitFor argument names and the waitUntilTrigger parameters they set. */
        private static final Map<String, String> WAIT_FOR_ARGUMENTS = Map.of(
                "timeout", "timeoutSeconds",
                "result", "booleanVariableName");

        /** confirm argument names and the ifConfirmedThen parameters they set. */
        private static final Map<String, String> CONFIRM_ARGUMENTS = Map.of(
                "yes", "positiveText",
                "no", "negativeText",
                "timeout", "timeoutSeconds",
                "quitOnBack", "quitOnBackPressed");

        private static final String PAUSE_ACTION = "pause";

        private final Compilation compilation;

        HelperCalls(Compilation compilation) {
            this.compilation = compilation;
        }

        /**
         * {@code raw("ClassName", {fields})}: an item with the given class type and fields,
         * with no checks. It works in all three blocks.
         */
        public Optional<ObjectNode> raw(Expr.Call call) {
            List<Expr.Argument> args = call.arguments();
            if (args.isEmpty() || args.size() > 2 || hasNamedArgument(args)
                    || !(args.get(0).value() instanceof Expr.StringLiteral className) || className.hasInterpolation()
                    || (args.size() == 2 && !(args.get(1).value() instanceof Expr.ObjectLiteral))) {
                compilation.error(call.range(), "raw needs a class type and an object: raw(\"SomeAction\", {\"m_field\": 1}).");
                return Optional.empty();
            }
            ObjectNode item = Items.create(className.plainText().orElseThrow());
            if (args.size() == 2) {
                Optional<JsonNode> fields = JsonValues.convert(compilation, args.get(1).value(), true);
                if (fields.isEmpty()) {
                    return Optional.empty();
                }
                item.setAll((ObjectNode) fields.get());
            }
            return Optional.of(item);
        }

        /**
         * {@code wait(2s)}, {@code wait(1500ms)}, {@code wait(5)} (seconds) or
         * {@code wait(count, MINUTES)} with an int variable.
         */
        Optional<ObjectNode> wait(Expr.Call call) {
            CommandSpec pause = compilation.mapping().command(CommandCategory.ACTION, PAUSE_ACTION).orElseThrow();
            ObjectNode item = Items.create(pause.classType());
            List<Expr.Argument> args = call.arguments();
            if (args.isEmpty() || args.size() > 2 || hasNamedArgument(args)) {
                compilation.error(call.range(), "wait needs a duration, for example wait(2s), or a variable and a unit: "
                        + "wait(count, MINUTES).");
                return Optional.empty();
            }
            Expr amount = args.get(0).value();
            if (args.size() == 1 && amount instanceof Expr.DurationLiteral duration) {
                item.put("m_delayInSeconds", duration.millis() / 1000);
                if (duration.millis() % 1000 != 0) {
                    item.put("m_delayInMilliSeconds", duration.millis() % 1000);
                }
            } else if (args.size() == 1 && amount instanceof Expr.IntLiteral seconds) {
                item.put("m_delayInSeconds", seconds.value());
            } else {
                // wait(count) or wait(count, MINUTES): the time is in a variable.
                Expr unit = args.size() == 2 ? args.get(1).value() : null;
                if (!waitForVariable(pause, item, amount, unit)) {
                    return Optional.empty();
                }
            }
            return Optional.of(item);
        }

        private static boolean hasNamedArgument(List<Expr.Argument> arguments) {
            for (Expr.Argument argument : arguments) {
                if (argument.name() != null) {
                    return true;
                }
            }
            return false;
        }

        private boolean waitForVariable(CommandSpec pause, ObjectNode item, Expr variableExpr, Expr unitExpr) {
            Optional<Reference.Variable> variable = compilation.references().resolveVariable(variableExpr);
            if (variable.isEmpty()) {
                return false;
            }
            ParamSpec unitParam = pause.param("unitForVariables").orElseThrow();
            int unit = 0;
            if (unitExpr != null) {
                Optional<ConstantSpec> constant = unitExpr instanceof Expr.Name name ? unitParam.constant(name.name()) : Optional.empty();
                if (constant.isEmpty()) {
                    compilation.error(unitExpr.range(), "The unit must be one of: "
                            + String.join(", ", unitParam.constantNames()) + ".");
                    return false;
                }
                unit = constant.get().value().asInt();
            }
            item.set("m_variable", variable.get().symbol().toReference());
            if (variable.get().isEntry()) {
                Optional<List<String>> keys = DictionaryKeys.render(compilation, variable.get().keys());
                if (keys.isEmpty()) {
                    return false;
                }
                item.set("varDictionaryKeys", DictionaryKeys.keysObject(keys.get()));
            }
            item.put("unitForVariables", unit);
            return true;
        }

        /** {@code waitFor(trigger(...), timeout: 30s, continueOnTimeout: false, result: ok)}. */
        Optional<ObjectNode> waitFor(Expr.Call call) {
            CommandSpec spec = compilation.mapping().command(CommandCategory.ACTION, "waitUntilTrigger").orElseThrow();
            ObjectNode item = Items.create(spec.classType());
            if (!compilation.commands().writeArguments(spec, rename(call, WAIT_FOR_ARGUMENTS), item)) {
                return Optional.empty();
            }
            if (hasArgument(call, "timeout")) {
                item.put("timeoutEnabled", true);
            }
            return Optional.of(item);
        }

        /**
         * The item that opens an {@code if (confirm(...))} or {@code else if (confirm(...))}
         * branch.
         *
         * @param commandName ifConfirmedThen or elseIfConfirmedThen
         */
        Optional<ObjectNode> confirm(Expr.Call call, String commandName) {
            CommandSpec spec = compilation.mapping().command(CommandCategory.ACTION, commandName).orElseThrow();
            ObjectNode item = Items.create(spec.classType());
            if (!compilation.commands().writeArguments(spec, rename(call, CONFIRM_ARGUMENTS), item)) {
                return Optional.empty();
            }
            if (hasArgument(call, "timeout")) {
                item.put("cancelAfterTimeout", true);
            }
            return Optional.of(item);
        }

        /** A copy of the call with helper argument names changed to the command's names. */
        static Expr.Call rename(Expr.Call call, Map<String, String> renames) {
            List<Expr.Argument> renamed = new ArrayList<>();
            for (Expr.Argument argument : call.arguments()) {
                String name = argument.name() == null ? null : renames.getOrDefault(argument.name(), argument.name());
                renamed.add(new Expr.Argument(name, argument.value(), argument.range()));
            }
            return new Expr.Call(call.name(), List.copyOf(renamed), call.nameRange(), call.range());
        }

        private static boolean hasArgument(Expr.Call call, String name) {
            for (Expr.Argument argument : call.arguments()) {
                if (name.equals(argument.name())) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Finds the closest known name to a misspelled one, for "did you mean" messages. */
    public static final class Suggestions {

        private static final int MAX_DISTANCE = 3;

        private Suggestions() {
        }

        public static Optional<String> closest(String typed, Collection<String> candidates) {
            String best = null;
            int bestDistance = Integer.MAX_VALUE;
            String lowerTyped = typed.toLowerCase(Locale.ROOT);
            for (String candidate : candidates) {
                int distance = distance(lowerTyped, candidate.toLowerCase(Locale.ROOT));
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = candidate;
                }
            }
            int limit = Math.min(MAX_DISTANCE, Math.max(1, typed.length() / 2));
            return bestDistance <= limit ? Optional.of(best) : Optional.empty();
        }

        /** A sentence such as " Did you mean 'setWifi'?" or an empty string. */
        public static String didYouMean(String typed, Collection<String> candidates) {
            Optional<String> closest = closest(typed, candidates);
            if (closest.isEmpty()) {
                return "";
            }
            return " Did you mean '" + closest.get() + "'?";
        }

        /** Levenshtein edit distance. */
        static int distance(String a, String b) {
            int[] previous = new int[b.length() + 1];
            int[] current = new int[b.length() + 1];
            for (int j = 0; j <= b.length(); j++) {
                previous[j] = j;
            }
            for (int i = 1; i <= a.length(); i++) {
                current[0] = i;
                for (int j = 1; j <= b.length(); j++) {
                    int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                    current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                }
                int[] swap = previous;
                previous = current;
                current = swap;
            }
            return previous[b.length()];
        }
    }
}
