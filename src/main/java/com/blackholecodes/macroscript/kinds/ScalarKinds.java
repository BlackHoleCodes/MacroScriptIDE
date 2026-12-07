package com.blackholecodes.macroscript.kinds;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.compiler.CommandEmitter.Suggestions;
import com.blackholecodes.macroscript.decompiler.Decompilation.ValueContext;
import com.blackholecodes.macroscript.decompiler.SourceWriter.JsonSource;
import com.blackholecodes.macroscript.decompiler.SourceWriter.StringLiterals;
import com.blackholecodes.macroscript.kinds.ParamKinds.ArgumentContext;
import com.blackholecodes.macroscript.kinds.ParamKinds.JsonValues;
import com.blackholecodes.macroscript.kinds.ParamKinds.ParamKindHandler;
import com.blackholecodes.macroscript.mapping.ParamSpec.ConstantSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.DurationUnit;
import com.blackholecodes.macroscript.mapping.ParamSpec.IntRange;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The handlers of the parameter kinds that hold one plain value: bool, int, decimal, string,
 * text, enum, flags, duration, color and the fixed fields. See {@link ParamKinds} for how
 * handlers are used.
 *
 * <p>For example the ENUM handler turns {@code TURN_ON} into the number that the mapping file
 * gives for that constant, and the FLAGS handler turns {@code [MON, WED]} into an array of
 * seven booleans, one per day.
 *
 * <p>Also in this file: {@link BoolKind}, {@link IntKind}, {@link DecimalKind},
 * {@link StringKind}, {@link TextKind}, {@link EnumKind}, {@link FlagsKind}, {@link DurationKind},
 * {@link ColorKind}, {@link ColorListKind}, {@link FixedKind}.
 */
final class ScalarKinds {

    private ScalarKinds() {
    }

