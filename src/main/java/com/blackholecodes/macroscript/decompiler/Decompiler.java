package com.blackholecodes.macroscript.decompiler;

import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.Items.JsonText;
import com.blackholecodes.macroscript.decompiler.Decompilation.UnrepresentableException;
import com.blackholecodes.macroscript.decompiler.SourceWriter.DictionaryLiterals;
import com.blackholecodes.macroscript.decompiler.SourceWriter.JsonSource;
import com.blackholecodes.macroscript.decompiler.SourceWriter.MetaLines;
import com.blackholecodes.macroscript.decompiler.SourceWriter.StringLiterals;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.Mapping.MappingLoader;
import com.blackholecodes.macroscript.mapping.Mapping;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The decompiler's front door: turns a MacroDroid export (JSON) back into MacroScript. Each
 * exported action block becomes a file of its own. This is the compiler run backwards.
 *
 * <p>Where it fits: JSON → <b>decompiler</b> → .ms text.
 *
 * <p>For example the item {@code {"m_classType": "SetWifiAction", "m_state": 1}} in the action
 * list is written as the line {@code setWifi(TURN_OFF);}. Items that MacroScript cannot write
 * with normal syntax become {@code raw("ClassType", {...})} calls, so compiling the result
 * always gives the same macro back.
 *
 * <p>Also in this file: {@link DecompileResult}, {@link DecompiledFile}, {@link MacroDecompiler}.
 */
public final class Decompiler {

    private final Mapping mapping;

    public Decompiler() {
        this(MappingLoader.loadDefault());
    }

    public Decompiler(Mapping mapping) {
        this.mapping = mapping;
    }

    /** Decompiles the text of a {@code .macro} or {@code .json} export file. */
    public DecompileResult decompile(String json) throws JsonProcessingException {
        return decompile(JsonText.parse(json));
    }

    /**
     * Decompiles an export. The root can be the export wrapper ({@code {"macro": ...}}) or
     * a macro object.
     *
     * @throws IllegalArgumentException when the JSON is not a MacroDroid macro
     */
    public DecompileResult decompile(JsonNode root) {
        JsonNode macro = root.has("macro") ? root.get("macro") : root;
        if (!macro.isObject() || !macro.has("m_actionList")) {
            throw new IllegalArgumentException("This JSON is not a MacroDroid macro: it has no m_actionList.");
        }
        List<String> warnings = new ArrayList<>();
        List<DecompiledFile> files = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        files.add(decompileOne(macro, warnings, usedNames));
        for (JsonNode block : macro.path("exportedActionBlocks")) {
            files.add(decompileOne(block, warnings, usedNames));
        }
        return new DecompileResult(List.copyOf(files), List.copyOf(warnings));
    }

    private DecompiledFile decompileOne(JsonNode macro, List<String> warnings, Set<String> usedNames) {
        String source = new MacroDecompiler(mapping, warnings).decompile(macro);
        return new DecompiledFile(fileName(macro.path("m_name").asText(""), usedNames), source);
    }

    /** A file name made from a macro name: unusual characters become underscores. */
    static String fileName(String macroName, Set<String> usedNames) {
        String base = macroName.replaceAll("[^A-Za-z0-9 _-]", "_").strip();
        if (base.isEmpty()) {
            base = "macro";
        }
        String name = base;
        for (int i = 2; !usedNames.add(name.toLowerCase(java.util.Locale.ROOT)); i++) {
            name = base + " " + i;
        }
        return name + ".ms";
    }

    /**
     * The result of decompiling one MacroDroid export.
     *
     * @param files    the macro first, then one file for each exported action block
     * @param warnings things the user should check, such as actions written as raw(...)
     */
    public record DecompileResult(List<DecompiledFile> files, List<String> warnings) {

        /** The file of the macro itself. */
        public DecompiledFile main() {
            return files.get(0);
        }
    }

    /**
     * One MacroScript file made by the decompiler.
     *
     * @param fileName a file name made from the macro or action block name, ending in .ms
     * @param source   the MacroScript code
     */
    public record DecompiledFile(String fileName, String source) {
    }

    /** Writes one macro object (or action block) as a MacroScript file. */
    static final class MacroDecompiler {

        private static final String DEFAULT_CATEGORY = "Uncategorized";

