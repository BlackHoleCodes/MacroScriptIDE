package com.blackholecodes.macroscript.ide.editor;

import com.blackholecodes.macroscript.parser.MacroScriptLexer;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Vocabulary;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMaker;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.Style;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.Theme;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenMap;
import org.fife.ui.rsyntaxtextarea.folding.CurlyFoldParser;
import org.fife.ui.rsyntaxtextarea.folding.FoldParserManager;

import javax.swing.text.Segment;
import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Colours MacroScript code in the editor. Each line is split into tokens by the lexer that
 * ANTLR generates from the grammar, so the colouring always matches the language.
 *
 * <p>RSyntaxTextArea asks for one line at a time. A block comment that is still open at the
 * end of a line is continued on the next line through {@code initialTokenType}.
 *
 * <p>Also in this file: {@link Keywords}, {@link MacroScriptLanguage}, {@link EditorTheme}.
 */
public final class MacroScriptTokenMaker extends AbstractTokenMaker {

    /** RSyntaxTextArea token types used for the parts of MacroScript that have no type of their own. */
    static final int CONSTANT = Token.PREPROCESSOR;
    static final int INTERPOLATION = Token.VARIABLE;

    @Override
    public TokenMap getWordsToHighlight() {
        // Keywords are found by the lexer, not by a word list.
        return new TokenMap();
    }

    @Override
    public Token getTokenList(Segment text, int initialTokenType, int startOffset) {
        resetTokenList();
        char[] array = text.array;
        int lineStart = text.offset;
        int lineEnd = text.offset + text.count;
        int position = lineStart;

        // Continue a block comment from the line before.
        if (initialTokenType == Token.COMMENT_MULTILINE || initialTokenType == Token.COMMENT_DOCUMENTATION) {
            int close = indexOf(array, position, lineEnd, "*/");
            if (close < 0) {
                addToken(array, position, lineEnd - 1, initialTokenType, startOffset);
                return firstToken;
            }
            addToken(array, position, close + 1, initialTokenType, startOffset);
            position = close + 2;
        }

        boolean openComment = false;
        if (position < lineEnd) {
            openComment = addLexerTokens(array, position, lineEnd, startOffset + (position - lineStart));
        }
        if (!openComment) {
            addNullToken();
        }
        return firstToken;
    }

    /**
     * Lexes {@code array[from, to)} and adds its tokens.
     *
     * @return true when the line ends inside a block comment
     */
    private boolean addLexerTokens(char[] array, int from, int to, int documentOffset) {
        MacroScriptLexer lexer = new MacroScriptLexer(CharStreams.fromString(new String(array, from, to - from)));
        lexer.removeErrorListeners();
        List<org.antlr.v4.runtime.Token> tokens = new ArrayList<>(lexer.getAllTokens());
        boolean openComment = false;
        for (int i = 0; i < tokens.size(); i++) {
            org.antlr.v4.runtime.Token token = tokens.get(i);
            int start = from + token.getStartIndex();
            int end = from + token.getStopIndex();
            int offset = documentOffset + token.getStartIndex();
            int type = token.getType();
            if (type == MacroScriptLexer.STRING_LITERAL || type == MacroScriptLexer.UNTERMINATED_STRING) {
                addStringTokens(array, start, end, offset, type == MacroScriptLexer.STRING_LITERAL
                        ? Token.LITERAL_STRING_DOUBLE_QUOTE : Token.ERROR_STRING_DOUBLE);
                continue;
            }
            if (type == MacroScriptLexer.UNTERMINATED_COMMENT) {
                openComment = true;
            }
            addToken(array, start, end, tokenTypeOf(token, tokens, i), offset);
        }
        return openComment;
    }

