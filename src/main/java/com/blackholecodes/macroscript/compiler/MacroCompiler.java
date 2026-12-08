package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.Annotation;
import com.blackholecodes.macroscript.ast.MacroFile.Block;
import com.blackholecodes.macroscript.ast.MacroFile.ConstraintStatement;
import com.blackholecodes.macroscript.ast.MacroFile.Declaration;
import com.blackholecodes.macroscript.ast.MacroFile.Modifier;
import com.blackholecodes.macroscript.ast.MacroFile.TriggerStatement;
import com.blackholecodes.macroscript.ast.MacroFile;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.CommandEmitter.Suggestions;
import com.blackholecodes.macroscript.compiler.Compilation.TriggerLabel;
import com.blackholecodes.macroscript.compiler.Compilation.VariableSymbol;
import com.blackholecodes.macroscript.compiler.Items.ConstraintList;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Compiles one parsed file, block by block, to a MacroDroid macro object (the part inside the
 * export wrapper that {@link Compiler} adds).
 *
 * <p>Where it fits: syntax tree → <b>MacroCompiler</b> (→ the other compiler parts) → JSON.
 *
 * <p>For example the file annotations {@code @name("Night Mode")} and
 * {@code @description("...")} become {@code "m_name": "Night Mode"} and
 * {@code "m_description": "..."}; the variables block becomes {@code localVariables}; the
 * triggers block becomes {@code m_triggerList}, and so on.
 *
 * <p>Also in this file: {@link AnnotationCompiler}, {@link MacroSettings},
 * {@link VariableCompiler}, {@link TriggerCompiler}.
 */
final class MacroCompiler {

    private final Compilation compilation;

    MacroCompiler(Compilation compilation) {
        this.compilation = compilation;
    }

    ObjectNode compile(MacroFile file, String defaultName) {
        MacroSettings settings = new AnnotationCompiler(compilation).compile(file.annotations(), defaultName);
        checkBlocks(file, settings.actionBlock());

        ArrayNode localVariables = new VariableCompiler(compilation).compile(file.declarations(), settings.actionBlock());
        if (file.triggers() != null) {
            compilation.triggers().registerLabels(file.triggers().items());
        }
        List<ObjectNode> triggers = file.triggers() == null ? List.of()
                : compilation.triggers().compileBlock(file.triggers().items());
        ConstraintList constraints = compileConstraints(file.constraints());
        List<ObjectNode> actions = file.actions() == null ? List.of()
                : compilation.actions().compileBlock(file.actions().items());

        ObjectNode macro = JsonNodeFactory.instance.objectNode();
        macro.put("m_name", settings.name());
        macro.put("m_description", settings.description());
        macro.put("m_category", settings.category());
        macro.put("m_enabled", settings.enabled());
        macro.put("m_completed", true);
        macro.put("m_GUID", 0L);
        macro.put("aiGenerated", 1);
        if (settings.favourite()) {
            macro.put("isFavourite", true);
        }
        if (settings.headingColor() != null) {
            macro.put("m_headingColor", settings.headingColor());
        }
        if (settings.noLog()) {
            macro.put("m_excludeLog", true);
        }
        if (settings.logLevel() != 0) {
            macro.put("loggingLevel", settings.logLevel());
        }
        if (settings.actionBlock()) {
            macro.put("isActionBlock", true);
        }
        if (constraints.isOr()) {
            macro.put("m_isOrCondition", true);
        }
        macro.set("m_triggerList", toArray(triggers));
        macro.set("m_actionList", toArray(actions));
        macro.set("m_constraintList", constraints.toJson());
        macro.set("localVariables", localVariables);
        return macro;
    }

    private void checkBlocks(MacroFile file, boolean actionBlock) {
        if (actionBlock) {
            rejectBlock(file.triggers(), "An action block cannot have a triggers block. Remove it, or remove @actionBlock.");
            rejectBlock(file.constraints(), "An action block cannot have a constraints block. Remove it, or remove @actionBlock.");
            if (file.actions() == null) {
                compilation.error(SourceRange.NONE, "An action block needs an actions block.");
            }
            return;
        }
        if (file.triggers() == null) {
            compilation.error(SourceRange.NONE, "A macro needs a triggers block. For a macro you start by hand, "
                    + "write: triggers { manual(); }");
        } else if (file.triggers().items().isEmpty()) {
            compilation.error(file.triggers().range(), "The triggers block needs at least one trigger. For a macro you "
                    + "start by hand, write manual();");
        }
        if (file.actions() == null) {
            compilation.error(SourceRange.NONE, "A macro needs an actions block.");
        }
    }

