package com.blackholecodes.macroscript.mapping;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One trigger, constraint or action from the mapping file.
 *
 * @param name         the MacroScript name, for example {@code setWifi}
 * @param classType    the MacroDroid class type that the compiler writes
 * @param category     trigger, constraint or action
 * @param status       how the command can be used
 * @param description  one line of documentation
 * @param syntax       for syntax-only commands, the syntax that produces them, otherwise null
 * @param aliases      other MacroScript names for the command
 * @param paramAliases other argument names, mapped to the JSON field of the real parameter
 * @param params       the parameters, in mapping file order
 * @param notes        extra documentation
 * @param warning      a warning that the compiler gives when the command is used, or null
 *
 * <p>Also in this file: {@link CommandCategory}, {@link CommandStatus}.
 */
public record CommandSpec(
        String name,
        String classType,
        CommandCategory category,
        CommandStatus status,
        String description,
        String syntax,
        List<String> aliases,
        Map<String, String> paramAliases,
        List<ParamSpec> params,
        List<String> notes,
        String warning) {

    /**
     * Finds a parameter by its MacroScript name or by one of its argument aliases.
     */
    public Optional<ParamSpec> param(String argumentName) {
        for (ParamSpec param : params) {
            if (param.name().equals(argumentName)) {
                return Optional.of(param);
            }
        }
        String aliasedField = paramAliases.get(argumentName);
        return aliasedField == null ? Optional.empty() : paramByJsonField(aliasedField);
    }

    public Optional<ParamSpec> paramByJsonField(String jsonField) {
        for (ParamSpec param : params) {
            if (jsonField.equals(param.jsonField())) {
                return Optional.of(param);
            }
        }
        return Optional.empty();
    }

    /** The parameter that can be given without a name, if the command has one. */
    public Optional<ParamSpec> positionalParam() {
        for (ParamSpec param : params) {
            if (param.positional()) {
                return Optional.of(param);
            }
        }
        return Optional.empty();
    }

    /** The names of all arguments a user can write, including aliases. */
    public List<String> argumentNames() {
        List<String> names = new java.util.ArrayList<>();
        for (ParamSpec param : params) {
            if (param.isWrittenByUser()) {
                names.add(param.name());
            }
        }
        names.addAll(paramAliases.keySet());
        return names;
    }

    /** The three kinds of MacroDroid item. Each one has its own block and its own name space. */
    public enum CommandCategory {
        TRIGGER("trigger", "triggers"),
        CONSTRAINT("constraint", "constraints"),
        ACTION("action", "actions");

        private final String jsonName;
        private final String sectionName;

        CommandCategory(String jsonName, String sectionName) {
            this.jsonName = jsonName;
            this.sectionName = sectionName;
        }

        /** The section of the mapping file that lists the commands of this category. */
        public String sectionName() {
            return sectionName;
        }

        /** The word used for this category in messages, for example "trigger". */
        public String displayName() {
            return jsonName;
        }
    }

    /** How a command can be used from MacroScript code. */
    public enum CommandStatus {
        /** Written as a normal call, for example {@code setWifi(TURN_ON)}. */
        CALLABLE,
        /** Produced only by language syntax (if, while, assignment...). It cannot be called. */
        SYNTAX,
        /** Callable, but MacroDroid no longer supports it well. The compiler gives a warning. */
        DEPRECATED,
        /** Callable. The compiler writes the class type of the command that it is an alias for. */
        ALIAS;

        static CommandStatus fromJson(String value) {
            return valueOf(value.toUpperCase(java.util.Locale.ROOT));
        }

        public boolean isCallable() {
            return this != SYNTAX;
        }
    }
}
