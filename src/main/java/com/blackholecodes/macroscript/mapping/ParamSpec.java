package com.blackholecodes.macroscript.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One parameter of a command, as described by the mapping file.
 *
 * @param name           the MacroScript argument name
 * @param jsonField      the field name in the output item
 * @param jsonPath       a dotted path when the field is nested (for example
 *                       {@code requestConfig.urlToOpen}), otherwise null
 * @param schemaType     the MacroDroid schema type, for example {@code dictkeys}
 * @param kind           what the argument accepts in MacroScript code
 * @param required       true when the argument must be given
 * @param defaultValue   the value MacroDroid uses when the field is absent, or null
 * @param constants      the named values of an enum or flags parameter
 * @param positional     true when the argument can be given without its name
 * @param interpolation  true when the value supports magic text
 * @param requiredWhen   a condition on other parameters that makes this one required, or null
 * @param usedWhen       a condition on other parameters under which this one is used, or null
 * @param emit           the JSON form of a variable argument, or null
 * @param filledBy       the parameter whose value also fills this one, or null
 * @param dictPathField  the companion field that holds the dictionary path of a variable, or null
 * @param companion      the companion field that holds the display name of an app, or null
 * @param unit           the unit of a duration parameter, or null
 * @param range          the permitted range of an int parameter, or null
 * @param length         the length of a flags array, or 0 when not given
 * @param description    the documentation text
 *
 * <p>Also in this file: {@link ParamKind}, {@link VariableEmit}, {@link DurationUnit},
 * {@link ConstantSpec}, {@link IntRange}.
 */