    private void rejectBlock(Block<?> block, String message) {
        if (block != null) {
            compilation.error(block.range(), message);
        }
    }

    private ConstraintList compileConstraints(Block<ConstraintStatement> block) {
        if (block == null || block.items().isEmpty()) {
            return ConstraintList.EMPTY;
        }
        return compilation.conditions().compileBlock(block.items()).orElse(ConstraintList.EMPTY);
    }

    private static ArrayNode toArray(List<ObjectNode> items) {
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        for (ObjectNode item : items) {
            array.add(item);
        }
        return array;
    }

    /** Reads the file annotations: {@code @name}, {@code @description}, {@code @category} and so on. */
    static final class AnnotationCompiler {

        private static final List<String> FILE_ANNOTATIONS = List.of("name", "description", "category", "enabled",
                "favourite", "headingColor", "noLog", "logLevel", "actionBlock");
        private static final String DEFAULT_CATEGORY = "Uncategorized";

        private final Compilation compilation;

        AnnotationCompiler(Compilation compilation) {
            this.compilation = compilation;
        }

        MacroSettings compile(List<Annotation> annotations, String defaultName) {
            String name = defaultName;
            String description = null;
            String category = DEFAULT_CATEGORY;
            boolean enabled = true;
            boolean favourite = false;
            Integer headingColor = null;
            boolean noLog = false;
            int logLevel = 0;
            boolean actionBlock = false;

            Set<String> seen = new HashSet<>();
            for (Annotation annotation : annotations) {
                if (!seen.add(annotation.name())) {
                    compilation.error(annotation.range(), "@" + annotation.name() + " is given twice.");
                    continue;
                }
                switch (annotation.name()) {
                    case "name" -> name = string(annotation).orElse(name);
                    case "description" -> description = string(annotation).orElse(description);
                    case "category" -> category = string(annotation).orElse(category);
                    case "enabled" -> enabled = bool(annotation).orElse(enabled);
                    case "favourite" -> favourite = flag(annotation);
                    case "headingColor" -> headingColor = color(annotation).orElse(null);
                    case "noLog" -> noLog = flag(annotation);
                    case "logLevel" -> logLevel = logLevel(annotation).orElse(logLevel);
                    case "actionBlock" -> actionBlock = flag(annotation);
                    case "disabled", "comment" -> compilation.error(annotation.range(), "@" + annotation.name()
                            + " goes on the line before a trigger, constraint or action, not at the top of the file.");
                    default -> compilation.error(annotation.range(), "Unknown annotation @" + annotation.name() + "."
                            + Suggestions.didYouMean(annotation.name(), FILE_ANNOTATIONS));
                }
            }
            if (description == null) {
                compilation.warning(annotations.isEmpty() ? SourceRange.NONE
                        : annotations.get(0).range(), "The macro has no @description.");
                description = "";
            }
            return new MacroSettings(name, description, category, enabled, favourite, headingColor, noLog, logLevel, actionBlock);
        }

        private Optional<String> string(Annotation annotation) {
            if (annotation.argument() instanceof Expr.StringLiteral literal && !literal.hasInterpolation()) {
                return literal.plainText();
            }
            compilation.error(annotation.range(), "@" + annotation.name() + " needs a string: @" + annotation.name() + "(\"...\").");
            return Optional.empty();
        }

        private Optional<Boolean> bool(Annotation annotation) {
            if (annotation.argument() instanceof Expr.BoolLiteral bool) {
                return Optional.of(bool.value());
            }
            compilation.error(annotation.range(), "@" + annotation.name() + " needs true or false.");
            return Optional.empty();
        }

        /** An annotation with no value, such as {@code @favourite}. */
        private boolean flag(Annotation annotation) {
            if (annotation.argument() != null) {
                compilation.error(annotation.range(), "@" + annotation.name() + " takes no value.");
            }
            return true;
        }

