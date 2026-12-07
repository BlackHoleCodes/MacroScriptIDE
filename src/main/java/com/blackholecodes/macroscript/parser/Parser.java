package com.blackholecodes.macroscript.parser;

import com.blackholecodes.macroscript.ast.Expr.Operator;
import com.blackholecodes.macroscript.ast.Expr.StringPart;
import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.Annotation;
import com.blackholecodes.macroscript.ast.MacroFile.Block;
import com.blackholecodes.macroscript.ast.MacroFile.ConstraintStatement;
import com.blackholecodes.macroscript.ast.MacroFile.Declaration;
import com.blackholecodes.macroscript.ast.MacroFile.ItemMeta;
import com.blackholecodes.macroscript.ast.MacroFile.Modifier;
import com.blackholecodes.macroscript.ast.MacroFile.TriggerStatement;
import com.blackholecodes.macroscript.ast.MacroFile;
import com.blackholecodes.macroscript.ast.Stmt.AssignOp;
import com.blackholecodes.macroscript.ast.Stmt;
import com.blackholecodes.macroscript.ast.VarType;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.Diagnostic;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import com.blackholecodes.macroscript.parser.Lexer.Token;
import com.blackholecodes.macroscript.parser.Lexer.TokenType;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The parser: the second step of reading MacroScript. It reads the tokens from the
 * {@link Lexer} and builds the syntax tree (the records in the {@code ast} package) that the
 * compiler works with.
 *
 * <pre>
 * .ms text --Lexer--> tokens --Parser--> syntax tree (MacroFile) --Compiler--> MacroDroid JSON
 * </pre>
 *
 * <p>For example, the tokens of {@code setWifi(TURN_ON);} become a {@code Stmt.CallStatement}
 * holding an {@code Expr.Call} named "setWifi" with one argument, an {@code Expr.Name} "TURN_ON".
 *
 * <p><b>How it works.</b> This is a "recursive descent" parser, the most common way to write
 * a parser by hand. There is one method for each part of the language: {@link #parseFile()}
 * for a whole file, {@code parseStatement()} for one statement, {@code parseIfStatement()} for
 * an if, and so on. Each method looks at the current token to decide what comes next, consumes
 * the tokens it understands, and calls the other methods for the parts inside. An if statement
 * calls {@code parseExpression()} for its condition and {@code parseStatementList()} for its
 * body, which calls {@code parseStatement()} again: that is the "recursive" part.
 *
 * <p><b>Operator precedence.</b> {@code a || b && c * 2} must group as
 * {@code a || (b && (c * 2))}. There is one method per precedence level, from the loosest
 * ({@code parseOr}) to the tightest ({@code parsePrimary}). Each level calls the next tighter
 * one for its operands, so the tighter operators are grouped first.
 *
 * <p><b>Errors.</b> When a token is not what the grammar allows, a {@link SyntaxError} is
 * thrown. The loop that reads the statements of a block catches it, reports it, skips to the
 * next ';' or '}' and carries on. So several errors are reported at once, and a
 * statement with an error is simply left out of the syntax tree.
 *
 * <p>The language is described in {@code docs/MacroScript_Reference.html}; the comment above
 * each parse method shows the shape of the code it reads.
 *
 * <p>Also in this file: {@link ParseResult}, {@link SyntaxError}.
 */
public final class Parser {

    private final String source;
    private final Diagnostics diagnostics;

    /** The tokens without spaces and comments. The last one is END_OF_FILE. */
    private final List<Token> tokens = new ArrayList<>();
    /** For each token in {@link #tokens}, the doc comment right in front of it, or null. */
    private final List<String> docComments = new ArrayList<>();
    /** The index in {@link #tokens} of the token being looked at. */
    private int index;

    /** How many syntax errors this parser has found. Used to drop statements that had one. */
    private int syntaxErrors;
    /** Where the last syntax error was reported, so one mistake is not reported twice. */
    private int lastErrorPosition = -1;
    /** What the end of the tokens is called in messages: the end of the file, or of a ${ } part. */
    private String endName = "end of file";

    private Parser(String source, List<Token> allTokens, Diagnostics diagnostics) {
        this.source = source;
        this.diagnostics = diagnostics;
        String pendingDocComment = null;
        for (Token token : allTokens) {
            TokenType type = token.type();
            if (type == TokenType.WHITESPACE || type == TokenType.LINE_COMMENT || type == TokenType.BLOCK_COMMENT) {
                continue;
            }
            if (type == TokenType.DOC_COMMENT) {
                pendingDocComment = token.text();
                continue;
            }
            tokens.add(token);
            docComments.add(pendingDocComment);
            pendingDocComment = null;
        }
    }

    /** Parses a whole {@code .ms} file. This never throws, also not for half-typed code. */
    public static ParseResult parse(String source) {
        Diagnostics diagnostics = new Diagnostics();
        Parser parser = new Parser(source, Lexer.tokenize(source), diagnostics);
        MacroFile file = parser.parseFile();
        return new ParseResult(file, diagnostics.all());
    }

    // ----- file and blocks ---------------------------------------------------------------

    /**
     * <pre>
     * file:  annotation*  (variables {...} | triggers {...} | constraints {...} | actions {...})*
     * </pre>
     */
    private MacroFile parseFile() {
        List<Annotation> annotations = new ArrayList<>();
        Block<Declaration> variables = null;
        Block<TriggerStatement> triggers = null;
        Block<ConstraintStatement> constraints = null;
        Block<Stmt> actions = null;
        boolean seenBlock = false;

        while (!check(TokenType.END_OF_FILE)) {
            try {
                TokenType type = current().type();
                if (type == TokenType.ANNOTATION) {
                    if (seenBlock) {
                        throw new SyntaxError(current(), "File annotations such as @name must come before the blocks.");
                    }
                    annotations.add(parseAnnotation());
                } else if (type == TokenType.VARIABLES) {
                    seenBlock = true;
                    Token keyword = advance();
                    checkNotRepeated(variables, keyword, "variables");
                    variables = new Block<>(parseVariablesBlock(), keyword.range());
                } else if (type == TokenType.TRIGGERS) {
                    seenBlock = true;
                    Token keyword = advance();
                    checkNotRepeated(triggers, keyword, "triggers");
                    triggers = new Block<>(parseTriggersBlock(), keyword.range());
                } else if (type == TokenType.CONSTRAINTS) {
                    seenBlock = true;
                    Token keyword = advance();
                    checkNotRepeated(constraints, keyword, "constraints");
                    constraints = new Block<>(parseConstraintsBlock(), keyword.range());
                } else if (type == TokenType.ACTIONS) {
                    seenBlock = true;
                    Token keyword = advance();
                    checkNotRepeated(actions, keyword, "actions");
                    expect(TokenType.LBRACE, "'{'");
                    List<Stmt> statements = parseStatementList();
                    expectBlockEnd();
                    actions = new Block<>(statements, keyword.range());
                } else {
                    throw error("a block: variables, triggers, constraints or actions");
                }
            } catch (SyntaxError e) {
                report(e);
                skipToNextBlock();
            }
        }
        return new MacroFile(List.copyOf(annotations), variables, triggers, constraints, actions);
    }

    private void checkNotRepeated(Block<?> existing, Token keyword, String blockName) {
        if (existing != null) {
            diagnostics.error(keyword.range(), "A file can have only one " + blockName + " block.");
        }
    }

    /**
     * The closing brace of a top-level block. When it is missing (the file ends first), the
     * error is reported but the block is still kept, so the editor can check what is there.
     */
    private void expectBlockEnd() {
        if (check(TokenType.RBRACE)) {
            advance();
        } else {
            report(error("'}'"));
        }
    }

    /** After an error outside the blocks: skips to the next block keyword or annotation. */
    private void skipToNextBlock() {
        do {
            if (check(TokenType.LBRACE)) {
                skipBraces();
            } else {
                advance();
            }
        } while (!check(TokenType.END_OF_FILE) && !isBlockKeyword(current().type())
                && !check(TokenType.ANNOTATION));
    }

    private static boolean isBlockKeyword(TokenType type) {
        return type == TokenType.VARIABLES || type == TokenType.TRIGGERS
                || type == TokenType.CONSTRAINTS || type == TokenType.ACTIONS;
    }

    /**
     * <pre>
     * annotation:  @name  or  @name(value)
     * </pre>
     */
    private Annotation parseAnnotation() {
        Token start = expect(TokenType.ANNOTATION, "an annotation");
        String name = start.text().substring(1); // without the @
        Expr argument = null;
        if (match(TokenType.LPAREN)) {
            if (!check(TokenType.RPAREN)) {
                argument = parseExpression();
            }
            expect(TokenType.RPAREN, "')'");
        }
        return new Annotation(name, argument, span(start, previous()));
    }

    private List<Annotation> parseAnnotations() {
        List<Annotation> annotations = new ArrayList<>();
        while (check(TokenType.ANNOTATION)) {
            annotations.add(parseAnnotation());
        }
        return annotations;
    }

    // ----- variables block ---------------------------------------------------------------

    /** The declarations between the braces of {@code variables { ... }}. */
    private List<Declaration> parseVariablesBlock() {
        expect(TokenType.LBRACE, "'{'");
        List<Declaration> declarations = new ArrayList<>();
        while (!check(TokenType.RBRACE) && !check(TokenType.END_OF_FILE)) {
            try {
                declarations.addAll(parseDeclaration());
            } catch (SyntaxError e) {
                report(e);
                skipToStatementEnd();
            }
        }
        expectBlockEnd();
        return List.copyOf(declarations);
    }

    /**
     * <pre>
     * declaration:  modifier* type name (= value)? (, name (= value)?)* ;
     * example:      global int count = 0, total;
     * </pre>
     * One declaration line can declare several variables, so this returns a list.
     */
    private List<Declaration> parseDeclaration() {
        Set<Modifier> modifiers = EnumSet.noneOf(Modifier.class);
        while (isModifier(current().type())) {
            Token token = advance();
            Modifier modifier = Modifier.valueOf(token.text().toUpperCase(Locale.ROOT));
            boolean isNew = modifiers.add(modifier);
            if (!isNew) {
                diagnostics.error(token.range(), "The modifier '" + token.text() + "' is repeated.");
            }
        }
        if (!current().type().isTypeName()) {
            throw error("a type such as int or string");
        }
        VarType type = VarType.fromKeyword(advance().text()).orElseThrow();

        List<Declaration> declarations = new ArrayList<>();
        do {
            Token name = expect(TokenType.IDENT, "a variable name");
            Expr initializer = null;
            if (match(TokenType.ASSIGN)) {
                initializer = parseExpression();
            }
            declarations.add(new Declaration(Set.copyOf(modifiers), type, name.text(), initializer,
                    name.range(), span(name, previous())));
        } while (match(TokenType.COMMA));
        expectSemicolon();
        return declarations;
    }

    private static boolean isModifier(TokenType type) {
        return type == TokenType.GLOBAL || type == TokenType.SECURE || type == TokenType.IN || type == TokenType.OUT;
    }

    // ----- triggers and constraints blocks -----------------------------------------------

    /** The statements between the braces of {@code triggers { ... }}. */
    private List<TriggerStatement> parseTriggersBlock() {
        expect(TokenType.LBRACE, "'{'");
        List<TriggerStatement> triggers = new ArrayList<>();
        while (!check(TokenType.RBRACE) && !check(TokenType.END_OF_FILE)) {
            try {
                triggers.add(parseTrigger());
            } catch (SyntaxError e) {
                report(e);
                skipToStatementEnd();
            }
        }
        expectBlockEnd();
        return List.copyOf(triggers);
    }

    /**
     * <pre>
     * trigger:  annotation* call (as label)? (when (condition))? ;
     * example:  @disabled batteryLevel(...) as lowBattery when (enabled);
     * </pre>
     */
    private TriggerStatement parseTrigger() {
        Token start = current();
        ItemMeta meta = parseMeta(parseAnnotations(), start);
        Expr.Call call = parseCall();
        String label = null;
        SourceRange labelRange = null;
        if (match(TokenType.AS)) {
            Token labelToken = expect(TokenType.IDENT, "a label name after 'as'");
            label = labelToken.text();
            labelRange = labelToken.range();
        }
        Expr when = parseOptionalWhen();
        expectSemicolon();
        return new TriggerStatement(call, label, labelRange, when, meta, span(start, previous()));
    }

    /** The statements between the braces of {@code constraints { ... }}. */
    private List<ConstraintStatement> parseConstraintsBlock() {
        expect(TokenType.LBRACE, "'{'");
        List<ConstraintStatement> constraints = new ArrayList<>();
        while (!check(TokenType.RBRACE) && !check(TokenType.END_OF_FILE)) {
            try {
                constraints.add(parseConstraint());
            } catch (SyntaxError e) {
                report(e);
                skipToStatementEnd();
            }
        }
        expectBlockEnd();
        return List.copyOf(constraints);
    }

    /**
     * <pre>
     * constraint:  annotation* condition ;
     * example:     batteryLevel() > 20;
     * </pre>
     */
    private ConstraintStatement parseConstraint() {
        Token start = current();
        ItemMeta meta = parseMeta(parseAnnotations(), start);
        Expr condition = parseExpression();
        expectSemicolon();
        return new ConstraintStatement(condition, meta, span(start, previous()));
    }

    /** {@code when (condition)}, or null when the next token is not {@code when}. */
    private Expr parseOptionalWhen() {
        if (!match(TokenType.WHEN)) {
            return null;
        }
        expect(TokenType.LPAREN, "'(' after 'when'");
        Expr condition = parseExpression();
        expect(TokenType.RPAREN, "')'");
        return condition;
    }

    /**
     * Reads the statement annotations and the doc comment in front of a statement.
     * Only {@code @disabled} and {@code @comment} are permitted on statements.
     *
     * @param start the first token of the statement; the doc comment is the one right before it
     */
    private ItemMeta parseMeta(List<Annotation> annotations, Token start) {
        boolean disabled = false;
        String comment = docCommentBefore(start);
        for (Annotation annotation : annotations) {
            String name = annotation.name();
            if (name.equals("disabled")) {
                if (annotation.argument() != null) {
                    diagnostics.error(annotation.range(), "@disabled takes no value.");
                }
                disabled = true;
            } else if (name.equals("comment")) {
                String text = null;
                if (annotation.argument() instanceof Expr.StringLiteral string) {
                    text = string.plainText().orElse(null);
                }
                if (text != null) {
                    comment = text;
                } else {
                    diagnostics.error(annotation.range(),
                            "@comment needs a string, for example @comment(\"Turns on WiFi\").");
                }
            } else {
                diagnostics.error(annotation.range(),
                        "@" + name + " is not permitted on a statement. Use @disabled or @comment(\"...\").");
            }
        }
        if (!disabled && comment == null) {
            return ItemMeta.NONE;
        }
        return new ItemMeta(disabled, comment);
    }

    /**
     * The text of the doc comment right in front of a token, without the comment marks.
     * <pre>
     * /**
     *  * Turns on WiFi.
     *  *&#47;            gives "Turns on WiFi."
     * </pre>
     */
    private String docCommentBefore(Token token) {
        // The statement's first token is a few tokens back: search backwards for it.
        int tokenIndex = index;
        while (tokenIndex > 0 && tokens.get(tokenIndex) != token) {
            tokenIndex--;
        }
        String docComment = docComments.get(tokenIndex);
        if (docComment == null) {
            return null;
        }
        String body = docComment.substring(3, docComment.length() - 2); // without /** and */
        StringBuilder cleaned = new StringBuilder();
        for (String line : body.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("*")) {
                trimmed = trimmed.substring(1).strip();
            }
            if (!trimmed.isEmpty()) {
                if (!cleaned.isEmpty()) {
                    cleaned.append('\n');
                }
                cleaned.append(trimmed);
            }
        }
        return cleaned.isEmpty() ? null : cleaned.toString();
    }

    // ----- statements (the actions block) ------------------------------------------------

    /**
     * Statements up to the next closing brace (which is not consumed). A statement with a syntax
     * error is reported and left out; reading continues after it.
     */
    private List<Stmt> parseStatementList() {
        List<Stmt> statements = new ArrayList<>();
        while (!check(TokenType.RBRACE) && !check(TokenType.END_OF_FILE)) {
            int errorsBefore = syntaxErrors;
            try {
                Stmt statement = parseStatement();
                // An error inside the body of an if or loop was already reported by the inner
                // list. The whole if or loop is then left out too.
                if (syntaxErrors == errorsBefore) {
                    statements.add(statement);
                }
            } catch (SyntaxError e) {
                report(e);
                skipToStatementEnd();
            }
        }
        return List.copyOf(statements);
    }

    /** {@code { statements }}: the body of an if, a loop or an else. */
    private List<Stmt> parseBody() {
        expect(TokenType.LBRACE, "'{'");
        List<Stmt> statements = parseStatementList();
        expect(TokenType.RBRACE, "'}'");
        return statements;
    }

    /**
     * One statement, with the annotations in front of it. Looks at the first token to decide
     * which kind of statement it is.
     */
    private Stmt parseStatement() {
        Token start = current();
        ItemMeta meta = parseMeta(parseAnnotations(), start);
        TokenType type = current().type();
        if (type == TokenType.IF) {
            return parseIfStatement(start, meta);
        }
        if (type == TokenType.WHILE) {
            return parseWhileStatement(start, meta);
        }
        if (type == TokenType.DO) {
            return parseDoWhileStatement(start, meta);
        }
        if (type == TokenType.REPEAT) {
            return parseRepeatStatement(start, meta);
        }
        if (type == TokenType.FOR) {
            return parseForStatement(start, meta);
        }
        if (type == TokenType.BREAK) {
            advance();
            expectSemicolon();
            return new Stmt.Break(meta, span(start, previous()));
        }
        if (type == TokenType.CONTINUE) {
            advance();
            expectSemicolon();
            return new Stmt.Continue(meta, span(start, previous()));
        }
        if (type == TokenType.RETURN) {
            advance();
            expectSemicolon();
            return new Stmt.Return(meta, span(start, previous()));
        }
        if (type == TokenType.IDENT && peek(1).type() == TokenType.LPAREN) {
            return parseCallStatement(start, meta);
        }
        if (type == TokenType.IDENT) {
            return parseAssignment(start, meta);
        }
        throw error("a statement");
    }

    /**
     * <pre>
     * call statement:  call (when (condition))? ;
     * example:         setWifi(TURN_ON) when (enabled);
     * </pre>
     */
    private Stmt parseCallStatement(Token start, ItemMeta meta) {
        Expr.Call call = parseCall();
        Expr when = parseOptionalWhen();
        expectSemicolon();
        return new Stmt.CallStatement(call, when, meta, span(start, previous()));
    }

    /**
     * <pre>
     * assignment:  target op value ;     with op one of  =  +=  -=  *=  /=  %=
     *              target ++ ;   target -- ;
     * target:      name  or  name[key][key]...
     * example:     scores["bob"] += 1;
     * </pre>
     */
    private Stmt parseAssignment(Token start, ItemMeta meta) {
        Token name = expect(TokenType.IDENT, "a variable name");
        List<Expr> keys = new ArrayList<>();
        while (match(TokenType.LBRACKET)) {
            keys.add(parseExpression());
            expect(TokenType.RBRACKET, "']'");
        }
        Stmt.Target target = new Stmt.Target(name.text(), List.copyOf(keys), name.range(), span(name, previous()));

        Token operator = current();
        AssignOp op = AssignOp.fromSymbol(operator.text()).orElse(null);
        if (op == null || !isAssignOperator(operator.type())) {
            throw error("'=' or another assignment operator");
        }
        advance();
        Expr value = null;
        if (op != AssignOp.INCREMENT && op != AssignOp.DECREMENT) {
            value = parseExpression();
        }
        expectSemicolon();
        return new Stmt.Assignment(target, op, value, meta, span(start, previous()));
    }

    private static boolean isAssignOperator(TokenType type) {
        return type == TokenType.ASSIGN || type == TokenType.ADD_ASSIGN || type == TokenType.SUB_ASSIGN
                || type == TokenType.MUL_ASSIGN || type == TokenType.DIV_ASSIGN || type == TokenType.MOD_ASSIGN
                || type == TokenType.INCREMENT || type == TokenType.DECREMENT;
    }

    /**
     * <pre>
     * if (condition) { ... }  else if (condition) { ... }  else { ... }
     * </pre>
     * The range of the first branch is its condition; the range of an else-if branch runs from
     * {@code else} to its closing brace. The compiler uses these ranges in messages.
     */
    private Stmt parseIfStatement(Token start, ItemMeta meta) {
        List<Stmt.Branch> branches = new ArrayList<>();
        expect(TokenType.IF, "'if'");
        expect(TokenType.LPAREN, "'(' after 'if'");
        Token conditionStart = current();
        Expr condition = parseExpression();
        SourceRange conditionRange = span(conditionStart, previous());
        expect(TokenType.RPAREN, "')'");
        branches.add(new Stmt.Branch(condition, parseBody(), conditionRange));

        List<Stmt> elseBody = null;
        while (check(TokenType.ELSE)) {
            Token elseToken = advance();
            if (match(TokenType.IF)) {
                expect(TokenType.LPAREN, "'(' after 'if'");
                Expr elseIfCondition = parseExpression();
                expect(TokenType.RPAREN, "')'");
                List<Stmt> body = parseBody();
                branches.add(new Stmt.Branch(elseIfCondition, body, span(elseToken, previous())));
            } else {
                elseBody = parseBody();
                break;
            }
        }
        return new Stmt.If(List.copyOf(branches), elseBody, meta, span(start, previous()));
    }

    /** {@code while (condition) { ... }} */
    private Stmt parseWhileStatement(Token start, ItemMeta meta) {
        expect(TokenType.WHILE, "'while'");
        Expr condition = parseParenthesized("while");
        List<Stmt> body = parseBody();
        return new Stmt.While(condition, body, meta, span(start, previous()));
    }

    /** {@code do { ... } while (condition);} */
    private Stmt parseDoWhileStatement(Token start, ItemMeta meta) {
        expect(TokenType.DO, "'do'");
        List<Stmt> body = parseBody();
        expect(TokenType.WHILE, "'while' after the body of 'do'");
        Expr condition = parseParenthesized("while");
        expectSemicolon();
        return new Stmt.DoWhile(body, condition, meta, span(start, previous()));
    }

    /** {@code repeat (count) { ... }} or {@code repeat (duration) { ... }} */
    private Stmt parseRepeatStatement(Token start, ItemMeta meta) {
        expect(TokenType.REPEAT, "'repeat'");
        Expr count = parseParenthesized("repeat");
        List<Stmt> body = parseBody();
        return new Stmt.Repeat(count, body, meta, span(start, previous()));
    }

    /** {@code for (key, value : source) { ... }} */
    private Stmt parseForStatement(Token start, ItemMeta meta) {
        expect(TokenType.FOR, "'for'");
        expect(TokenType.LPAREN, "'(' after 'for'");
        Token key = expect(TokenType.IDENT, "a name for the key");
        expect(TokenType.COMMA, "','");
        Token value = expect(TokenType.IDENT, "a name for the value");
        expect(TokenType.COLON, "':'");
        Expr source = parseExpression();
        expect(TokenType.RPAREN, "')'");
        List<Stmt> body = parseBody();
        return new Stmt.For(key.text(), value.text(), source, body, meta, span(start, previous()));
    }

    /** {@code (expression)} after a keyword such as {@code while}. */
    private Expr parseParenthesized(String keyword) {
        expect(TokenType.LPAREN, "'(' after '" + keyword + "'");
        Expr expression = parseExpression();
        expect(TokenType.RPAREN, "')'");
        return expression;
    }

    /**
     * After a syntax error in a statement: skips to just after the next ';', or to the
     * next '}' that closes the block (that one is left for the block to read).
     * Braces in between are skipped as pairs, so a broken if statement is skipped as a whole.
     */
    private void skipToStatementEnd() {
        while (!check(TokenType.END_OF_FILE) && !check(TokenType.RBRACE)) {
            if (check(TokenType.LBRACE)) {
                skipBraces();
            } else if (advance().type() == TokenType.SEMI) {
                return;
            }
        }
    }

    /** Skips a {@code {...}} part, with the braces inside it. */
    private void skipBraces() {
        int depth = 0;
        do {
            Token token = advance();
            if (token.type() == TokenType.LBRACE) {
                depth++;
            } else if (token.type() == TokenType.RBRACE) {
                depth--;
            }
        } while (depth > 0 && !check(TokenType.END_OF_FILE));
    }

    // ----- calls -------------------------------------------------------------------------

    /**
     * <pre>
     * call:      name(arguments)
     * argument:  (name:)? value
     * example:   notify(title: "Hi", text: "Low battery",)     a last comma is allowed
     * </pre>
     */
    private Expr.Call parseCall() {
        Token name = expect(TokenType.IDENT, "a command name");
        expect(TokenType.LPAREN, "'('");
        List<Expr.Argument> arguments = parseArguments();
        expect(TokenType.RPAREN, "')'");
        return new Expr.Call(name.text(), arguments, name.range(), span(name, previous()));
    }

    /** The arguments between the parentheses of a call. The closing ')' is not consumed. */
    private List<Expr.Argument> parseArguments() {
        List<Expr.Argument> arguments = new ArrayList<>();
        while (!check(TokenType.RPAREN)) {
            Token start = current();
            String name = null;
            // "name:" in front of the value. Keywords may be argument names, e.g. "in: ...".
            if (isName(current()) && peek(1).type() == TokenType.COLON) {
                name = advance().text();
                advance(); // the colon
            }
            Expr value = parseExpression();
            arguments.add(new Expr.Argument(name, value, span(start, previous())));
            if (!match(TokenType.COMMA)) {
                break;
            }
        }
        return List.copyOf(arguments);
    }

    /** True for a name or a keyword. Keywords may be used as argument names and dict keys. */
    private static boolean isName(Token token) {
        return token.type() == TokenType.IDENT || token.type().isKeyword();
    }

    // ----- expressions, from the loosest operator to the tightest ------------------------

    /** Any expression, for example {@code count + 1 > 5 && enabled}. */
    private Expr parseExpression() {
        return parseOr();
    }

    /** {@code a || b} */
    private Expr parseOr() {
        Token start = current();
        Expr left = parseAnd();
        while (check(TokenType.OR)) {
            advance();
            Expr right = parseAnd();
            left = new Expr.Binary(Operator.OR, left, right, span(start, previous()));
        }
        return left;
    }

    /** {@code a && b} */
    private Expr parseAnd() {
        Token start = current();
        Expr left = parseEquality();
        while (check(TokenType.AND)) {
            advance();
            Expr right = parseEquality();
            left = new Expr.Binary(Operator.AND, left, right, span(start, previous()));
        }
        return left;
    }

    /** {@code a == b}, {@code a != b} */
    private Expr parseEquality() {
        Token start = current();
        Expr left = parseComparison();
        while (check(TokenType.EQ) || check(TokenType.NEQ)) {
            Operator operator = operatorOf(advance());
            Expr right = parseComparison();
            left = new Expr.Binary(operator, left, right, span(start, previous()));
        }
        return left;
    }

    /** {@code a < b}, {@code a > b}, {@code a <= b}, {@code a >= b} */
    private Expr parseComparison() {
        Token start = current();
        Expr left = parseAdditive();
        while (check(TokenType.LT) || check(TokenType.GT) || check(TokenType.LE) || check(TokenType.GE)) {
            Operator operator = operatorOf(advance());
            Expr right = parseAdditive();
            left = new Expr.Binary(operator, left, right, span(start, previous()));
        }
        return left;
    }

    /** {@code a + b}, {@code a - b} */
    private Expr parseAdditive() {
        Token start = current();
        Expr left = parseMultiplicative();
        while (check(TokenType.PLUS) || check(TokenType.MINUS)) {
            Operator operator = operatorOf(advance());
            Expr right = parseMultiplicative();
            left = new Expr.Binary(operator, left, right, span(start, previous()));
        }
        return left;
    }

    /** {@code a * b}, {@code a / b}, {@code a % b} */
    private Expr parseMultiplicative() {
        Token start = current();
        Expr left = parseUnary();
        while (check(TokenType.STAR) || check(TokenType.SLASH) || check(TokenType.PERCENT)) {
            Operator operator = operatorOf(advance());
            Expr right = parseUnary();
            left = new Expr.Binary(operator, left, right, span(start, previous()));
        }
        return left;
    }

    private static Operator operatorOf(Token token) {
        return Operator.fromSymbol(token.text()).orElseThrow();
    }

    /**
     * {@code !a}, {@code -a} and casts such as {@code (int) a}.
     * A minus in front of a number becomes part of the number: {@code -7} is one IntLiteral.
     */
    private Expr parseUnary() {
        Token start = current();
        if (match(TokenType.NOT)) {
            Expr operand = parseUnary();
            return new Expr.Not(operand, span(start, previous()));
        }
        if (match(TokenType.MINUS)) {
            Expr operand = parseUnary();
            SourceRange range = span(start, previous());
            if (operand instanceof Expr.IntLiteral number) {
                return new Expr.IntLiteral(-number.value(), range);
            }
            if (operand instanceof Expr.DecimalLiteral number) {
                return new Expr.DecimalLiteral(-number.value(), range);
            }
            return new Expr.Negate(operand, range);
        }
        boolean isCast = check(TokenType.LPAREN) && peek(1).type().isTypeName()
                && peek(2).type() == TokenType.RPAREN;
        if (isCast) {
            advance(); // (
            VarType type = VarType.fromKeyword(advance().text()).orElseThrow();
            advance(); // )
            Expr operand = parseUnary();
            return new Expr.Cast(type, operand, span(start, previous()));
        }
        return parsePostfix();
    }

    /** {@code a[index]} and method calls such as {@code text.contains("x")}. */
    private Expr parsePostfix() {
        Token start = current();
        Expr expression = parsePrimary();
        while (true) {
            if (match(TokenType.LBRACKET)) {
                Expr index = parseExpression();
                expect(TokenType.RBRACKET, "']'");
                expression = new Expr.Index(expression, index, span(start, previous()));
            } else if (match(TokenType.DOT)) {
                Token method = expect(TokenType.IDENT, "a method name after '.'");
                expect(TokenType.LPAREN, "'('");
                List<Expr.Argument> arguments = parseArguments();
                expect(TokenType.RPAREN, "')'");
                expression = new Expr.MethodCall(expression, method.text(), arguments, span(start, previous()));
            } else {
                return expression;
            }
        }
    }

    /**
     * The smallest expressions: values ({@code 42}, {@code "text"}, {@code 30s}, {@code #FF0000},
     * {@code true}, {@code null}), names, calls, {@code sys.battery}, {@code (expression)},
     * lists {@code [1, 2]} and dicts {@code {name: "Bob"}}.
     */
    private Expr parsePrimary() {
        Token token = current();
        TokenType type = token.type();
        if (type == TokenType.INT_LITERAL) {
            advance();
            return intLiteral(token);
        }
        if (type == TokenType.DECIMAL_LITERAL) {
            advance();
            return new Expr.DecimalLiteral(Double.parseDouble(token.text()), token.range());
        }
        if (type == TokenType.STRING_LITERAL) {
            advance();
            return readString(token);
        }
        if (type == TokenType.DURATION_LITERAL) {
            advance();
            return new Expr.DurationLiteral(durationMillis(token.text()), token.range());
        }
        if (type == TokenType.COLOR_LITERAL) {
            advance();
            return colorLiteral(token);
        }
        if (type == TokenType.TRUE || type == TokenType.FALSE) {
            advance();
            return new Expr.BoolLiteral(type == TokenType.TRUE, token.range());
        }
        if (type == TokenType.NULL) {
            advance();
            return new Expr.NullLiteral(token.range());
        }
        if (type == TokenType.IDENT && peek(1).type() == TokenType.LPAREN) {
            return parseCall();
        }
        if (type == TokenType.IDENT) {
            advance();
            return new Expr.Name(token.text(), token.range());
        }
        if (type == TokenType.SYS) {
            advance();
            expect(TokenType.DOT, "'.' after 'sys'");
            Token name = expect(TokenType.IDENT, "a system value name, for example sys.battery");
            return new Expr.SysValue(name.text(), span(token, name));
        }
        if (type == TokenType.LPAREN) {
            advance();
            Expr inner = parseExpression();
            expect(TokenType.RPAREN, "')'");
            return inner;
        }
        if (type == TokenType.LBRACKET) {
            return parseListLiteral();
        }
        if (type == TokenType.LBRACE) {
            return parseObjectLiteral();
        }
        throw error("a value");
    }

    /** {@code [a, b, c]}, a last comma is allowed. */
    private Expr parseListLiteral() {
        Token start = expect(TokenType.LBRACKET, "'['");
        List<Expr> elements = new ArrayList<>();
        while (!check(TokenType.RBRACKET)) {
            elements.add(parseExpression());
            if (!match(TokenType.COMMA)) {
                break;
            }
        }
        expect(TokenType.RBRACKET, "']'");
        return new Expr.ListLiteral(List.copyOf(elements), span(start, previous()));
    }

    /** {@code {key: value, "other key": value}}, a last comma is allowed. */
    private Expr parseObjectLiteral() {
        Token start = expect(TokenType.LBRACE, "'{'");
        List<Expr.ObjectEntry> entries = new ArrayList<>();
        while (!check(TokenType.RBRACE)) {
            Token keyToken = current();
            String key;
            if (keyToken.type() == TokenType.STRING_LITERAL) {
                advance();
                key = readString(keyToken).plainText().orElse(keyToken.text());
            } else if (isName(keyToken)) {
                advance();
                key = keyToken.text();
            } else {
                throw error("a key");
            }
            expect(TokenType.COLON, "':'");
            Expr value = parseExpression();
            entries.add(new Expr.ObjectEntry(key, value, keyToken.range()));
            if (!match(TokenType.COMMA)) {
                break;
            }
        }
        expect(TokenType.RBRACE, "'}'");
        return new Expr.ObjectLiteral(List.copyOf(entries), span(start, previous()));
    }

    // ----- literal values ----------------------------------------------------------------

    private Expr intLiteral(Token token) {
        try {
            return new Expr.IntLiteral(Long.parseLong(token.text()), token.range());
        } catch (NumberFormatException e) {
            diagnostics.error(token.range(), "The number " + token.text() + " is too large.");
            return new Expr.IntLiteral(0, token.range());
        }
    }

    /** The milliseconds of a duration such as {@code 1h30m} (5,400,000). */
    private static long durationMillis(String text) {
        long millis = 0;
        int i = 0;
        while (i < text.length()) {
            int digitsStart = i;
            while (Character.isDigit(text.charAt(i))) {
                i++;
            }
            long amount = Long.parseLong(text.substring(digitsStart, i));
            if (text.startsWith("ms", i)) {
                millis += amount;
                i += 2;
            } else {
                char unit = text.charAt(i);
                if (unit == 's') {
                    millis += amount * 1_000L;
                } else if (unit == 'm') {
                    millis += amount * 60_000L;
                } else {
                    millis += amount * 3_600_000L; // h
                }
                i++;
            }
        }
        return millis;
    }

    /** {@code #RRGGBB} or {@code #AARRGGBB}. Without an alpha part the color is fully opaque (FF). */
    private static Expr colorLiteral(Token token) {
        String hex = token.text().substring(1);
        if (hex.length() == 6) {
            hex = "FF" + hex;
        }
        int argb = (int) Long.parseLong(hex, 16);
        return new Expr.ColorLiteral(argb, token.text().toUpperCase(Locale.ROOT), token.range());
    }

    // ----- strings -----------------------------------------------------------------------

    /**
     * Reads the text of a string token: resolves escapes such as {@code \n} and splits the
     * text at each {@code ${...}} part. The code inside a {@code ${...}} part is parsed as an
     * expression. For example {@code "Hi ${name}!"} gives three parts: the text "Hi ", an
     * interpolation of the name {@code name}, and the text "!".
     */
    private Expr.StringLiteral readString(Token token) {
        String text = token.text();
        List<StringPart> parts = new ArrayList<>();
        StringBuilder pendingText = new StringBuilder();
        int end = text.length() - 1; // the closing quote
        int i = 1; // after the opening quote
        while (i < end) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < end) {
                char escaped = text.charAt(i + 1);
                if (escaped == '"' || escaped == '\\' || escaped == '$') {
                    pendingText.append(escaped);
                } else if (escaped == 'n') {
                    pendingText.append('\n');
                } else if (escaped == 't') {
                    pendingText.append('\t');
                } else if (escaped == '{') {
                    addText(parts, pendingText);
                    parts.add(new StringPart.EscapedBrace());
                } else {
                    diagnostics.error(rangeInside(token, i, 2),
                            "Unknown escape \\" + escaped + ". Use \\\", \\\\, \\n, \\t, \\$ or \\{.");
                }
                i += 2;
            } else if (c == '$' && i + 1 < end && text.charAt(i + 1) == '{') {
                int contentStart = i + 2;
                int close = findClosingBrace(text, contentStart);
                if (close < 0) {
                    diagnostics.error(rangeInside(token, i, 2), "This ${ has no closing }. Write \\${ for a literal ${.");
                    pendingText.append("${");
                    i = contentStart;
                } else {
                    if (text.substring(contentStart, close).isBlank()) {
                        diagnostics.error(rangeInside(token, i, close - i + 1), "Write a variable name inside ${ }.");
                    } else {
                        Expr expression = parseInterpolation(token, contentStart, close);
                        if (expression != null) {
                            addText(parts, pendingText);
                            parts.add(new StringPart.Interpolation(expression));
                        }
                    }
                    i = close + 1;
                }
            } else {
                pendingText.append(c);
                i++;
            }
        }
        addText(parts, pendingText);
        return new Expr.StringLiteral(List.copyOf(parts), token.range());
    }

    private static void addText(List<StringPart> parts, StringBuilder pendingText) {
        if (!pendingText.isEmpty()) {
            parts.add(new StringPart.Text(pendingText.toString()));
            pendingText.setLength(0);
        }
    }

    /** Finds the brace that closes a ${ part, or -1. Quotes inside the part are skipped. */
    private static int findClosingBrace(String text, int from) {
        boolean inQuotes = false;
        for (int i = from; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == '}' && !inQuotes) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Parses the code inside a {@code ${...}} part of a string with a new lexer and parser for
     * just that part. Its tokens keep their positions in the whole file, so errors point at
     * the right place.
     *
     * @return the expression, or null when it has a syntax error (which is then reported)
     */
    private Expr parseInterpolation(Token stringToken, int contentStart, int contentEnd) {
        // String tokens never span lines, so the line stays the same and only the column moves.
        Lexer lexer = new Lexer(source, stringToken.start() + contentStart, stringToken.start() + contentEnd,
                stringToken.line(), stringToken.column() + contentStart);
        Parser inner = new Parser(source, lexer.readAll(), diagnostics);
        inner.endName = "end of the ${ } part";
        try {
            Expr expression = inner.parseExpression();
            if (!inner.check(TokenType.END_OF_FILE)) {
                throw inner.error("the end of the ${ } part");
            }
            return expression;
        } catch (SyntaxError e) {
            inner.report(e);
            return null;
        }
    }

    /** The range of {@code length} characters at {@code index} inside a token's text. */
    private static SourceRange rangeInside(Token token, int index, int length) {
        int start = token.start() + index;
        return new SourceRange(start, start + length, token.line(), token.column() + index);
    }

    // ----- moving through the tokens -----------------------------------------------------

    private Token current() {
        return tokens.get(index);
    }

    /** The token {@code offset} places ahead. Past the end this is the END_OF_FILE token. */
    private Token peek(int offset) {
        int i = Math.min(index + offset, tokens.size() - 1);
        return tokens.get(i);
    }

    /** The last consumed token. */
    private Token previous() {
        return tokens.get(Math.max(index - 1, 0));
    }

    /** Consumes the current token and returns it. Never moves past END_OF_FILE. */
    private Token advance() {
        Token token = current();
        if (token.type() != TokenType.END_OF_FILE) {
            index++;
        }
        return token;
    }

    private boolean check(TokenType type) {
        return current().type() == type;
    }

    /** Consumes the current token if it has this type. */
    private boolean match(TokenType type) {
        if (check(type)) {
            advance();
            return true;
        }
        return false;
    }

    /**
     * Consumes a token of this type, or throws a syntax error.
     *
     * @param description what was expected, for the error message, for example {@code "';'"}
     */
    private Token expect(TokenType type, String description) {
        if (check(type)) {
            return advance();
        }
        throw error(description);
    }

    /**
     * Consumes the ';' at the end of a statement. A forgotten ';' at the end of a line is
     * reported, but reading simply goes on with the next line. Without this, the next line
     * would be skipped too, as part of the broken statement.
     */
    private void expectSemicolon() {
        if (check(TokenType.SEMI)) {
            advance();
        } else if (current().line() > previous().line() || check(TokenType.RBRACE)) {
            report(error("';'"));
        } else {
            throw error("';'");
        }
    }

    /** The range from the start of one token to the end of another. */
    private static SourceRange span(Token first, Token last) {
        if (last.end() < first.start()) {
            return first.range();
        }
        return new SourceRange(first.start(), last.end(), first.line(), first.column());
    }

    // ----- errors ------------------------------------------------------------------------

    /** A syntax error at the current token, which is not what was expected. */
    private SyntaxError error(String expected) {
        Token token = current();
        String message;
        if (token.type() == TokenType.UNTERMINATED_STRING) {
            message = "This string has no closing quote.";
        } else if (token.type() == TokenType.UNTERMINATED_COMMENT) {
            message = "This comment has no closing */.";
        } else if (token.type() == TokenType.ERROR_CHARACTER) {
            message = "Unexpected character '" + token.text() + "'.";
        } else if (token.type() == TokenType.END_OF_FILE) {
            message = "Unexpected " + endName + ". Expected " + expected + ".";
        } else {
            message = "Expected " + expected + " but found '" + token.text() + "'.";
        }
        return new SyntaxError(token, message);
    }

    private void report(SyntaxError error) {
        syntaxErrors++;
        int position = error.token.start();
        if (position != lastErrorPosition) {
            diagnostics.error(error.token.range(), error.getMessage());
            lastErrorPosition = position;
        }
    }

    /**
     * Thrown when the code does not follow the grammar. It is caught by the loops that read
     * the statements of a block, which report it and skip the broken statement.
     */
    static final class SyntaxError extends RuntimeException {

        private final Token token;

        SyntaxError(Token token, String message) {
            super(message, null, false, false); // no stack trace: this is not a program bug
            this.token = token;
        }
    }

    /**
     * The result of parsing one file.
     *
     * @param file        the syntax tree. It is present also when there are errors, but it then
     *                    misses the statements that had an error.
     * @param diagnostics the syntax errors
     */
    public record ParseResult(MacroFile file, List<Diagnostic> diagnostics) {

        public boolean hasErrors() {
            for (Diagnostic diagnostic : diagnostics) {
                if (diagnostic.isError()) {
                    return true;
                }
            }
            return false;
        }
    }
}