        private final Decompilation decompilation;
        private final Mapping mapping;

        MacroDecompiler(Mapping mapping, List<String> warnings) {
            this.mapping = mapping;
            this.decompilation = new Decompilation(mapping, warnings);
        }

        String decompile(JsonNode macro) {
            List<String> declarations = localDeclarations(macro.path("localVariables"));
            assignLabels(macro);

            // The blocks are written first, because they find the global variables that the
            // variables block must declare.
            SourceWriter triggers = triggersBlock(macro.path("m_triggerList"));
            SourceWriter constraints = constraintsBlock(macro.path("m_constraintList"), macro.path("m_isOrCondition").asBoolean());
            SourceWriter actions = new SourceWriter();
            new ActionDecompiler(decompilation).write(macro.path("m_actionList"), actions);
            for (Map.Entry<String, VarType> global : decompilation.variables().globals().entrySet()) {
                String name = global.getKey();
                String declaration = "global " + global.getValue().keyword() + " " + name + ";";
                if (decompilation.variables().isTypeGuessed(name)) {
                    declaration += " // check the type: the export does not say it";
                }
                declarations.add(declaration);
            }

            SourceWriter out = new SourceWriter();
            writeAnnotations(macro, out);
            writeBlock(out, "variables", declarations);
            boolean actionBlock = macro.path("isActionBlock").asBoolean();
            if (!actionBlock) {
                out.blankLine().open("triggers {").append(triggers).close("}");
            }
            if (!constraints.isEmpty()) {
                out.blankLine().open("constraints {").append(constraints).close("}");
            }
            out.blankLine().open("actions {").append(actions).close("}");
            return out.toString();
        }

        // ----- annotations -------------------------------------------------------------------

        private void writeAnnotations(JsonNode macro, SourceWriter out) {
            if (macro.path("isActionBlock").asBoolean()) {
                out.line("@actionBlock");
            }
            out.line("@name(" + StringLiterals.quote(macro.path("m_name").asText("Untitled")) + ")");
            out.line("@description(" + StringLiterals.quote(macro.path("m_description").asText("")) + ")");
            String category = macro.path("m_category").asText(DEFAULT_CATEGORY);
            if (!category.isEmpty() && !category.equals(DEFAULT_CATEGORY)) {
                out.line("@category(" + StringLiterals.quote(category) + ")");
            }
            if (!macro.path("m_enabled").asBoolean(true)) {
                out.line("@enabled(false)");
            }
            if (macro.path("isFavourite").asBoolean()) {
                out.line("@favourite");
            }
            if (macro.path("m_headingColor").isIntegralNumber() && macro.path("m_headingColor").asLong() != 0) {
                out.line("@headingColor(" + String.format("#%08X", macro.path("m_headingColor").asLong() & 0xFFFFFFFFL) + ")");
            }
            if (macro.path("m_excludeLog").asBoolean()) {
                out.line("@noLog");
            }
            if (macro.path("loggingLevel").asInt(0) == 1) {
                out.line("@logLevel(TRIGGERS_ONLY)");
            }
        }

        // ----- variables ---------------------------------------------------------------------

        private List<String> localDeclarations(JsonNode localVariables) {
            List<String> declarations = new ArrayList<>();
            for (JsonNode variable : localVariables) {
                String name = variable.path("m_name").asText();
                VarType type = VarType.fromTypeCode(variable.path("m_type").asInt(2)).orElse(VarType.STRING);
                decompilation.variables().addLocal(name, type);
                StringBuilder declaration = new StringBuilder();
                if (variable.path("isSecure").asBoolean()) {
                    declaration.append("secure ");
                }
                if (variable.path("supportsInput").asBoolean()) {
                    declaration.append("in ");
                }
                if (variable.path("supportsOutput").asBoolean()) {
                    declaration.append("out ");
                }
                declaration.append(type.keyword()).append(' ').append(name);
                String initial;
                try {
                    initial = initialValue(variable, type);
                } catch (UnrepresentableException e) {
                    decompilation.warn("The initial value of '" + name + "' was left out: " + e.getMessage());
                    initial = null;
                }
                if (initial != null) {
                    declaration.append(" = ").append(initial);
                }
                declarations.add(declaration.append(';').toString());
            }
            return declarations;
        }