    /** Maps one lexer token to an RSyntaxTextArea token type. */
    private static int tokenTypeOf(org.antlr.v4.runtime.Token token, List<org.antlr.v4.runtime.Token> tokens, int index) {
        int type = token.getType();
        if (Keywords.isKeywordToken(type)) {
            return switch (type) {
                case MacroScriptLexer.TRUE, MacroScriptLexer.FALSE, MacroScriptLexer.NULL -> Token.LITERAL_BOOLEAN;
                default -> Token.RESERVED_WORD;
            };
        }
        return switch (type) {
            case MacroScriptLexer.IDENT -> identifierType(token, tokens, index);
            case MacroScriptLexer.ANNOTATION -> Token.ANNOTATION;
            case MacroScriptLexer.INT_LITERAL, MacroScriptLexer.DURATION_LITERAL -> Token.LITERAL_NUMBER_DECIMAL_INT;
            case MacroScriptLexer.DECIMAL_LITERAL -> Token.LITERAL_NUMBER_FLOAT;
            case MacroScriptLexer.COLOR_LITERAL -> Token.LITERAL_NUMBER_HEXADECIMAL;
            case MacroScriptLexer.LINE_COMMENT -> Token.COMMENT_EOL;
            case MacroScriptLexer.BLOCK_COMMENT -> Token.COMMENT_MULTILINE;
            case MacroScriptLexer.DOC_COMMENT -> Token.COMMENT_DOCUMENTATION;
            case MacroScriptLexer.UNTERMINATED_COMMENT -> token.getText().startsWith("/**")
                    ? Token.COMMENT_DOCUMENTATION : Token.COMMENT_MULTILINE;
            case MacroScriptLexer.WHITESPACE -> Token.WHITESPACE;
            case MacroScriptLexer.LPAREN, MacroScriptLexer.RPAREN, MacroScriptLexer.LBRACE, MacroScriptLexer.RBRACE,
                 MacroScriptLexer.LBRACKET, MacroScriptLexer.RBRACKET -> Token.SEPARATOR;
            case MacroScriptLexer.ERROR_CHARACTER -> Token.ERROR_CHAR;
            default -> Token.OPERATOR;
        };
    }

    /** A name followed by '(' is a call. An UPPER_CASE name is a constant. */
    private static int identifierType(org.antlr.v4.runtime.Token token, List<org.antlr.v4.runtime.Token> tokens, int index) {
        for (int next = index + 1; next < tokens.size(); next++) {
            int nextType = tokens.get(next).getType();
            if (nextType != MacroScriptLexer.WHITESPACE) {
                if (nextType == MacroScriptLexer.LPAREN) {
                    return Token.FUNCTION;
                }
                break;
            }
        }
        String text = token.getText();
        boolean upperCase = text.chars().anyMatch(Character::isLetter) && text.equals(text.toUpperCase(java.util.Locale.ROOT));
        return upperCase ? CONSTANT : Token.IDENTIFIER;
    }

    /** Adds a string token, with each ${...} part as a token of its own. */
    private void addStringTokens(char[] array, int start, int end, int offset, int stringType) {
        int partStart = start;
        int i = start;
        while (i <= end) {
            if (array[i] == '\\') {
                i += 2;
            } else if (array[i] == '$' && i + 1 <= end && array[i + 1] == '{') {
                int close = closingBrace(array, i + 2, end);
                if (close < 0) {
                    break;
                }
                if (i > partStart) {
                    addToken(array, partStart, i - 1, stringType, offset + (partStart - start));
                }
                addToken(array, i, close, INTERPOLATION, offset + (i - start));
                i = close + 1;
                partStart = i;
            } else {
                i++;
            }
        }
        if (partStart <= end) {
            addToken(array, partStart, end, stringType, offset + (partStart - start));
        }
    }

