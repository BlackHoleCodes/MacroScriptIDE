package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.Declaration;
import com.blackholecodes.macroscript.ast.Stmt;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.compiler.Compilation.LoopScope;
import com.blackholecodes.macroscript.compiler.Compilation.Reference;
import com.blackholecodes.macroscript.compiler.Compilation.VariableSymbol;
import com.blackholecodes.macroscript.compiler.Items.ConstraintList;
import com.blackholecodes.macroscript.compiler.Items.DictionaryKeys;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.ParamSpec.DurationUnit;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Compiles the statements of the actions block to MacroDroid's flat action list.
 *
 * <p>Where it fits: syntax tree → compiler → <b>ActionCompiler</b> for the actions block → JSON.
 *
 * <p>MacroDroid has no nesting: an if is an IfConditionAction, the actions inside it, and an
 * EndIfAction. So braces become open and close marker actions. For example
 * <pre>
 * if (enabled) {          IfConditionAction (with the condition)
 *     vibrate(SHORT_BUZZ);    VibrateAction
 * } else {                ElseAction
 *     log("off");             LogAction
 * }                       EndIfAction
 * </pre>
 * Loops work the same way, with LoopAction ... EndLoopAction. Assignments go to
 * {@link AssignmentCompiler}, conditions to {@link ConditionCompiler}, other calls to
 * {@link CommandEmitter}.
 */
public final class ActionCompiler {

    // LoopAction m_option values.
    private static final int LOOP_FIXED_COUNT = 0;
    private static final int LOOP_WHILE_DO = 1;
    private static final int LOOP_DO_WHILE = 2;
    private static final int LOOP_ENDLESS = 3;
    private static final int LOOP_TIMED = 4;

    /** The units of a timed loop, largest first, with their timedTimeUnit codes. */
    private static final List<DurationUnit> TIMED_UNITS = List.of(DurationUnit.HOURS, DurationUnit.MINUTES, DurationUnit.SECONDS);
    private static final int[] TIMED_UNIT_CODES = {2, 1, 0};

    private final Compilation compilation;
    private int loopDepth;

    ActionCompiler(Compilation compilation) {
        this.compilation = compilation;
    }

    public List<ObjectNode> compileBlock(List<Stmt> statements) {
        List<ObjectNode> actions = new ArrayList<>();
        compileStatements(statements, actions);
        return actions;
    }

    private void compileStatements(List<Stmt> statements, List<ObjectNode> out) {
        for (Stmt statement : statements) {
            compileStatement(statement, out);
        }
    }

    /** Compiles one statement and adds its items to {@code out}. */
    private void compileStatement(Stmt statement, List<ObjectNode> out) {
        if (statement instanceof Stmt.CallStatement call) {
            Optional<ObjectNode> item = compileCall(call);
            if (item.isPresent()) {
                out.add(item.get());
            }
        } else if (statement instanceof Stmt.Assignment assignment) {
            Optional<ObjectNode> item = compilation.assignments().compile(assignment);
            if (item.isPresent()) {
                out.add(item.get());
            }
        } else if (statement instanceof Stmt.If ifStatement) {
            compileIf(ifStatement, out);
        } else if (statement instanceof Stmt.While whileStatement) {
            compileWhile(whileStatement, out);
        } else if (statement instanceof Stmt.DoWhile doWhile) {
            compileDoWhile(doWhile, out);
        } else if (statement instanceof Stmt.Repeat repeat) {
            compileRepeat(repeat, out);
        } else if (statement instanceof Stmt.For forStatement) {
            compileFor(forStatement, out);
        } else if (statement instanceof Stmt.Break) {
            compileLoopControl(statement, "breakFromLoop", "break", out);
        } else if (statement instanceof Stmt.Continue) {
            compileLoopControl(statement, "continueLoop", "continue", out);
        } else if (statement instanceof Stmt.Return) {
            out.add(marker("terminateRunning", statement));
        }
    }

    // ----- calls -------------------------------------------------------------------------

    private Optional<ObjectNode> compileCall(Stmt.CallStatement statement) {
        Expr.Call call = statement.call();
        Optional<ObjectNode> compiled = switch (call.name()) {
            case "wait" -> compilation.helpers().wait(call);
            case "waitFor" -> compilation.helpers().waitFor(call);
            case "callBlock" -> compilation.actionBlocks().callBlock(compilation, call);
            case "raw" -> compilation.helpers().raw(call);
            case "confirm" -> misplaced(call, "confirm() is a condition. Write if (confirm(title: \"...\", text: \"...\")) { }.");
            case "random", "prompt" -> misplaced(call, call.name() + "() gives a value. Write it on the right side of an "
                    + "assignment: x = " + call.name() + "(...);");
            case "triggeredBy", "xor" -> misplaced(call, call.name() + "() is a condition. Use it in if (...) or when (...).");
            default -> compilation.commands().compileCall(CommandCategory.ACTION, call);
        };
        if (compiled.isPresent()) {
            ObjectNode item = compiled.get();
            if (statement.when() != null) {
                setCondition(item, statement.when());
            }
            Items.applyMeta(item, statement.meta());
        }
        return compiled;
    }