        private Optional<Integer> color(Annotation annotation) {
            if (annotation.argument() instanceof Expr.ColorLiteral color) {
                return Optional.of(color.argb());
            }
            compilation.error(annotation.range(), "@headingColor needs a color, for example @headingColor(#FF2196F3).");
            return Optional.empty();
        }

        private Optional<Integer> logLevel(Annotation annotation) {
            if (annotation.argument() instanceof Expr.Name level) {
                if (level.name().equals("FULL")) {
                    return Optional.of(0);
                }
                if (level.name().equals("TRIGGERS_ONLY")) {
                    return Optional.of(1);
                }
            }
            compilation.error(annotation.range(), "@logLevel needs FULL or TRIGGERS_ONLY.");
            return Optional.empty();
        }
    }

    /**
     * The macro settings that the file annotations give.
     *
     * @param headingColor the heading color as a signed ARGB int, or null
     * @param logLevel     0 for FULL, 1 for TRIGGERS_ONLY
     */
    record MacroSettings(String name, String description, String category, boolean enabled, boolean favourite,
                         Integer headingColor, boolean noLog, int logLevel, boolean actionBlock) {
    }

    /**
     * Compiles the variables block. Each local variable becomes one entry of
     * {@code macro.localVariables}. Global variables are only declared: they must already
     * exist on the phone, so they are never written to the output.
     */
    static final class VariableCompiler {

        private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

        private final Compilation compilation;

        VariableCompiler(Compilation compilation) {
            this.compilation = compilation;
        }

        /** Declares the variables and returns the localVariables array. */
        ArrayNode compile(List<Declaration> declarations, boolean actionBlock) {
            ArrayNode localVariables = JSON.arrayNode();
            for (Declaration declaration : declarations) {
                if (!checkModifiers(declaration, actionBlock)) {
                    continue;
                }
                VariableSymbol symbol = new VariableSymbol(declaration.name(), declaration.type(), declaration);
                if (!compilation.scope().declare(symbol)) {
                    compilation.error(declaration.nameRange(), "The variable '" + declaration.name() + "' is declared twice.");
                    continue;
                }
                if (!symbol.isGlobal()) {
                    Optional<ObjectNode> variable = localVariable(declaration);
                    if (variable.isPresent()) {
                        localVariables.add(variable.get());
                    }
                }
            }
            return localVariables;
        }

        private boolean checkModifiers(Declaration declaration, boolean actionBlock) {
            if (declaration.has(Modifier.GLOBAL)) {
                if (declaration.initializer() != null) {
                    compilation.error(declaration.initializer().range(), "A global variable cannot have an initial value. "
                            + "Its value is on the phone, and an import must not change it.");
                    return false;
                }
                if (declaration.has(Modifier.IN) || declaration.has(Modifier.OUT) || declaration.has(Modifier.SECURE)) {
                    compilation.error(declaration.range(), "A global variable cannot also be in, out or secure.");
                    return false;
                }
            }
            if (!actionBlock && (declaration.has(Modifier.IN) || declaration.has(Modifier.OUT))) {
                compilation.error(declaration.range(), "in and out are for action blocks. Add @actionBlock to the file, "
                        + "or remove in and out.");
                return false;
            }
            if (declaration.type() == VarType.COLOR && declaration.initializer() != null) {
                compilation.error(declaration.initializer().range(), "A color variable cannot have an initial value. "
                        + "Write color " + declaration.name() + "; and assign it in the actions block.");
                return false;
            }
            return true;
        }

        private Optional<ObjectNode> localVariable(Declaration declaration) {
            ObjectNode variable = JSON.objectNode();
            variable.put("m_name", declaration.name());
            variable.put("m_type", declaration.type().typeCode());
            Expr initializer = declaration.initializer();
            boolean ok = switch (declaration.type()) {
                case BOOL -> writeBool(variable, initializer);
                case INT -> writeInt(variable, initializer);
                case STRING -> writeString(variable, initializer);
                case DECIMAL -> writeDecimal(variable, initializer);
                case DICT -> writeDictionary(variable, initializer, false);
                case ARRAY -> writeDictionary(variable, initializer, true);
                case COLOR -> true;
            };
            variable.put("isLocalVar", true);
            if (declaration.has(Modifier.SECURE)) {
                variable.put("isSecure", true);
            }
            if (declaration.has(Modifier.IN)) {
                variable.put("supportsInput", true);
            }
            if (declaration.has(Modifier.OUT)) {
                variable.put("supportsOutput", true);
            }
            return ok ? Optional.of(variable) : Optional.empty();
        }