    /** {@code true} or {@code false}. */
    static final class BoolKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (argument.value() instanceof Expr.BoolLiteral bool) {
                argument.write(argument.json().booleanNode(bool.value()));
            } else {
                argument.error("needs true or false.");
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isBoolean()) {
                throw context.unrepresentable("expected true or false");
            }
            return Optional.of(Boolean.toString(value.booleanValue()));
        }
    }

    /** A whole number. The mapping can give a permitted range, for example 0-23. */
    static final class IntKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.IntLiteral number)) {
                argument.error("needs a whole number, for example 5.");
                return;
            }
            IntRange range = argument.param().range();
            if (range != null && !range.contains(number.value())) {
                argument.error("must be in the range " + range + ".");
                return;
            }
            argument.write(JsonValues.number(number.value()));
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isIntegralNumber()) {
                throw context.unrepresentable("expected a whole number");
            }
            return Optional.of(value.asText());
        }
    }

    /** A decimal number. An int literal is also accepted. */
    static final class DecimalKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Expr value = argument.value();
            if (value instanceof Expr.DecimalLiteral number) {
                argument.write(argument.json().numberNode(number.value()));
            } else if (value instanceof Expr.IntLiteral number) {
                argument.write(argument.json().numberNode((double) number.value()));
            } else {
                argument.error("needs a number, for example 1.5.");
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isNumber()) {
                throw context.unrepresentable("expected a number");
            }
            return Optional.of(JsonSource.decimal(value.doubleValue()));
        }
    }

    /** A string literal with no magic text. Also used for app display names. */
    static final class StringKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.StringLiteral literal)) {
                argument.error("needs a string, for example \"text\".");
                return;
            }
            if (literal.hasInterpolation()) {
                argument.error("does not support ${...} magic text. Write plain text.");
                return;
            }
            argument.write(argument.json().textNode(literal.plainText().orElseThrow()));
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isTextual()) {
                throw context.unrepresentable("expected text");
            }
            return Optional.of(StringLiterals.quote(value.asText()));
        }
    }

    /**
     * Text that supports magic text: a string literal with {@code ${...}} parts, or a bare
     * variable name, which becomes {@code ${name}}.
     */
    static final class TextKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Optional<String> text = argument.compilation().magicText().textValue(argument.value());
            if (text.isPresent()) {
                argument.write(argument.json().textNode(text.get()));
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isTextual()) {
                throw context.unrepresentable("expected text");
            }
            return Optional.of(context.decompilation().textLiteral(value.asText()));
        }
    }

    /** A constant of the parameter, for example {@code TURN_ON}. A plain int is also accepted. */
    static final class EnumKind implements ParamKindHandler {

        /** Lists at most this many constants in an error message. */
        private static final int MAX_LISTED = 12;

        @Override
        public void compile(ArgumentContext argument) {
            ParamSpec param = argument.param();
            Expr value = argument.value();
            if (value instanceof Expr.Name name) {
                Optional<ConstantSpec> constant = param.constant(name.name());
                if (constant.isPresent()) {
                    argument.write(constant.get().value());
                } else {
                    List<String> names = param.constantNames();
                    argument.error("has no constant " + name.name() + "." + Suggestions.didYouMean(name.name(), names)
                            + " Use one of: " + listed(names) + ".");
                }
            } else if (value instanceof Expr.IntLiteral number) {
                argument.write(JsonValues.number(number.value())); // the raw value of a constant
            } else {
                argument.error("needs one of: " + listed(param.constantNames()) + ".");
            }
        }

        static String listed(List<String> names) {
            if (names.size() <= MAX_LISTED) {
                return String.join(", ", names);
            }
            return String.join(", ", names.subList(0, MAX_LISTED)) + " ... (" + names.size() + " in all)";
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            Optional<ConstantSpec> constant = context.param().constantWithValue(value);
            if (constant.isPresent()) {
                return Optional.of(constant.get().name());
            }
            if (value.isIntegralNumber()) {
                return Optional.of(value.asText());
            }
            throw context.unrepresentable("the value " + value + " has no constant");
        }
    }

    /**
     * A set of constants, written as a list ({@code [MON, FRI]}), a day group
     * ({@code WEEKDAYS}) or one constant. Days of the month can be ints: {@code [1, 15]}.
     * The compiler writes a bool array where the constant's value is the index.
     */
    static final class FlagsKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            ParamSpec param = argument.param();
            boolean[] flags = new boolean[length(param)];
            boolean ok = true;
            for (Expr element : elements(argument)) {
                Optional<ConstantSpec> constant = constantFor(argument, element);
                if (constant.isPresent()) {
                    flags[constant.get().value().asInt()] = true;
                } else {
                    ok = false;
                }
            }
            if (ok) {
                ArrayNode array = argument.json().arrayNode();
                for (boolean flag : flags) {
                    array.add(flag);
                }
                argument.write(array);
            }
        }

        /** The array length: from the mapping, or one more than the largest constant value. */
        static int length(ParamSpec param) {
            if (param.length() > 0) {
                return param.length();
            }
            // One flag per constant: the highest constant value + 1.
            int highest = -1;
            for (ConstantSpec constant : param.constants()) {
                highest = Math.max(highest, constant.value().asInt());
            }
            return highest + 1;
        }

        /** The constants the value names, with day groups expanded. */
        private static List<Expr> elements(ArgumentContext argument) {
            Expr value = argument.value();
            List<Expr> listed = value instanceof Expr.ListLiteral list ? list.elements() : List.of(value);
            List<Expr> expanded = new ArrayList<>();
            for (Expr element : listed) {
                Optional<List<String>> group = Optional.empty();
                if (element instanceof Expr.Name name) {
                    group = argument.compilation().mapping().dayGroup(name.name()); // WEEKDAYS, ...
                }
                if (group.isPresent()) {
                    for (String day : group.get()) {
                        expanded.add(new Expr.Name(day, element.range()));
                    }
                } else {
                    expanded.add(element);
                }
            }
            return expanded;
        }

        private static Optional<ConstantSpec> constantFor(ArgumentContext argument, Expr element) {
            ParamSpec param = argument.param();
            Optional<ConstantSpec> constant = Optional.empty();
            if (element instanceof Expr.Name name) {
                constant = param.constant(name.name());
            } else if (element instanceof Expr.IntLiteral number) {
                // Constants for numbers are named with an underscore, for example _15.
                constant = param.constant("_" + number.value());
            }
            if (constant.isEmpty()) {
                String groups = param.constant("MON").isPresent() ? " or a day group (WEEKDAYS, WEEKENDS, EVERY_DAY)" : "";
                argument.error(element, "needs a list of: " + EnumKind.listed(param.constantNames()) + groups + ".");
            }
            return constant;
        }

        /** The constant whose value is {@code value}, or null. */
        static ConstantSpec constantWithValue(ParamSpec param, int value) {
            for (ConstantSpec constant : param.constants()) {
                if (constant.value().asInt() == value) {
                    return constant;
                }
            }
            return null;
        }

        /** Day groups to try, the largest first. */
        private static final List<String> DAY_GROUPS = List.of("EVERY_DAY", "WEEKDAYS", "WEEKENDS");

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of flags");
            }
            ParamSpec param = context.param();
            List<String> names = new ArrayList<>();
            for (int i = 0; i < value.size(); i++) {
                if (!value.get(i).asBoolean()) {
                    continue;
                }
                ConstantSpec constant = constantWithValue(param, i);
                if (constant == null) {
                    throw context.unrepresentable("flag " + i + " has no constant");
                }
                // Constants for numbers are named with an underscore; write the number itself.
                names.add(constant.name().matches("_\\d+") ? constant.name().substring(1) : constant.name());
            }
            Set<String> chosen = new HashSet<>(names);
            Map<String, List<String>> groups = context.decompilation().mapping().dayGroups();
            if (param.constant("MON").isPresent()) {
                for (String group : DAY_GROUPS) {
                    List<String> days = groups.get(group);
                    if (days != null && chosen.equals(new HashSet<>(days))) {
                        return Optional.of(group);
                    }
                }
            }
            return Optional.of("[" + String.join(", ", names) + "]");
        }
    }

    /**
     * A duration literal such as {@code 30s} or {@code 1m30s}, converted to the unit of the
     * parameter. A plain int is taken to be in the unit of the parameter.
     */
    static final class DurationKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            DurationUnit unit = unitOf(argument);
            Expr value = argument.value();
            if (value instanceof Expr.DurationLiteral duration) {
                if (duration.millis() % unit.millis() != 0) {
                    argument.error("is stored in whole " + unitName(unit) + ", so this duration cannot be written exactly.");
                } else {
                    argument.write(JsonValues.number(duration.millis() / unit.millis()));
                }
            } else if (value instanceof Expr.IntLiteral number) {
                argument.write(JsonValues.number(number.value())); // already in the parameter's unit
            } else {
                argument.error("needs a duration, for example 30s, 5m or 1h30m.");
            }
        }

        static DurationUnit unitOf(ArgumentContext argument) {
            DurationUnit unit = argument.param().unit();
            return unit != null ? unit : DurationUnit.SECONDS;
        }

        private static String unitName(DurationUnit unit) {
            return unit.name().toLowerCase(java.util.Locale.ROOT);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isIntegralNumber()) {
                throw context.unrepresentable("expected a whole number");
            }
            DurationUnit unit = context.param().unit() != null ? context.param().unit() : DurationUnit.SECONDS;
            long amount = value.asLong();
            if (amount < 0) {
                return Optional.of(Long.toString(amount));
            }
            return Optional.of(amount + unit.suffix());
        }
    }

    /** A color literal ({@code #FF0000} or {@code #AARRGGBB}) or an int. Written as a signed ARGB int. */
    static final class ColorKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            Expr value = argument.value();
            if (value instanceof Expr.ColorLiteral color) {
                argument.write(argument.json().numberNode(color.argb()));
            } else if (value instanceof Expr.IntLiteral number) {
                argument.write(JsonValues.number(number.value()));
            } else {
                argument.error("needs a color, for example #FF2196F3.");
            }
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isIntegralNumber()) {
                throw context.unrepresentable("expected a color int");
            }
            return Optional.of(colorLiteral(value.asLong()));
        }

        /** {@code #AARRGGBB} for a signed ARGB int. */
        static String colorLiteral(long argb) {
            return String.format("#%08X", argb & 0xFFFFFFFFL);
        }
    }

    /** A list of color literals. */
    static final class ColorListKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            if (!(argument.value() instanceof Expr.ListLiteral list)) {
                argument.error("needs a list of colors, for example [#FF0000, #0000FF].");
                return;
            }
            ArrayNode array = argument.json().arrayNode();
            for (Expr element : list.elements()) {
                if (element instanceof Expr.ColorLiteral color) {
                    array.add(color.argb());
                } else {
                    argument.error(element, "needs a color here, for example #FF0000.");
                    return;
                }
            }
            argument.write(array);
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            JsonNode value = context.value();
            if (!value.isArray()) {
                throw context.unrepresentable("expected a list of colors");
            }
            List<String> colors = new ArrayList<>();
            for (JsonNode color : value) {
                if (!color.isIntegralNumber()) {
                    throw context.unrepresentable("expected a color int");
                }
                colors.add(ColorKind.colorLiteral(color.asLong()));
            }
            return Optional.of("[" + String.join(", ", colors) + "]");
        }
    }

    /** A field that always has the same value. The compiler writes it; the user must not. */
    static final class FixedKind implements ParamKindHandler {

        @Override
        public void compile(ArgumentContext argument) {
            argument.error("is set by the compiler. Leave it out.");
        }

        @Override
        public Optional<String> decompile(ValueContext context) {
            return Optional.empty();
        }
    }
}