    /** Compiles a condition into the m_constraintList of an item. After an error the item has none. */
    private void setCondition(ObjectNode item, Expr condition) {
        Optional<ConstraintList> constraints = compilation.conditions().compile(condition);
        if (constraints.isPresent()) {
            Items.setConstraints(item, constraints.get());
        }
    }

    private Optional<ObjectNode> misplaced(Expr.Call call, String message) {
        compilation.error(call.nameRange(), message);
        return Optional.empty();
    }

    // ----- if ----------------------------------------------------------------------------

    private void compileIf(Stmt.If statement, List<ObjectNode> out) {
        for (int i = 0; i < statement.branches().size(); i++) {
            Stmt.Branch branch = statement.branches().get(i);
            boolean first = i == 0;
            Optional<ObjectNode> opener;
            if (branch.condition() instanceof Expr.Call call && call.name().equals("confirm")) {
                // if (confirm(...)) has its own action, which asks the user.
                opener = compilation.helpers().confirm(call, first ? "ifConfirmedThen" : "elseIfConfirmedThen");
            } else {
                opener = Optional.of(conditionalItem(first ? "ifCondition" : "elseIfCondition", branch.condition()));
            }
            if (opener.isPresent()) {
                if (first) {
                    Items.applyMeta(opener.get(), statement.meta());
                }
                out.add(opener.get());
            }
            compileStatements(branch.body(), out);
        }
        if (statement.elseBody() != null) {
            out.add(marker("elseOf", null));
            compileStatements(statement.elseBody(), out);
        }
        out.add(marker("endIf", null));
    }

    /** An IfConditionAction or ElseIfConditionAction with the condition in m_constraintList. */
    private ObjectNode conditionalItem(String commandName, Expr condition) {
        ObjectNode item = Items.create(classType(commandName));
        // The item is kept even after an error, so the list stays balanced for later checks.
        setCondition(item, condition);
        return item;
    }

    // ----- loops -------------------------------------------------------------------------

    private void compileWhile(Stmt.While statement, List<ObjectNode> out) {
        ObjectNode loop = loopItem(statement);
        if (statement.condition() instanceof Expr.BoolLiteral bool) {
            if (!bool.value()) {
                compilation.error(bool.range(), "while (false) never runs. Remove the loop.");
            }
            loop.put("m_option", LOOP_ENDLESS);
        } else {
            loop.put("m_option", LOOP_WHILE_DO);
            setCondition(loop, statement.condition());
        }
        compileLoopBody(loop, statement.body(), out);
    }

    private void compileDoWhile(Stmt.DoWhile statement, List<ObjectNode> out) {
        ObjectNode loop = loopItem(statement);
        if (statement.condition() instanceof Expr.BoolLiteral bool && bool.value()) {
            loop.put("m_option", LOOP_ENDLESS);
        } else {
            loop.put("m_option", LOOP_DO_WHILE);
            setCondition(loop, statement.condition());
        }
        compileLoopBody(loop, statement.body(), out);
    }

    private void compileRepeat(Stmt.Repeat statement, List<ObjectNode> out) {
        ObjectNode loop = loopItem(statement);
        Expr countOrDuration = statement.count();
        if (countOrDuration instanceof Expr.IntLiteral count) {
            if (count.value() < 1) {
                compilation.error(count.range(), "repeat needs a count of 1 or more.");
            }
            loop.put("m_option", LOOP_FIXED_COUNT);
            loop.put("m_fixedOptionCount", count.value());
        } else if (countOrDuration instanceof Expr.DurationLiteral duration) {
            loop.put("m_option", LOOP_TIMED);
            writeTimedDuration(loop, duration);
        } else {
            loop.put("m_option", LOOP_FIXED_COUNT);
            writeCountVariable(loop, countOrDuration);
        }
        compileLoopBody(loop, statement.body(), out);
    }

    /** Writes the duration of a timed loop in the largest unit that gives a whole number. */
    private void writeTimedDuration(ObjectNode loop, Expr.DurationLiteral duration) {
        for (int i = 0; i < TIMED_UNITS.size(); i++) {
            long unitMillis = TIMED_UNITS.get(i).millis();
            if (duration.millis() >= unitMillis && duration.millis() % unitMillis == 0) {
                loop.put("timedDurationValue", duration.millis() / unitMillis);
                loop.put("timedTimeUnit", TIMED_UNIT_CODES[i]);
                return;
            }
        }
        compilation.error(duration.range(), "A timed repeat must be a whole number of seconds.");
    }