        private boolean writeBool(ObjectNode variable, Expr initializer) {
            if (initializer == null || initializer instanceof Expr.BoolLiteral) {
                variable.put("m_booleanValue", initializer != null && ((Expr.BoolLiteral) initializer).value());
                return true;
            }
            return wrongInitializer(initializer, "true or false");
        }

        private boolean writeInt(ObjectNode variable, Expr initializer) {
            if (initializer == null || initializer instanceof Expr.IntLiteral) {
                variable.put("m_intValue", initializer == null ? 0 : ((Expr.IntLiteral) initializer).value());
                return true;
            }
            return wrongInitializer(initializer, "a whole number");
        }

        private boolean writeDecimal(ObjectNode variable, Expr initializer) {
            if (initializer == null) {
                variable.put("m_decimalValue", 0.0);
            } else if (initializer instanceof Expr.DecimalLiteral number) {
                variable.put("m_decimalValue", number.value());
            } else if (initializer instanceof Expr.IntLiteral number) {
                variable.put("m_decimalValue", (double) number.value());
            } else {
                return wrongInitializer(initializer, "a number");
            }
            return true;
        }

        private boolean writeString(ObjectNode variable, Expr initializer) {
            if (initializer == null) {
                variable.put("m_stringValue", "");
                return true;
            }
            if (initializer instanceof Expr.StringLiteral literal) {
                if (literal.hasInterpolation()) {
                    compilation.error(initializer.range(), "An initial value cannot use ${...}. Assign the text in the actions block.");
                    return false;
                }
                variable.put("m_stringValue", literal.plainText().orElseThrow());
                return true;
            }
            return wrongInitializer(initializer, "a string");
        }

        private boolean writeDictionary(ObjectNode variable, Expr initializer, boolean isArray) {
            if (initializer == null) {
                variable.set("dictionary", dictionary(JSON.arrayNode(), isArray)); // empty
                return true;
            }
            if (isArray && !(initializer instanceof Expr.ListLiteral)) {
                return wrongInitializer(initializer, "an array literal [a, b]");
            }
            if (!isArray && !(initializer instanceof Expr.ObjectLiteral)) {
                return wrongInitializer(initializer, "a dict literal {\"key\": value}");
            }
            Optional<ObjectNode> dictionary = dictionaryLiteral(initializer);
            if (dictionary.isEmpty()) {
                return false;
            }
            variable.set("dictionary", dictionary.get());
            return true;
        }

        /** A dict or array literal as {@code {"entries": [...], "isArray": ...}}. */
        private Optional<ObjectNode> dictionaryLiteral(Expr literal) {
            ArrayNode entries = JSON.arrayNode();
            if (literal instanceof Expr.ListLiteral list) {
                for (int i = 0; i < list.elements().size(); i++) {
                    Optional<ObjectNode> entry = entry(Integer.toString(i), list.elements().get(i));
                    if (entry.isEmpty()) {
                        return Optional.empty();
                    }
                    entries.add(entry.get());
                }
                return Optional.of(dictionary(entries, true));
            }
            for (Expr.ObjectEntry objectEntry : ((Expr.ObjectLiteral) literal).entries()) {
                Optional<ObjectNode> entry = entry(objectEntry.key(), objectEntry.value());
                if (entry.isEmpty()) {
                    return Optional.empty();
                }
                entries.add(entry.get());
            }
            return Optional.of(dictionary(entries, false));
        }