    private static int closingBrace(char[] array, int from, int end) {
        boolean inQuotes = false;
        for (int i = from; i <= end; i++) {
            if (array[i] == '"') {
                inQuotes = !inQuotes;
            } else if (array[i] == '}' && !inQuotes) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOf(char[] array, int from, int to, String text) {
        outer:
        for (int i = from; i <= to - text.length(); i++) {
            for (int j = 0; j < text.length(); j++) {
                if (array[i + j] != text.charAt(j)) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    @Override
    public String[] getLineCommentStartAndEnd(int languageIndex) {
        return new String[] {"//", null};
    }

    @Override
    public boolean getCurlyBracesDenoteCodeBlocks(int languageIndex) {
        return true;
    }

    @Override
    public boolean getMarkOccurrencesOfTokenType(int type) {
        return type == Token.IDENTIFIER || type == Token.FUNCTION;
    }

    @Override
    public boolean getShouldIndentNextLineAfter(Token token) {
        if (token != null && token.length() == 1) {
            char c = token.charAt(0);
            return c == '{' || c == '(';
        }
        return false;
    }

    /**
     * The keywords of MacroScript, read from the lexer that ANTLR generates from the grammar.
     * The grammar is the only list of keywords, so the editor and the compiler cannot disagree.
     */
    public static final class Keywords {

        private static final Map<String, Integer> KEYWORDS = readKeywords();

        private Keywords() {
        }

        /** Every keyword, in grammar order. */
        public static Set<String> all() {
            return KEYWORDS.keySet();
        }

        /** True when the lexer token type is a keyword. */
        public static boolean isKeywordToken(int tokenType) {
            return KEYWORDS.containsValue(tokenType);
        }

        /** A keyword is a token whose text in the grammar is a fixed lower-case word, such as 'if'. */
        private static Map<String, Integer> readKeywords() {
            Vocabulary vocabulary = MacroScriptLexer.VOCABULARY;
            Map<String, Integer> keywords = new LinkedHashMap<>();
            for (int type = 1; type <= vocabulary.getMaxTokenType(); type++) {
                String literal = vocabulary.getLiteralName(type);
                if (literal != null && literal.matches("'[a-z]+'")) {
                    keywords.put(literal.substring(1, literal.length() - 1), type);
                }
            }
            return Collections.unmodifiableMap(keywords);
        }
    }

    /** Registers MacroScript with RSyntaxTextArea: colouring and code folding. */
    public static final class MacroScriptLanguage {

        /** The syntax style name that editors use for MacroScript. */
        public static final String SYNTAX_STYLE = "text/macroscript";

        private static boolean registered;

        private MacroScriptLanguage() {
        }

        /** Registers the language once. Call it before the first editor is created. */
        public static synchronized void register() {
            if (registered) {
                return;
            }
            AbstractTokenMakerFactory factory = (AbstractTokenMakerFactory) TokenMakerFactory.getDefaultInstance();
            factory.putMapping(SYNTAX_STYLE, MacroScriptTokenMaker.class.getName());
            FoldParserManager.get().addFoldParserMapping(SYNTAX_STYLE, new CurlyFoldParser());
            registered = true;
        }
    }

    /**
     * The editor colours, close to IntelliJ IDEA's light and Darcula schemes. The base theme
     * comes with RSyntaxTextArea; the token colours are set here.
     */
    public enum EditorTheme {

        LIGHT("/org/fife/ui/rsyntaxtextarea/themes/idea.xml",
                new Palette(0x0033B3, 0x067D17, 0x0037A6, 0x1750EB, 0x9E880D, 0x871094, 0x00627A, 0x8C8C8C, 0x8C8C8C, 0x080808)),
        DARK("/org/fife/ui/rsyntaxtextarea/themes/dark.xml",
                new Palette(0xCC7832, 0x6A8759, 0xCC7832, 0x6897BB, 0xBBB529, 0x9876AA, 0xFFC66D, 0x808080, 0x629755, 0xA9B7C6));

        /** The colours of the token groups. */
        private record Palette(int keyword, int string, int interpolation, int number, int annotation, int constant,
                               int function, int comment, int docComment, int text) {
        }

        private final String baseTheme;
        private final Palette palette;

        EditorTheme(String baseTheme, Palette palette) {
            this.baseTheme = baseTheme;
            this.palette = palette;
        }

        public void applyTo(RSyntaxTextArea textArea) {
            Font font = textArea.getFont();
            try (InputStream in = EditorTheme.class.getResourceAsStream(baseTheme)) {
                Theme.load(in).apply(textArea);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not load the editor theme " + baseTheme, e);
            }
            textArea.setFont(font);

            SyntaxScheme scheme = textArea.getSyntaxScheme();
            Font plain = font.deriveFont(Font.PLAIN);
            Font bold = font.deriveFont(Font.BOLD);
            Font italic = font.deriveFont(Font.ITALIC);
            set(scheme, Token.RESERVED_WORD, palette.keyword, bold);
            set(scheme, Token.LITERAL_BOOLEAN, palette.keyword, bold);
            set(scheme, Token.LITERAL_STRING_DOUBLE_QUOTE, palette.string, plain);
            set(scheme, MacroScriptTokenMaker.INTERPOLATION, palette.interpolation, bold);
            set(scheme, Token.LITERAL_NUMBER_DECIMAL_INT, palette.number, plain);
            set(scheme, Token.LITERAL_NUMBER_FLOAT, palette.number, plain);
            set(scheme, Token.LITERAL_NUMBER_HEXADECIMAL, palette.number, plain);
            set(scheme, Token.ANNOTATION, palette.annotation, plain);
            set(scheme, MacroScriptTokenMaker.CONSTANT, palette.constant, italic);
            set(scheme, Token.FUNCTION, palette.function, plain);
            set(scheme, Token.COMMENT_EOL, palette.comment, italic);
            set(scheme, Token.COMMENT_MULTILINE, palette.comment, italic);
            set(scheme, Token.COMMENT_DOCUMENTATION, palette.docComment, italic);
            set(scheme, Token.IDENTIFIER, palette.text, plain);
            set(scheme, Token.OPERATOR, palette.text, plain);
            set(scheme, Token.SEPARATOR, palette.text, plain);
            textArea.revalidate();
            textArea.repaint();
        }

        private static void set(SyntaxScheme scheme, int tokenType, int rgb, Font font) {
            Style style = scheme.getStyle(tokenType);
            style.foreground = new Color(rgb);
            style.font = font;
            style.background = null;
        }
    }
}
