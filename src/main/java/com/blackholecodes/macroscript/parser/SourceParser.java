package com.blackholecodes.macroscript.parser;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.Diagnostic;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.util.List;

/**
 * Parses MacroScript source text into a {@link MacroFile}.
 *
 * <p>This is the only class outside this package that the rest of the program needs for
 * parsing. It hides the ANTLR classes.
 *
 * <p>Also in this file: {@link ParseResult}, {@link SourceOrigin}, {@link SyntaxErrorListener}.
 */
public final class SourceParser {

    private SourceParser() {
    }

    /** Parses a whole {@code .ms} file. */
    public static ParseResult parse(String source) {
        Diagnostics diagnostics = new Diagnostics();
        MacroFile file = parseFile(source, diagnostics);
        return new ParseResult(file, diagnostics.all());
    }

    static MacroFile parseFile(String source, Diagnostics diagnostics) {
        SyntaxErrorListener errors = new SyntaxErrorListener(diagnostics, SourceOrigin.FILE_START);
        MacroScriptLexer lexer = new MacroScriptLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errors);
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        MacroScriptParser parser = new MacroScriptParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(errors);
        MacroScriptParser.FileContext tree = parser.file();
        return new AstBuilder(tokens, diagnostics, SourceOrigin.FILE_START).buildFile(tree);
    }

    /**
     * Parses the text of one {@code ${...}} part.
     *
     * @return the expression, or null when the text has a syntax error
     */
    static Expr parseInterpolation(String text, SourceOrigin origin, Diagnostics diagnostics) {
        Diagnostics local = new Diagnostics();
        SyntaxErrorListener errors = new SyntaxErrorListener(local, origin);
        MacroScriptLexer lexer = new MacroScriptLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errors);
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        MacroScriptParser parser = new MacroScriptParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(errors);
        MacroScriptParser.InterpolationContext tree = parser.interpolation();
        diagnostics.addAll(local.all());
        if (local.hasErrors()) {
            return null;
        }
        return new AstBuilder(tokens, diagnostics, origin).buildExpression(tree.expression());
    }

    /**
     * The result of parsing one file.
     *
     * @param file        the syntax tree. It is present also when there are errors, but it can
     *                    then miss the statements that did not parse.
     * @param diagnostics the syntax errors
     */
    public record ParseResult(MacroFile file, List<Diagnostic> diagnostics) {

        public boolean hasErrors() {
            return diagnostics.stream().anyMatch(Diagnostic::isError);
        }
    }

    /**
     * Where a piece of parsed text starts in the file. Text inside {@code ${...}} is parsed on
     * its own, so its positions must be moved to the place of the string in the file.
     */
    record SourceOrigin(int offset, int line, int column) {

        static final SourceOrigin FILE_START = new SourceOrigin(0, 1, 0);

        SourceRange range(Token start, Token stop) {
            Token last = stop == null || stop.getStopIndex() < start.getStartIndex() ? start : stop;
            int tokenLine = start.getLine();
            return new SourceRange(
                    offset + start.getStartIndex(),
                    offset + last.getStopIndex() + 1,
                    line + tokenLine - 1,
                    tokenLine == 1 ? column + start.getCharPositionInLine() : start.getCharPositionInLine());
        }

        SourceRange range(Token token) {
            return range(token, token);
        }

        /** The position of a character inside the text of a token. Tokens never span lines here. */
        SourceOrigin inside(Token token, int charIndex) {
            SourceRange tokenRange = range(token);
            return new SourceOrigin(tokenRange.start() + charIndex, tokenRange.line(), tokenRange.column() + charIndex);
        }
    }

    /** Turns ANTLR syntax errors into diagnostics with messages a user can act on. */
    static final class SyntaxErrorListener extends BaseErrorListener {

        private final Diagnostics diagnostics;
        private final SourceOrigin origin;

        SyntaxErrorListener(Diagnostics diagnostics, SourceOrigin origin) {
            this.diagnostics = diagnostics;
            this.origin = origin;
        }

        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
                                String message, RecognitionException e) {
            if (offendingSymbol instanceof Token token) {
                diagnostics.error(origin.range(token), describe(token, message));
            } else {
                int offset = origin.offset();
                diagnostics.error(new SourceRange(offset, offset + 1, origin.line() + line - 1, charPositionInLine), message);
            }
        }

        private static String describe(Token token, String antlrMessage) {
            return switch (token.getType()) {
                case MacroScriptLexer.UNTERMINATED_STRING -> "This string has no closing quote.";
                case MacroScriptLexer.UNTERMINATED_COMMENT -> "This comment has no closing */.";
                case MacroScriptLexer.ERROR_CHARACTER -> "Unexpected character '" + token.getText() + "'.";
                case Token.EOF -> "Unexpected end of file. " + capitalize(antlrMessage.replace("<EOF>", "end of file"));
                default -> capitalize(antlrMessage) + ".";
            };
        }

        private static String capitalize(String text) {
            return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
    }
}