        private Optional<ObjectNode> entry(String key, Expr value) {
            ObjectNode valueNode = JSON.objectNode();
            if (value instanceof Expr.StringLiteral string && !string.hasInterpolation()) {
                valueNode.put("type", VarType.STRING.entryType());
                valueNode.put(VarType.STRING.entryValueField(), string.plainText().orElseThrow());
            } else if (value instanceof Expr.IntLiteral number) {
                valueNode.put("type", VarType.INT.entryType());
                valueNode.put(VarType.INT.entryValueField(), number.value());
            } else if (value instanceof Expr.DecimalLiteral number) {
                valueNode.put("type", VarType.DECIMAL.entryType());
                valueNode.put(VarType.DECIMAL.entryValueField(), number.value());
            } else if (value instanceof Expr.BoolLiteral bool) {
                valueNode.put("type", VarType.BOOL.entryType());
                valueNode.put(VarType.BOOL.entryValueField(), bool.value());
            } else if (value instanceof Expr.ListLiteral || value instanceof Expr.ObjectLiteral) {
                // A nested array or dict.
                Optional<ObjectNode> nested = dictionaryLiteral(value);
                if (nested.isEmpty()) {
                    return Optional.empty();
                }
                VarType type = value instanceof Expr.ListLiteral ? VarType.ARRAY : VarType.DICT;
                valueNode.put("type", type.entryType());
                valueNode.setAll(nested.get());
            } else {
                compilation.error(value.range(), "A dict or array entry must be a string, number, bool, dict or array literal.");
                return Optional.empty();
            }
            ObjectNode entry = JSON.objectNode();
            entry.put("key", key);
            entry.set("variable", valueNode);
            return Optional.of(entry);
        }


        private static ObjectNode dictionary(ArrayNode entries, boolean isArray) {
            ObjectNode dictionary = JSON.objectNode();
            dictionary.set("entries", entries);
            dictionary.put("isArray", isArray);
            return dictionary;
        }

        private boolean wrongInitializer(Expr initializer, String expected) {
            compilation.error(initializer.range(), "The initial value must be " + expected + ".");
            return false;
        }
    }

    /** Compiles the triggers block, and trigger calls nested in actions such as waitFor. */
    public static final class TriggerCompiler {

        private final Compilation compilation;

        TriggerCompiler(Compilation compilation) {
            this.compilation = compilation;
        }

        /**
         * Gives each labeled trigger a placeholder ID. This runs before anything else is compiled,
         * so {@code triggeredBy(label)} works wherever the triggers block is in the file.
         */
        void registerLabels(List<TriggerStatement> statements) {
            for (TriggerStatement statement : statements) {
                if (statement.label() == null) {
                    continue;
                }
                TriggerLabel label = new TriggerLabel(statement.label(), compilation.guids().next());
                if (!compilation.scope().addLabel(label)) {
                    compilation.error(statement.labelRange(), "The label '" + statement.label() + "' is used twice.");
                }
            }
        }

        List<ObjectNode> compileBlock(List<TriggerStatement> statements) {
            List<ObjectNode> items = new ArrayList<>();
            for (TriggerStatement statement : statements) {
                Optional<ObjectNode> item = compile(statement);
                if (item.isPresent()) {
                    items.add(item.get());
                }
            }
            return items;
        }

        private Optional<ObjectNode> compile(TriggerStatement statement) {
            Optional<ObjectNode> compiled = compileCall(statement.call());
            if (compiled.isEmpty()) {
                return Optional.empty();
            }
            ObjectNode item = compiled.get();
            if (statement.label() != null) {
                Optional<TriggerLabel> label = compilation.scope().label(statement.label());
                if (label.isPresent()) {
                    item.put("m_SIGUID", label.get().guid());
                }
            }
            if (statement.when() != null) {
                Optional<ConstraintList> constraints = compilation.conditions().compile(statement.when());
                if (constraints.isPresent()) {
                    Items.setConstraints(item, constraints.get());
                }
            }
            Items.applyMeta(item, statement.meta());
            return Optional.of(item);
        }

        /** Compiles one trigger call, for example {@code shakeDevice()} or {@code raw(...)}. */
        public Optional<ObjectNode> compileCall(Expr.Call call) {
            if (call.name().equals("raw")) {
                return compilation.helpers().raw(call);
            }
            return compilation.commands().compileCall(CommandCategory.TRIGGER, call);
        }
    }
}