    private void writeCountVariable(ObjectNode loop, Expr countExpr) {
        Optional<Reference.Variable> variable = compilation.references().resolveVariable(countExpr);
        if (variable.isEmpty()) {
            return;
        }
        VarType type = variable.get().knownType();
        if (type != null && type != VarType.INT) {
            compilation.error(countExpr.range(), "repeat needs an int, a duration or an int variable.");
            return;
        }
        loop.set("m_fixedOptionVariable", variable.get().symbol().toReference());
        if (variable.get().isEntry()) {
            Optional<List<String>> keys = DictionaryKeys.render(compilation, variable.get().keys());
            if (keys.isPresent()) {
                loop.set("fixedOptionDictionaryKeys", DictionaryKeys.keysObject(keys.get()));
            }
        }
    }

    private void compileFor(Stmt.For statement, List<ObjectNode> out) {
        ObjectNode iterate = Items.create(classType("iterateDictionary"));
        Items.applyMeta(iterate, statement.meta());
        boolean isArray = false;
        Optional<Reference.Variable> source = compilation.references().resolveVariable(statement.source());
        if (source.isPresent()) {
            VariableSymbol symbol = source.get().symbol();
            if (!symbol.type().isCollection()) {
                compilation.error(statement.source().range(), "for (key, value : ...) needs a dict or array, but '"
                        + symbol.name() + "' is " + symbol.type().withArticle() + ".");
            } else {
                isArray = isArray(symbol, source.get().keys());
                iterate.put("variableName", symbol.name());
                iterate.put("isArray", isArray);
                List<String> keys = DictionaryKeys.render(compilation, source.get().keys()).orElse(List.of());
                iterate.set("dictionaryKeys", DictionaryKeys.keysObject(keys));
            }
        }
        checkAlias(statement.keyAlias(), statement);
        checkAlias(statement.valueAlias(), statement);
        if (statement.keyAlias().equals(statement.valueAlias())) {
            compilation.error(statement.range(), "The key and the value of a for loop need different names, "
                    + "for example for (key, value : ...).");
        }
        out.add(iterate);

        compilation.scope().enterLoop(new LoopScope(statement.keyAlias(), statement.valueAlias(), isArray));
        loopDepth++;
        compileStatements(statement.body(), out);
        loopDepth--;
        compilation.scope().exitLoop();
        out.add(marker("endLoop", null));
    }

    private void checkAlias(String alias, Stmt.For statement) {
        if (compilation.scope().variable(alias).isPresent()) {
            compilation.error(statement.range(), "The loop name '" + alias + "' is already a variable. Use another name.");
        }
    }

    /**
     * True when the loop walks an array. For a nested entry, the initial value of the
     * variable tells whether the entry is an array; when it has none, a dict is assumed.
     */
    private static boolean isArray(VariableSymbol symbol, List<Expr> keys) {
        if (keys.isEmpty()) {
            return symbol.type() == VarType.ARRAY;
        }
        Expr value = initialValueAt(symbol.declaration(), keys);
        return value instanceof Expr.ListLiteral;
    }

    /**
     * The part of a variable's initial value at a key path, or null. For
     * {@code dict d = {a: [1, 2]}} and the keys {@code ["a"]} this is the list {@code [1, 2]}.
     */
    private static Expr initialValueAt(Declaration declaration, List<Expr> keys) {
        Expr current = declaration.initializer();
        for (Expr key : keys) {
            current = valueAtKey(current, key);
        }
        return current;
    }

    /** The value of one key in an object or list literal, or null when there is none. */
    private static Expr valueAtKey(Expr container, Expr key) {
        if (container instanceof Expr.ObjectLiteral object && key instanceof Expr.StringLiteral string) {
            String keyText = string.plainText().orElse(null);
            for (Expr.ObjectEntry entry : object.entries()) {
                if (entry.key().equals(keyText)) {
                    return entry.value();
                }
            }
        }
        if (container instanceof Expr.ListLiteral list && key instanceof Expr.IntLiteral index) {
            if (index.value() >= 0 && index.value() < list.elements().size()) {
                return list.elements().get((int) index.value());
            }
        }
        return null;
    }

    private ObjectNode loopItem(Stmt statement) {
        ObjectNode loop = Items.create(classType("loop"));
        Items.applyMeta(loop, statement.meta());
        return loop;
    }

    private void compileLoopBody(ObjectNode loop, List<Stmt> body, List<ObjectNode> out) {
        out.add(loop);
        loopDepth++;
        compileStatements(body, out);
        loopDepth--;
        out.add(marker("endLoop", null));
    }

    private void compileLoopControl(Stmt statement, String commandName, String keyword, List<ObjectNode> out) {
        if (loopDepth == 0) {
            compilation.error(statement.range(), keyword + " can only be used inside a loop.");
        }
        out.add(marker(commandName, statement));
    }

    // ----- helpers -----------------------------------------------------------------------

    /** An item with no fields, such as EndIfAction. The statement gives its annotations, if any. */
    private ObjectNode marker(String commandName, Stmt statement) {
        ObjectNode item = Items.create(classType(commandName));
        if (statement != null) {
            Items.applyMeta(item, statement.meta());
        }
        return item;
    }

    /** The class type of a syntax command, taken from the mapping. */
    private String classType(String commandName) {
        return compilation.mapping().command(CommandCategory.ACTION, commandName).orElseThrow().classType();
    }
}