public record ParamSpec(
        String name,
        String jsonField,
        String jsonPath,
        String schemaType,
        ParamKind kind,
        boolean required,
        JsonNode defaultValue,
        List<ConstantSpec> constants,
        boolean positional,
        boolean interpolation,
        String requiredWhen,
        String usedWhen,
        VariableEmit emit,
        String filledBy,
        String dictPathField,
        String companion,
        DurationUnit unit,
        IntRange range,
        int length,
        String description) {

    /** The dotted path of the output field. It is the JSON field when no path is given. */
    public String outputPath() {
        return jsonPath != null ? jsonPath : jsonField;
    }

    /** True when the parameter has an output field of its own. */
    public boolean hasOutputField() {
        return jsonField != null;
    }

    /** True when the compiler fills this parameter from another argument. */
    public boolean isFilledByCompiler() {
        return filledBy != null || kind == ParamKind.DICT_PATH || kind == ParamKind.FIXED;
    }

    /** True when the dictionary path field takes the {@code {"keys": [...]}} object form. */
    public boolean usesKeysObject() {
        return "dictkeys".equals(schemaType);
    }

    /** The names of the constants, for example ["TURN_ON", "TURN_OFF", "TOGGLE"]. */
    public List<String> constantNames() {
        List<String> names = new ArrayList<>();
        for (ConstantSpec constant : constants) {
            names.add(constant.name());
        }
        return names;
    }

    public Optional<ConstantSpec> constant(String constantName) {
        for (ConstantSpec constant : constants) {
            if (constant.name().equals(constantName)) {
                return Optional.of(constant);
            }
        }
        return Optional.empty();
    }

    public Optional<ConstantSpec> constantWithValue(JsonNode value) {
        for (ConstantSpec constant : constants) {
            if (constant.value().equals(value)) {
                return Optional.of(constant);
            }
        }
        return Optional.empty();
    }

    /**
     * The default value as JSON, or null when there is none. An enum default that the
     * mapping gives as a constant name becomes the constant's value.
     */
    public JsonNode defaultJson() {
        if (defaultValue != null && defaultValue.isTextual()) {
            Optional<ConstantSpec> constant = constant(defaultValue.asText());
            if (constant.isPresent()) {
                return constant.get().value();
            }
        }
        return defaultValue;
    }

    /** True when the value is the default, so it can be left out. Numbers compare by value: 1 equals 1.0. */
    public boolean isDefault(JsonNode value) {
        JsonNode defaultJson = defaultJson();
        if (value == null || defaultJson == null) {
            return false;
        }
        if (value.isNumber() && defaultJson.isNumber()) {
            return value.doubleValue() == defaultJson.doubleValue();
        }
        return value.equals(defaultJson);
    }

    /** True when the parameter appears in the documented signature. */
    public boolean isWrittenByUser() {
        return !isFilledByCompiler() && kind != ParamKind.APP_NAME;
    }

    /**
     * What a parameter accepts in MacroScript code. Each kind has one handler in the
     * {@code kinds} package that converts between MacroScript values and JSON.
     */
    public enum ParamKind {
        BOOL,
        INT,
        DECIMAL,
        STRING,
        TEXT,
        ENUM,
        FLAGS,
        DURATION,
        COLOR,
        COLOR_LIST,
        VARIABLE,
        VARIABLE_LIST,
        DICT_PATH,
        APP,
        APP_LIST,
        APP_NAME,
        CONTACT,
        CONTACT_LIST,
        LIST,
        OBJECT,
        OBJECT_LIST,
        RAW_OBJECT,
        HTTP_PARAMS,
        BLOCK_REF,
        BLOCK_REF_LIST,
        TRIGGER_LIST,
        CONDITION,
        STREAM_MAP,
        FIXED;

        /** Converts a mapping file name such as {@code "colorList"} to {@link #COLOR_LIST}. */
        static ParamKind fromJson(String value) {
            String upperSnake = value.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
            return valueOf(upperSnake);
        }
    }

    /** The JSON form that a variable argument takes in the output. */
    public enum VariableEmit {
        /** The plain variable name as a string. */
        VARIABLE_NAME,
        /** A MacroDroidVariable object: {@code {m_name, m_type, isLocalVar}}. */
        VARIABLE_OBJECT,
        /** A VariableWithDictionaryKeys object: {@code {variableName, dictionaryKeys}}. */
        VARIABLE_WITH_KEYS;

        static VariableEmit fromJson(String value) {
            return switch (value) {
                case "variableName" -> VARIABLE_NAME;
                case "variableObject" -> VARIABLE_OBJECT;
                case "variableWithKeys" -> VARIABLE_WITH_KEYS;
                default -> throw new IllegalArgumentException("Unknown emit form: " + value);
            };
        }
    }

    /** The unit that a duration parameter stores its value in. */
    public enum DurationUnit {
        MILLISECONDS("ms", 1L),
        SECONDS("s", 1_000L),
        MINUTES("m", 60_000L),
        HOURS("h", 3_600_000L);

        private final String suffix;
        private final long millis;

        DurationUnit(String suffix, long millis) {
            this.suffix = suffix;
            this.millis = millis;
        }

        /** The MacroScript suffix for this unit, for example "s" in {@code 30s}. */
        public String suffix() {
            return suffix;
        }

        /** The number of milliseconds in one of this unit. */
        public long millis() {
            return millis;
        }

        static DurationUnit fromJson(String value) {
            return switch (value) {
                case "ms" -> MILLISECONDS;
                case "s" -> SECONDS;
                case "min", "m" -> MINUTES;
                case "h" -> HOURS;
                default -> throw new IllegalArgumentException("Unknown duration unit: " + value);
            };
        }
    }

    /**
     * One named constant of an enum or flags parameter.
     *
     * @param name  the MacroScript name, for example {@code TURN_ON}
     * @param value the JSON value the compiler writes (an int for most enums, a string for some)
     * @param label the text MacroDroid shows for this value
     */
    public record ConstantSpec(String name, JsonNode value, String label) {
    }

    /** The permitted range of an int parameter, for example 0-23 for an hour. */
    public record IntRange(long min, long max) {

        private static final Pattern RANGE = Pattern.compile("(-?\\d+)\\s*-\\s*(-?\\d+)");

        public boolean contains(long value) {
            return value >= min && value <= max;
        }

        /** Reads a range such as {@code "0-23"}. Text in another form gives an empty result. */
        static Optional<IntRange> parse(String text) {
            Matcher matcher = RANGE.matcher(text.trim());
            if (!matcher.matches()) {
                return Optional.empty();
            }
            return Optional.of(new IntRange(Long.parseLong(matcher.group(1)), Long.parseLong(matcher.group(2))));
        }

        @Override
        public String toString() {
            return min + "-" + max;
        }
    }
}
