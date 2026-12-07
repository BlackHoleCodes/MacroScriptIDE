package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr.Operator;
import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.ConstraintStatement;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.CommandEmitter.Suggestions;
import com.blackholecodes.macroscript.compiler.Compilation.Reference;
import com.blackholecodes.macroscript.compiler.Compilation.TriggerLabel;
import com.blackholecodes.macroscript.compiler.Items.ConstraintList;
import com.blackholecodes.macroscript.compiler.Items.DictionaryKeys;
import com.blackholecodes.macroscript.compiler.MagicText.ReferenceResolver;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Compiles conditions to MacroDroid constraint items. Conditions appear in the constraints
 * block, in if, else if, while and do-while, and after {@code when}.
 *
 * <p>Where it fits: syntax tree → compiler → <b>ConditionCompiler</b> for each condition → JSON.
 *
 * <p>For example, with {@code int count;} declared, {@code count > 5} becomes
 * <pre>
 * {"m_classType": "MacroDroidVariableConstraint", "m_variable": {...count...},
 *  "m_intValue": 5, "m_intGreaterThan": true}
 * </pre>
 * and a call such as {@code batteryLevel(...)} is compiled like any command from the mapping.
 *
 * <p>The top level of a condition becomes a flat list: {@code a && b} is a list with AND,
 * {@code a || b} is a list with OR ({@code m_isOrCondition}). Deeper logic, such as
 * {@code a && (b || c)}, becomes LogicConstraint items with child constraints.
 */
public final class ConditionCompiler {

    private static final String VARIABLE_CONSTRAINT = "MacroDroidVariableConstraint";
    private static final String COMPARE_CONSTRAINT = "CompareValueConstraint";
    private static final String LOGIC_CONSTRAINT = "LogicConstraint";

    // LogicConstraint m_option values.
    private static final int LOGIC_AND = 0;
    private static final int LOGIC_OR = 1;
    private static final int LOGIC_XOR = 2;
    private static final int LOGIC_NOT = 3;

    // MacroDroidVariableConstraint m_stringComparisonType values.
    private static final int STRING_EQUALS = 0;
    private static final int STRING_CONTAINS = 1;
    private static final int STRING_EXCLUDES = 2;

    // CompareValueConstraint type and comparisonType values.
    private static final int COMPARE_TYPE_BOOLEAN = 0;
    private static final int COMPARE_TYPE_INTEGER = 1;
    private static final int COMPARE_TYPE_STRING = 2;
    private static final int COMPARE_TYPE_DECIMAL = 3;
    private static final int COMPARE_TYPE_DICTIONARY = 4;
    private static final int COMPARE_TYPE_ARRAY = 5;
    private static final int COMPARE_EQUALS = 0;
    private static final int COMPARE_NOT_EQUALS = 1;
    private static final int COMPARE_LESS = 2;
    private static final int COMPARE_GREATER = 3;
    private static final int COMPARE_CONTAINS = 4;
    private static final int COMPARE_EXCLUDES = 5;
    private static final int COMPARE_CONTAINS_KEY = 6;
    private static final int COMPARE_CONTAINS_VALUE = 8;

    private final Compilation compilation;

    ConditionCompiler(Compilation compilation) {
        this.compilation = compilation;
    }

    // ----- entry points ------------------------------------------------------------------

    /** Compiles a whole condition, for example the one in {@code if (...)}. */
    public Optional<ConstraintList> compile(Expr condition) {
        if (isLogical(condition, Operator.AND)) {
            return list(flatten(condition, Operator.AND), false);
        }
        if (isLogical(condition, Operator.OR)) {
            return list(flatten(condition, Operator.OR), true);
        }
        Optional<ObjectNode> item = single(condition);
        if (item.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ConstraintList(List.of(item.get()), false));
    }

    /**
     * Compiles the constraints block. All statements must be true. A block with one
     * statement that is a flat OR becomes a flat list with m_isOrCondition.
     */
    public Optional<ConstraintList> compileBlock(List<ConstraintStatement> statements) {
        if (statements.size() == 1) {
            ConstraintStatement statement = statements.get(0);
            Optional<ConstraintList> list = compile(statement.condition());
            if (list.isPresent()) {
                for (ObjectNode item : list.get().items()) {
                    Items.applyMeta(item, statement.meta());
                }
            }
            return list;
        }
        List<ObjectNode> items = new ArrayList<>();
        boolean ok = true;
        for (ConstraintStatement statement : statements) {
            List<Expr> parts = flatten(statement.condition(), Operator.AND);
            for (Expr part : parts) {
                Optional<ObjectNode> item = single(part);
                if (item.isPresent()) {
                    Items.applyMeta(item.get(), statement.meta());
                    items.add(item.get());
                } else {
                    ok = false;
                }
            }
        }
        if (!ok) {
            return Optional.empty();
        }
        return Optional.of(new ConstraintList(List.copyOf(items), false));
    }

