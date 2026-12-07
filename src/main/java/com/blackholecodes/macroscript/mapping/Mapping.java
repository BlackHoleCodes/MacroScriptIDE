package com.blackholecodes.macroscript.mapping;

import com.blackholecodes.macroscript.Log;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandStatus;
import com.blackholecodes.macroscript.mapping.ParamSpec.ConstantSpec;
import com.blackholecodes.macroscript.mapping.ParamSpec.DurationUnit;
import com.blackholecodes.macroscript.mapping.ParamSpec.IntRange;
import com.blackholecodes.macroscript.mapping.ParamSpec.ParamKind;
import com.blackholecodes.macroscript.mapping.ParamSpec.VariableEmit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The command table: every trigger, constraint and action that MacroScript can use, read from
 * {@code macroscript-mapping.json}. The compiler, the decompiler and the editor's completion all
 * look commands up here, so adding a command to the JSON file is enough to support it.
 *
 * <p>For example {@code mapping.command(CommandCategory.ACTION, "setWifi")} gives the
 * {@link CommandSpec} of the setWifi action (inside an {@code Optional}, which is empty for an
 * unknown name): its MacroDroid class type ({@code SetWifiAction})
 * and its parameters.
 *
 * <p>Use {@link MappingLoader#loadDefault()} to get the copy that ships with the program.
 *
 * <p>Also in this file: {@link SystemValue}, {@link MappingLoader}.
 */
public final class Mapping {

    private final String macroScriptVersion;
    private final String macroDroidVersion;
    private final Map<CommandCategory, Map<String, CommandSpec>> commandsByName = new EnumMap<>(CommandCategory.class);
    private final Map<CommandCategory, Map<String, CommandSpec>> commandsByClassType = new EnumMap<>(CommandCategory.class);
    private final Map<CommandCategory, List<CommandSpec>> commandLists = new EnumMap<>(CommandCategory.class);
    private final Map<String, SystemValue> systemValuesByName = new LinkedHashMap<>();
    private final Map<String, SystemValue> systemValuesByMagicText = new LinkedHashMap<>();
    private final Map<String, List<String>> dayGroups;
    private final List<String> reservedWords;

    Mapping(String macroScriptVersion,
            String macroDroidVersion,
            Map<CommandCategory, List<CommandSpec>> commands,
            List<SystemValue> systemValues,
            Map<String, List<String>> dayGroups,
            List<String> reservedWords) {
        this.macroScriptVersion = macroScriptVersion;
        this.macroDroidVersion = macroDroidVersion;
        this.dayGroups = Map.copyOf(dayGroups);
        this.reservedWords = List.copyOf(reservedWords);
        for (CommandCategory category : CommandCategory.values()) {
            List<CommandSpec> list = List.copyOf(commands.getOrDefault(category, List.of()));
            Map<String, CommandSpec> byName = new LinkedHashMap<>();
            Map<String, CommandSpec> byClassType = new LinkedHashMap<>();
            for (CommandSpec command : list) {
                byName.put(command.name(), command);
                for (String alias : command.aliases()) {
                    byName.putIfAbsent(alias, command);
                }
                // When two commands share a class type (an alias command), the callable one wins.
                CommandSpec existing = byClassType.get(command.classType());
                if (existing == null || existing.status() == CommandStatus.ALIAS) {
                    byClassType.put(command.classType(), command);
                }
            }
            commandLists.put(category, list);
            commandsByName.put(category, byName);
            commandsByClassType.put(category, byClassType);
        }
        for (SystemValue value : systemValues) {
            systemValuesByName.put(value.name(), value);
            systemValuesByMagicText.putIfAbsent(value.magicText(), value);
        }
    }

    /** Finds a command by its MacroScript name or one of its aliases. */
    public Optional<CommandSpec> command(CommandCategory category, String name) {
        return Optional.ofNullable(commandsByName.get(category).get(name));
    }

    /** Finds the command that writes the given MacroDroid class type. */
    public Optional<CommandSpec> commandByClassType(CommandCategory category, String classType) {
        return Optional.ofNullable(commandsByClassType.get(category).get(classType));
    }

    /** Finds a command by class type in any category. */
    public Optional<CommandSpec> commandByClassType(String classType) {
        for (CommandCategory category : CommandCategory.values()) {
            Optional<CommandSpec> found = commandByClassType(category, classType);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    public List<CommandSpec> commands(CommandCategory category) {
        return commandLists.get(category);
    }

    /** All names (including aliases) that call a command of the category. */
    public Collection<String> commandNames(CommandCategory category) {
        return commandsByName.get(category).keySet();
    }

    public Optional<SystemValue> systemValue(String name) {
        return Optional.ofNullable(systemValuesByName.get(name));
    }

    /** Finds a system value by its magic text, for example {@code {battery}}. */
    public Optional<SystemValue> systemValueByMagicText(String magicText) {
        return Optional.ofNullable(systemValuesByMagicText.get(magicText));
    }

    public Collection<SystemValue> systemValues() {
        return systemValuesByName.values();
    }

    /** The days in a day group such as WEEKDAYS, or empty when the name is not a group. */
    public Optional<List<String>> dayGroup(String name) {
        return Optional.ofNullable(dayGroups.get(name));
    }

    public Map<String, List<String>> dayGroups() {
        return dayGroups;
    }

    public List<String> reservedWords() {
        return reservedWords;
    }

    public String macroScriptVersion() {
        return macroScriptVersion;
    }

    public String macroDroidVersion() {
        return macroDroidVersion;
    }

    /**
     * A MacroDroid system value, written {@code sys.name} in MacroScript.
     *
     * @param name      the MacroScript name after {@code sys.}
     * @param magicText the MacroDroid magic text, for example {@code {battery}}
     * @param source    the group or trigger that provides the value
     */
    public record SystemValue(String name, String magicText, String source) {
    }

    /**
     * Reads {@code macroscript-mapping.json} into a {@link Mapping}.
     *
     * <p>The file is read field by field, not with data binding, so each field the program
     * depends on is visible in this one class.
     */
    public static final class MappingLoader {

        /** The class path location of the mapping file that ships with the program. */
        public static final String DEFAULT_RESOURCE = "/com/blackholecodes/macroscript/macroscript-mapping.json";

        private static volatile Mapping defaultMapping;

        private MappingLoader() {
        }

        /** Loads the bundled mapping file once and returns the shared copy. */
        public static Mapping loadDefault() {
            Mapping mapping = defaultMapping;
            if (mapping == null) {
                synchronized (MappingLoader.class) {
                    mapping = defaultMapping;
                    if (mapping == null) {
                        try (Log.Step step = Log.step("Loading the command mapping");
                             InputStream in = MappingLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                            if (in == null) {
                                throw new IllegalStateException("Mapping file not found on class path: " + DEFAULT_RESOURCE);
                            }
                            mapping = load(in);
                        } catch (IOException e) {
                            throw new UncheckedIOException("Could not read the mapping file", e);
                        }
                        defaultMapping = mapping;
                    }
                }
            }
            return mapping;
        }

        public static Mapping load(InputStream in) throws IOException {
            JsonNode root = new ObjectMapper().readTree(in);

            Map<CommandCategory, List<CommandSpec>> commands = new EnumMap<>(CommandCategory.class);
            for (CommandCategory category : CommandCategory.values()) {
                List<CommandSpec> list = new ArrayList<>();
                for (JsonNode node : root.path(category.sectionName())) {
                    list.add(readCommand(node, category));
                }
                commands.put(category, list);
            }

            List<SystemValue> systemValues = new ArrayList<>();
            for (JsonNode node : root.path("systemValues")) {
                systemValues.add(new SystemValue(node.path("name").asText(),
                        node.path("macroDroid").asText(), node.path("source").asText()));
            }

            Map<String, List<String>> dayGroups = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> entry : root.path("dayGroups").properties()) {
                if (entry.getValue().isArray()) {
                    dayGroups.put(entry.getKey(), strings(entry.getValue()));
                }
            }

            return new Mapping(
                    root.path("macroScriptVersion").asText(),
                    root.path("macroDroidVersion").asText(),
                    commands,
                    systemValues,
                    dayGroups,
                    strings(root.path("reservedWords")));
        }

        private static CommandSpec readCommand(JsonNode node, CommandCategory category) {
            CommandStatus status = CommandStatus.fromJson(node.path("status").asText("callable"));
            String classType = node.path("classType").asText();
            if (status == CommandStatus.ALIAS && node.hasNonNull("aliasFor")) {
                classType = node.path("aliasFor").asText();
            }

            List<ParamSpec> params = new ArrayList<>();
            for (JsonNode paramNode : node.path("params")) {
                params.add(readParam(paramNode));
            }

            Map<String, String> paramAliases = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> alias : node.path("paramAliases").properties()) {
                paramAliases.put(alias.getKey(), alias.getValue().asText());
            }

            return new CommandSpec(
                    node.path("name").asText(),
                    classType,
                    category,
                    status,
                    node.path("description").asText(""),
                    textOrNull(node, "syntax"),
                    strings(node.path("aliases")),
                    paramAliases,
                    List.copyOf(params),
                    strings(node.path("notes")),
                    textOrNull(node, "warning"));
        }

        private static ParamSpec readParam(JsonNode node) {
            List<ConstantSpec> constants = new ArrayList<>();
            for (JsonNode constant : node.path("constants")) {
                constants.add(new ConstantSpec(constant.path("name").asText(), constant.path("value"),
                        constant.path("label").asText("")));
            }
            String unit = textOrNull(node, "unit");
            String emit = textOrNull(node, "emit");
            String range = textOrNull(node, "range");
            return new ParamSpec(
                    node.path("name").asText(),
                    textOrNull(node, "jsonField"),
                    textOrNull(node, "jsonPath"),
                    node.path("schemaType").asText(""),
                    ParamKind.fromJson(node.path("kind").asText()),
                    node.path("required").asBoolean(false),
                    node.has("default") ? node.get("default") : null,
                    List.copyOf(constants),
                    node.path("positional").asBoolean(false),
                    node.path("interpolation").asBoolean(false),
                    textOrNull(node, "requiredWhen"),
                    textOrNull(node, "usedWhen"),
                    emit == null ? null : VariableEmit.fromJson(emit),
                    textOrNull(node, "filledBy"),
                    textOrNull(node, "dictPathField"),
                    textOrNull(node, "companion"),
                    unit == null ? null : DurationUnit.fromJson(unit),
                    range == null ? null : IntRange.parse(range).orElse(null),
                    node.path("length").asInt(0),
                    node.path("description").asText(""));
        }

        private static String textOrNull(JsonNode node, String field) {
            JsonNode value = node.get(field);
            return value == null || value.isNull() ? null : value.asText();
        }

        private static List<String> strings(JsonNode array) {
            List<String> list = new ArrayList<>();
            for (JsonNode item : array) {
                list.add(item.asText());
            }
            return List.copyOf(list);
        }
    }
}