        /** The initial value, or null when it is the default for the type. */
        private static String initialValue(JsonNode variable, VarType type) {
            // A default value (false, 0, "", empty) is left out of the declaration.
            if (type == VarType.BOOL && variable.path("m_booleanValue").asBoolean()) {
                return "true";
            }
            if (type == VarType.INT && variable.path("m_intValue").asLong(0) != 0) {
                return Long.toString(variable.path("m_intValue").asLong());
            }
            if (type == VarType.DECIMAL && variable.path("m_decimalValue").asDouble(0) != 0) {
                return JsonSource.decimal(variable.path("m_decimalValue").asDouble());
            }
            if (type == VarType.STRING && !variable.path("m_stringValue").asText("").isEmpty()) {
                return StringLiterals.quote(variable.path("m_stringValue").asText());
            }
            if (type.isCollection()) {
                JsonNode entries = variable.path("dictionary").path("entries");
                if (entries.isArray() && !entries.isEmpty()) {
                    return DictionaryLiterals.literal(variable.path("dictionary"));
                }
            }
            return null;
        }

        // ----- triggers and constraints ------------------------------------------------------

        /**
         * Finds the triggers that {@code triggeredBy(...)} refers to and gives each a label,
         * taken from the trigger name in the constraint when that is a usable name.
         */
        private void assignLabels(JsonNode macro) {
            Map<Long, String> wantedNames = new HashMap<>();
            collectTriggerReferences(macro, wantedNames);
            Set<String> used = new HashSet<>(mapping.reservedWords());
            int counter = 1;
            for (JsonNode trigger : macro.path("m_triggerList")) {
                long guid = trigger.path("m_SIGUID").asLong();
                if (!wantedNames.containsKey(guid)) {
                    continue;
                }
                String label = wantedNames.get(guid);
                if (label == null || !label.matches("[A-Za-z_][A-Za-z0-9_]*") || used.contains(label)
                        || decompilation.variables().isDeclared(label)) {
                    do {
                        label = "trigger" + counter++;
                    } while (used.contains(label));
                }
                used.add(label);
                decompilation.triggerLabels().put(guid, label);
            }
        }

        private static void collectTriggerReferences(JsonNode node, Map<Long, String> references) {
            if (node.isObject()) {
                if ("TriggerThatInvokedConstraint".equals(node.path("m_classType").asText())) {
                    references.putIfAbsent(node.path("m_siGuidThatInvoked").asLong(), node.path("m_triggerName").asText(null));
                }
            }
            // Look inside every field (of an object) or element (of an array).
            for (JsonNode child : node) {
                collectTriggerReferences(child, references);
            }
        }

        private SourceWriter triggersBlock(JsonNode triggers) {
            SourceWriter out = new SourceWriter();
            for (JsonNode trigger : triggers) {
                MetaLines.write(trigger, out);
                StringBuilder statement = new StringBuilder(decompilation.items().call(trigger, CommandCategory.TRIGGER, true));
                String label = decompilation.triggerLabels().get(trigger.path("m_SIGUID").asLong());
                if (label != null) {
                    statement.append(" as ").append(label);
                }
                JsonNode constraints = trigger.path("m_constraintList");
                if (constraints.isArray() && !constraints.isEmpty()) {
                    statement.append(" when (")
                            .append(decompilation.conditions().list(constraints, trigger.path("m_isOrCondition").asBoolean()))
                            .append(')');
                }
                out.line(statement.append(';').toString());
            }
            return out;
        }

        private SourceWriter constraintsBlock(JsonNode constraints, boolean isOr) {
            SourceWriter out = new SourceWriter();
            if (!constraints.isArray() || constraints.isEmpty()) {
                return out;
            }
            if (isOr && constraints.size() > 1) {
                out.line(decompilation.conditions().list(constraints, true) + ";");
                return out;
            }
            for (JsonNode constraint : constraints) {
                MetaLines.write(constraint, out);
                out.line(decompilation.conditions().statement(constraint) + ";");
            }
            return out;
        }

        private static void writeBlock(SourceWriter out, String name, List<String> lines) {
            if (lines.isEmpty()) {
                return;
            }
            out.blankLine().open(name + " {");
            for (String line : lines) {
                out.line(line);
            }
            out.close("}");
        }
    }
}