    private Optional<ConstraintList> list(List<Expr> parts, boolean isOr) {
        List<ObjectNode> items = new ArrayList<>();
        boolean ok = true;
        for (Expr part : parts) {
            Optional<ObjectNode> item = single(part);
            if (item.isPresent()) {
                items.add(item.get());
            } else {
                ok = false; // keep going, so the errors of the other parts are reported too
            }
        }
        if (!ok) {
            return Optional.empty();
        }
        return Optional.of(new ConstraintList(List.copyOf(items), isOr));
    }

    // ----- one constraint ----------------------------------------------------------------

    /** Compiles a condition to exactly one constraint item. */
    public Optional<ObjectNode> single(Expr condition) {
        if (condition instanceof Expr.Binary binary) {
            Operator operator = binary.operator();
            if (operator == Operator.AND) {
                return logic(LOGIC_AND, flatten(binary, Operator.AND));
            }
            if (operator == Operator.OR) {
                return logic(LOGIC_OR, flatten(binary, Operator.OR));
            }
            if (operator.isComparison()) {
                return comparison(operator, binary.left(), binary.right(), binary);
            }
        }
        if (condition instanceof Expr.Not not) {
            return negated(not.operand(), not);
        }
        if (condition instanceof Expr.Call call) {
            return call(call);
        }
        if (condition instanceof Expr.MethodCall method) {
            return method(method, false);
        }
        if (condition instanceof Expr.Name || condition instanceof Expr.Index || condition instanceof Expr.Cast) {
            return booleanVariable(condition, true);
        }
        if (condition instanceof Expr.BoolLiteral bool) {
            compilation.error(bool.range(), "A condition cannot be the literal " + bool.value() + ".");
            return Optional.empty();
        }
        compilation.error(condition.range(), "This is not a condition. Use a constraint call, a comparison "
                + "such as count > 5, or a bool variable.");
        return Optional.empty();
    }

    /**
     * {@code !operand}. Where MacroDroid has a "not" form of the constraint it is used
     * ({@code !(a < b)} becomes {@code a >= b}); otherwise the item is wrapped in a NOT logic item.
     */
    private Optional<ObjectNode> negated(Expr operand, Expr.Not not) {
        if (operand instanceof Expr.Not inner) {
            return single(inner.operand()); // !!a is a
        }
        if (operand instanceof Expr.Name || operand instanceof Expr.Index || operand instanceof Expr.Cast) {
            return booleanVariable(operand, false);
        }
        if (operand instanceof Expr.MethodCall method) {
            return method(method, true);
        }
        if (operand instanceof Expr.Binary binary && binary.operator().isComparison()) {
            return comparison(binary.operator().negated(), binary.left(), binary.right(), not);
        }
        if (operand instanceof Expr.Call call && call.name().equals("triggeredBy")) {
            return triggeredBy(call, true);
        }
        Optional<ObjectNode> child = single(operand);
        if (child.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(logicItem(LOGIC_NOT, List.of(child.get())));
    }

    private Optional<ObjectNode> call(Expr.Call call) {
        String name = call.name();
        if (name.equals("xor")) {
            return xor(call);
        }
        if (name.equals("triggeredBy")) {
            return triggeredBy(call, false);
        }
        if (name.equals("confirm")) {
            compilation.error(call.range(), "confirm() must be the whole condition of an if or else if.");
            return Optional.empty();
        }
        if (name.equals("raw")) {
            return compilation.helpers().raw(call);
        }
        // Any other name is a constraint from the mapping file, such as batteryLevel(...).
        return compilation.commands().compileCall(CommandCategory.CONSTRAINT, call);
    }

    /** {@code xor(a, b, ...)}: exactly one of the conditions is true. */
    private Optional<ObjectNode> xor(Expr.Call call) {
        List<Expr> operands = new ArrayList<>();
        boolean hasNamedArgument = false;
        for (Expr.Argument argument : call.arguments()) {
            operands.add(argument.value());
            if (argument.name() != null) {
                hasNamedArgument = true;
            }
        }
        if (operands.size() < 2 || hasNamedArgument) {
            compilation.error(call.range(), "xor needs two or more conditions: xor(a, b).");
            return Optional.empty();
        }
        return logic(LOGIC_XOR, operands);
    }

    private Optional<ObjectNode> logic(int option, List<Expr> operands) {
        List<ObjectNode> children = new ArrayList<>();
        boolean ok = true;
        for (Expr operand : operands) {
            Optional<ObjectNode> child = single(operand);
            if (child.isPresent()) {
                children.add(child.get());
            } else {
                ok = false;
            }
        }
        if (!ok) {
            return Optional.empty();
        }
        return Optional.of(logicItem(option, children));
    }

    private static ObjectNode logicItem(int option, List<ObjectNode> children) {
        ObjectNode item = Items.create(LOGIC_CONSTRAINT);
        item.put("m_option", option);
        ArrayNode array = item.putArray("m_childConstraints");
        for (ObjectNode child : children) {
            array.add(child);
        }
        return item;
    }

    private Optional<ObjectNode> triggeredBy(Expr.Call call, boolean not) {
        if (call.arguments().size() != 1 || !(call.arguments().get(0).value() instanceof Expr.Name label)) {
            compilation.error(call.range(), "triggeredBy needs one trigger label: triggeredBy(morning).");
            return Optional.empty();
        }
        Optional<TriggerLabel> found = compilation.scope().label(label.name());
        if (found.isEmpty()) {
            String known = compilation.scope().labelNames().isEmpty()
                    ? " No trigger has a label. Add one with: trigger(...) as " + label.name() + ";"
                    : Suggestions.didYouMean(label.name(), compilation.scope().labelNames());
            compilation.error(label.range(), "No trigger has the label '" + label.name() + "'." + known);
            return Optional.empty();
        }
        ObjectNode item = Items.create("TriggerThatInvokedConstraint");
        item.put("m_siGuidThatInvoked", found.get().guid());
        item.put("m_triggerName", found.get().name());
        if (not) {
            item.put("m_not", true);
        }
        return Optional.of(item);
    }

    // ----- variable conditions -----------------------------------------------------------

    /** {@code flag} or {@code !flag}: a bool variable or entry is true or false. */
    private Optional<ObjectNode> booleanVariable(Expr expr, boolean expected) {
        VarType castType = expr instanceof Expr.Cast cast ? cast.type() : null;
        Optional<Reference> reference = compilation.references().resolve(expr);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        if (!(reference.get() instanceof Reference.Variable variable)) {
            compilation.error(expr.range(), "This value is not a bool. Compare it, for example sys.battery_int > 50.");
            return Optional.empty();
        }
        VarType type = variable.isEntry() ? (castType != null ? castType : VarType.BOOL) : variable.symbol().type();
        if (type != VarType.BOOL) {
            compilation.error(expr.range(), "'" + variable.symbol().name() + "' is " + type.withArticle()
                    + ", so it cannot be a condition on its own. Compare it, for example "
                    + variable.symbol().name() + " == 5.");
            return Optional.empty();
        }
        Optional<ObjectNode> item = variableItem(variable, type);
        if (item.isPresent()) {
            item.get().put("m_booleanValue", expected);
        }
        return item;
    }

    private Optional<ObjectNode> comparison(Operator op, Expr left, Expr right, Expr whole) {
        // Put the reference on the left: 5 < count is count > 5.
        if (!ReferenceResolver.looksLikeReference(left) && !isInterpolatedString(left)
                && (ReferenceResolver.looksLikeReference(right) || isInterpolatedString(right))) {
            return comparison(op.mirrored(), right, left, whole);
        }
        if (isInterpolatedString(left)) {
            Optional<String> text = compilation.magicText().text((Expr.StringLiteral) left);
            if (text.isEmpty()) {
                return Optional.empty();
            }
            return compareValue(op, text.get(), right, COMPARE_TYPE_STRING);
        }
        if (!ReferenceResolver.looksLikeReference(left)) {
            compilation.error(whole.range(), "One side of a comparison must be a variable or a sys value.");
            return Optional.empty();
        }
        VarType castType = left instanceof Expr.Cast cast ? cast.type() : null;
        Optional<Reference> reference = compilation.references().resolve(left);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        if (reference.get() instanceof Reference.Variable variable) {
            return variableComparison(op, variable, castType, right, whole);
        }
        // A sys value or loop alias: MacroDroid compares those with a CompareValueConstraint.
        Optional<String> leftText = compilation.magicText().reference(reference.get());
        if (leftText.isEmpty()) {
            return Optional.empty();
        }
        VarType knownType = castType;
        if (knownType == null) {
            knownType = reference.get().knownType();
        }
        if (knownType == null) {
            knownType = literalType(right);
        }
        return compareValue(op, leftText.get(), right, compareTypeFor(knownType, op));
    }

    private Optional<ObjectNode> variableComparison(Operator op, Reference.Variable variable, VarType castType,
                                                    Expr right, Expr whole) {
        VarType type;
        if (variable.isEntry()) {
            type = castType != null ? castType : literalType(right);
            if (type == null) {
                compilation.error(whole.range(), "The type of this entry is not known. Add a cast, for example (int) "
                        + variable.symbol().name() + "[\"key\"] > 5.");
                return Optional.empty();
            }
        } else {
            type = variable.symbol().type();
        }
        if (type == VarType.BOOL) {
            return boolComparison(op, variable, right, whole);
        }
        if (type == VarType.INT || type == VarType.DECIMAL) {
            return numberComparison(op, variable, type, right, whole);
        }
        if (type == VarType.STRING) {
            return stringComparison(op, variable, right, whole);
        }
        if (type == VarType.COLOR) {
            compilation.error(whole.range(), "MacroDroid cannot compare color variables.");
            return Optional.empty();
        }
        compilation.error(whole.range(), "Cannot compare " + type.withArticle() + ". Use .containsKey(k) or "
                + ".containsValue(v), or compare one entry.");
        return Optional.empty();
    }

    private Optional<ObjectNode> boolComparison(Operator op, Reference.Variable variable, Expr right, Expr whole) {
        if (!(right instanceof Expr.BoolLiteral bool) || (op != Operator.EQUAL && op != Operator.NOT_EQUAL)) {
            compilation.error(whole.range(), "A bool can only be compared with == true or == false. "
                    + "You can also write the variable on its own: if (flag).");
            return Optional.empty();
        }
        boolean expected = bool.value() == (op == Operator.EQUAL);
        Optional<ObjectNode> item = variableItem(variable, VarType.BOOL);
        if (item.isPresent()) {
            item.get().put("m_booleanValue", expected);
        }
        return item;
    }

    private Optional<ObjectNode> numberComparison(Operator op, Reference.Variable variable, VarType type,
                                                  Expr right, Expr whole) {
        if (op == Operator.GREATER_OR_EQUAL || op == Operator.LESS_OR_EQUAL) {
            // MacroDroid has no >= or <=. For an int literal, move the bound by one.
            if (type == VarType.INT && right instanceof Expr.IntLiteral number) {
                long shifted = op == Operator.GREATER_OR_EQUAL ? number.value() - 1 : number.value() + 1;
                Operator strict = op == Operator.GREATER_OR_EQUAL ? Operator.GREATER : Operator.LESS;
                return numberComparison(strict, variable, type, new Expr.IntLiteral(shifted, number.range()), whole);
            }
            // Otherwise write (x > y || x == y).
            Operator strict = op == Operator.GREATER_OR_EQUAL ? Operator.GREATER : Operator.LESS;
            Optional<ObjectNode> strictItem = numberComparison(strict, variable, type, right, whole);
            Optional<ObjectNode> equalItem = numberComparison(Operator.EQUAL, variable, type, right, whole);
            if (strictItem.isEmpty() || equalItem.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(logicItem(LOGIC_OR, List.of(strictItem.get(), equalItem.get())));
        }
        Optional<ObjectNode> found = variableItem(variable, type);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = found.get();
        if (right instanceof Expr.IntLiteral number) {
            if (type == VarType.INT) {
                item.put("m_intValue", number.value());
            } else {
                item.put("m_doubleValue", (double) number.value());
            }
        } else if (right instanceof Expr.DecimalLiteral number) {
            if (type != VarType.DECIMAL) {
                compilation.error(right.range(), "An int cannot be compared with a decimal number.");
                return Optional.empty();
            }
            item.put("m_doubleValue", number.value());
        } else if (!writeNumberOperand(item, right)) {
            return Optional.empty();
        }
        switch (op) {
            case NOT_EQUAL -> item.put("m_intNotEqual", true);
            case GREATER -> item.put("m_intGreaterThan", true);
            case LESS -> item.put("m_intLessThan", true);
            default -> {
                // EQUAL is the default comparison and has no flag.
            }
        }
        return Optional.of(item);
    }

    /** The right side of a number comparison: another variable, or an expression. */
    private boolean writeNumberOperand(ObjectNode item, Expr right) {
        if (ReferenceResolver.looksLikeReference(right) && !(right instanceof Expr.SysValue)) {
            Optional<Reference> reference = compilation.references().resolve(right);
            if (reference.isEmpty()) {
                return false;
            }
            if (reference.get() instanceof Reference.Variable other) {
                VarType otherType = other.knownType();
                if (otherType != null && otherType != VarType.INT && otherType != VarType.DECIMAL) {
                    compilation.error(right.range(), "'" + other.symbol().name() + "' is " + otherType.withArticle()
                            + ", so it cannot be compared with a number.");
                    return false;
                }
                item.put("m_intCompareVariable", true);
                item.set("m_otherValueToCompare", other.symbol().toReference());
                if (other.isEntry()) {
                    Optional<List<String>> keys = DictionaryKeys.render(compilation, other.keys());
                    if (keys.isEmpty()) {
                        return false;
                    }
                    item.set("compareVarDictionaryKeys", DictionaryKeys.keysObject(keys.get()));
                }
                return true;
            }
        }
        Optional<String> expression = compilation.magicText().arithmetic(right);
        if (expression.isEmpty()) {
            return false;
        }
        item.put("m_expression", expression.get());
        return true;
    }

    private Optional<ObjectNode> stringComparison(Operator op, Reference.Variable variable, Expr right, Expr whole) {
        if (op != Operator.EQUAL && op != Operator.NOT_EQUAL) {
            compilation.error(whole.range(), "Strings can only be compared with == and !=. "
                    + "Use .contains(...) or .matches(...) for other checks.");
            return Optional.empty();
        }
        Optional<String> text = compilation.magicText().textValue(right);
        if (text.isEmpty()) {
            return Optional.empty();
        }
        Optional<ObjectNode> found = variableItem(variable, VarType.STRING);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = found.get();
        item.put("m_stringValue", text.get());
        item.put("m_stringComparisonType", STRING_EQUALS);
        item.put("m_stringEqual", op == Operator.EQUAL);
        item.put("checkCase", true);
        return Optional.of(item);
    }

    /** {@code s.contains("a")}, {@code d.containsKey("k")} and the other methods. */
    private Optional<ObjectNode> method(Expr.MethodCall method, boolean negate) {
        if (method.arguments().size() != 1 || method.arguments().get(0).name() != null) {
            compilation.error(method.range(), "." + method.method() + "(...) needs one value.");
            return Optional.empty();
        }
        Expr argument = method.arguments().get(0).value();
        Expr target = method.target();
        if (isInterpolatedString(target)) {
            Optional<String> text = compilation.magicText().text((Expr.StringLiteral) target);
            if (text.isEmpty()) {
                return Optional.empty();
            }
            return compareValueMethod(method, text.get(), argument, negate);
        }
        if (!ReferenceResolver.looksLikeReference(target)) {
            compilation.error(target.range(), "." + method.method() + "(...) needs a variable or a sys value in front.");
            return Optional.empty();
        }
        VarType castType = target instanceof Expr.Cast cast ? cast.type() : null;
        Optional<Reference> reference = compilation.references().resolve(target);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        if (reference.get() instanceof Reference.Variable variable) {
            VarType type = variable.isEntry() ? (castType != null ? castType : VarType.STRING) : variable.symbol().type();
            if (type.isCollection() || method.method().equals("containsKey") || method.method().equals("containsValue")) {
                return collectionMethod(method, variable, type, argument, negate);
            }
            if (type == VarType.STRING) {
                return stringMethod(method, variable, argument, negate);
            }
            compilation.error(method.range(), "." + method.method() + "(...) needs a string, but '"
                    + variable.symbol().name() + "' is " + type.withArticle() + ".");
            return Optional.empty();
        }
        Optional<String> text = compilation.magicText().reference(reference.get());
        if (text.isEmpty()) {
            return Optional.empty();
        }
        return compareValueMethod(method, text.get(), argument, negate);
    }

    private Optional<ObjectNode> stringMethod(Expr.MethodCall method, Reference.Variable variable, Expr argument,
                                              boolean negate) {
        Optional<String> text = compilation.magicText().textValue(argument);
        if (text.isEmpty()) {
            return Optional.empty();
        }
        Optional<ObjectNode> found = variableItem(variable, VarType.STRING);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = found.get();
        item.put("m_stringValue", text.get());
        switch (method.method()) {
            case "contains", "containsIgnoreCase" -> {
                item.put("m_stringComparisonType", negate ? STRING_EXCLUDES : STRING_CONTAINS);
                item.put("checkCase", method.method().equals("contains"));
            }
            case "equalsIgnoreCase" -> {
                item.put("m_stringComparisonType", STRING_EQUALS);
                item.put("m_stringEqual", !negate);
                item.put("checkCase", false);
            }
            case "matches" -> {
                item.put("m_stringComparisonType", STRING_EQUALS);
                item.put("m_stringEqual", !negate);
                item.put("enableRegex", true);
                item.put("checkCase", true);
            }
            default -> {
                unknownMethod(method);
                return Optional.empty();
            }
        }
        return Optional.of(item);
    }

    private Optional<ObjectNode> collectionMethod(Expr.MethodCall method, Reference.Variable variable, VarType type,
                                                  Expr argument, boolean negate) {
        int comparison;
        switch (method.method()) {
            case "containsKey" -> comparison = COMPARE_CONTAINS_KEY;
            case "containsValue" -> comparison = COMPARE_CONTAINS_VALUE;
            default -> {
                compilation.error(method.range(), "For " + type.withArticle() + ", use the methods .containsKey(k) and "
                        + ".containsValue(v).");
                return Optional.empty();
            }
        }
        if (!type.isCollection()) {
            compilation.error(method.range(), "." + method.method() + "(...) needs a dict or array.");
            return Optional.empty();
        }
        Optional<String> collection = compilation.magicText().reference(variable);
        Optional<String> value = compilation.magicText().textValue(argument);
        if (collection.isEmpty() || value.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = Items.create(COMPARE_CONSTRAINT);
        item.put("type", type == VarType.ARRAY ? COMPARE_TYPE_ARRAY : COMPARE_TYPE_DICTIONARY);
        item.put("value1", collection.get());
        item.put("value2", value.get());
        // The "excludes" form of each comparison is the next number.
        item.put("comparisonType", negate ? comparison + 1 : comparison);
        return Optional.of(item);
    }

    /** A string method on a sys value, a loop alias or an interpolated string. */
    private Optional<ObjectNode> compareValueMethod(Expr.MethodCall method, String value1, Expr argument, boolean negate) {
        Optional<String> value2 = compilation.magicText().textValue(argument);
        if (value2.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = Items.create(COMPARE_CONSTRAINT);
        item.put("type", COMPARE_TYPE_STRING);
        item.put("value1", value1);
        item.put("value2", value2.get());
        switch (method.method()) {
            case "contains", "containsIgnoreCase" -> {
                item.put("comparisonType", negate ? COMPARE_EXCLUDES : COMPARE_CONTAINS);
                setIgnoreCase(item, method.method().equals("containsIgnoreCase"));
            }
            case "equalsIgnoreCase" -> {
                item.put("comparisonType", negate ? COMPARE_NOT_EQUALS : COMPARE_EQUALS);
                setIgnoreCase(item, true);
            }
            case "matches" -> {
                item.put("comparisonType", negate ? COMPARE_NOT_EQUALS : COMPARE_EQUALS);
                item.put("enableRegex", true);
                setIgnoreCase(item, false);
            }
            default -> {
                unknownMethod(method);
                return Optional.empty();
            }
        }
        return Optional.of(item);
    }

    /** CompareValueConstraint for a sys value, a loop alias or an interpolated string. */
    private Optional<ObjectNode> compareValue(Operator op, String value1, Expr right, int compareType) {
        if (op == Operator.GREATER_OR_EQUAL || op == Operator.LESS_OR_EQUAL) {
            Operator strict = op == Operator.GREATER_OR_EQUAL ? Operator.GREATER : Operator.LESS;
            Optional<ObjectNode> strictItem = compareValue(strict, value1, right, compareType);
            Optional<ObjectNode> equalItem = compareValue(Operator.EQUAL, value1, right, compareType);
            if (strictItem.isEmpty() || equalItem.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(logicItem(LOGIC_OR, List.of(strictItem.get(), equalItem.get())));
        }
        Optional<String> value2 = compilation.magicText().textValue(right);
        if (value2.isEmpty()) {
            return Optional.empty();
        }
        ObjectNode item = Items.create(COMPARE_CONSTRAINT);
        item.put("type", compareType);
        item.put("value1", value1);
        item.put("value2", value2.get());
        item.put("comparisonType", switch (op) {
            case EQUAL -> COMPARE_EQUALS;
            case NOT_EQUAL -> COMPARE_NOT_EQUALS;
            case LESS -> COMPARE_LESS;
            default -> COMPARE_GREATER;
        });
        if (compareType == COMPARE_TYPE_STRING) {
            setIgnoreCase(item, false);
        }
        return Optional.of(item);
    }

    /** ignoreCase is true by default, so it is written only when it is false. */
    private static void setIgnoreCase(ObjectNode item, boolean ignoreCase) {
        if (!ignoreCase) {
            item.put("ignoreCase", false);
        }
    }

    private void unknownMethod(Expr.MethodCall method) {
        compilation.error(method.range(), "Unknown method ." + method.method() + "(...). Strings have .contains, "
                + ".containsIgnoreCase, .equalsIgnoreCase and .matches. Dicts and arrays have .containsKey and .containsValue.");
    }

    // ----- helpers -----------------------------------------------------------------------

    /** A MacroDroidVariableConstraint for a variable, with the dictionary path of an entry. */
    private Optional<ObjectNode> variableItem(Reference.Variable variable, VarType entryType) {
        ObjectNode item = Items.create(VARIABLE_CONSTRAINT);
        item.set("m_variable", variable.symbol().toReference());
        if (variable.isEntry()) {
            Optional<List<String>> keys = DictionaryKeys.render(compilation, variable.keys());
            if (keys.isEmpty()) {
                return Optional.empty();
            }
            item.set("dictionaryKeys", DictionaryKeys.keysObject(keys.get()));
            item.put("dictionaryType", entryType.typeCode());
        }
        return Optional.of(item);
    }

    private static int compareTypeFor(VarType type, Operator op) {
        if (type == null) {
            return op == Operator.EQUAL || op == Operator.NOT_EQUAL ? COMPARE_TYPE_STRING : COMPARE_TYPE_INTEGER;
        }
        return switch (type) {
            case BOOL -> COMPARE_TYPE_BOOLEAN;
            case INT -> COMPARE_TYPE_INTEGER;
            case DECIMAL -> COMPARE_TYPE_DECIMAL;
            case DICT -> COMPARE_TYPE_DICTIONARY;
            case ARRAY -> COMPARE_TYPE_ARRAY;
            default -> COMPARE_TYPE_STRING;
        };
    }

    /** The type of a literal, or null for anything else. */
    private static VarType literalType(Expr expr) {
        if (expr instanceof Expr.IntLiteral) {
            return VarType.INT;
        }
        if (expr instanceof Expr.DecimalLiteral) {
            return VarType.DECIMAL;
        }
        if (expr instanceof Expr.BoolLiteral) {
            return VarType.BOOL;
        }
        if (expr instanceof Expr.StringLiteral) {
            return VarType.STRING;
        }
        if (expr instanceof Expr.Cast cast) {
            return cast.type();
        }
        return null;
    }

    private static boolean isInterpolatedString(Expr expr) {
        return expr instanceof Expr.StringLiteral s && s.hasInterpolation();
    }

    private static boolean isLogical(Expr expr, Operator op) {
        return expr instanceof Expr.Binary b && b.operator() == op;
    }

    /** {@code a && b && c} as the list [a, b, c]. */
    private static List<Expr> flatten(Expr expr, Operator op) {
        List<Expr> parts = new ArrayList<>();
        if (expr instanceof Expr.Binary b && b.operator() == op) {
            parts.addAll(flatten(b.left(), op));
            parts.addAll(flatten(b.right(), op));
        } else {
            parts.add(expr);
        }
        return parts;
    }

}
