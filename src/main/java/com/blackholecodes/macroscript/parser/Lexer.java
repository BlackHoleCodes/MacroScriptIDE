package com.blackholecodes.macroscript.parser;

import com.blackholecodes.macroscript.diagnostics.Diagnostics.SourceRange;

import java.util.ArrayList;
import java.util.List;

/**
 * The lexer: the first step of reading MacroScript. It splits source text into tokens, the
 * "words" of the language, so the {@link Parser} does not have to look at single characters.
 *
 * <p>For example, the text {@code setWifi(TURN_ON);} becomes five tokens:
 * <pre>
 * IDENT "setWifi"   LPAREN "("   IDENT "TURN_ON"   RPAREN ")"   SEMI ";"
 * </pre>
 *
 * <p>Every character of the text belongs to exactly one token. Spaces and comments are
 * tokens too (WHITESPACE, LINE_COMMENT, ...). The parser skips them, but the editor needs them
 * to colour every character. Text that is not valid MacroScript still becomes a token
 * (ERROR_CHARACTER, UNTERMINATED_STRING, ...), so the lexer never fails.
 *
 * <p>How it works: {@link #nextToken()} looks at the next character and calls the method that
 * reads that kind of token (a number, a string, a name...). Each of those methods moves
 * {@code position} forward past the characters of the token.
 *
 * <p>Also in this file: {@link TokenType} (the kinds of token, including the list of
 * keywords) and {@link Token}.
 */
public final class Lexer {

    private final String text;
    private final int end;
    private int position;
    private int line;
    private int column;

    /**
     * A lexer for part of a text, from {@code start} to {@code end}. Token positions are
     * positions in the whole text. The parser uses this to read the code inside a
     * {@code ${...}} part of a string with correct positions for error messages.
     */
    Lexer(String text, int start, int end, int line, int column) {
        this.text = text;
        this.position = start;
        this.end = end;
        this.line = line;
        this.column = column;
    }

    /** Splits a whole text into tokens. The last token is always END_OF_FILE. */
    public static List<Token> tokenize(String text) {
        return new Lexer(text, 0, text.length(), 1, 0).readAll();
    }

    /** The keywords of MacroScript, for example "if" and "while". */
    public static List<String> keywords() {
        List<String> keywords = new ArrayList<>();
        for (TokenType type : TokenType.values()) {
            if (type.isKeyword()) {
                keywords.add(type.text());
            }
        }
        return keywords;
    }

    List<Token> readAll() {
        List<Token> tokens = new ArrayList<>();
        while (position < end) {
            tokens.add(nextToken());
        }
        tokens.add(new Token(TokenType.END_OF_FILE, "", position, position, line, column));
        return tokens;
    }

    // ----- reading one token -------------------------------------------------------------

    private Token nextToken() {
        int startPosition = position;
        int startLine = line;
        int startColumn = column;
        TokenType type = readToken();
        String tokenText = text.substring(startPosition, position);
        return new Token(type, tokenText, startPosition, position, startLine, startColumn);
    }

    /** Reads one token and returns its type. */
    private TokenType readToken() {
        char c = peek(0);
        if (isWhitespace(c)) {
            while (position < end && isWhitespace(peek(0))) {
                advance();
            }
            return TokenType.WHITESPACE;
        }
        if (c == '/' && peek(1) == '/') {
            while (position < end && peek(0) != '\n' && peek(0) != '\r') {
                advance();
            }
            return TokenType.LINE_COMMENT;
        }
        if (c == '/' && peek(1) == '*') {
            return readBlockComment();
        }
        if (c == '"') {
            return readString();
        }
        if (isDigit(c)) {
            return readNumber();
        }
        if (isNameStart(c)) {
            String name = readName();
            TokenType keyword = TokenType.keyword(name);
            return keyword != null ? keyword : TokenType.IDENT;
        }
        if (c == '@' && isNameStart(peek(1))) {
            advance();
            readName();
            return TokenType.ANNOTATION;
        }
        if (c == '#') {
            return readColor();
        }
        return readSymbol();
    }

    /** A comment from slash-star to star-slash. A doc comment starts with slash-star-star. */
    private TokenType readBlockComment() {
        int close = text.indexOf("*/", position + 2);
        if (close < 0 || close + 2 > end) {
            advanceTo(end);
            return TokenType.UNTERMINATED_COMMENT;
        }
        int start = position;
        advanceTo(close + 2);
        // "/**/" is an empty plain comment, not a doc comment.
        boolean isDoc = text.startsWith("/**", start) && position - start > 4;
        return isDoc ? TokenType.DOC_COMMENT : TokenType.BLOCK_COMMENT;
    }

    /**
     * A string in double quotes. A {@code ${...}} part is read as a whole, because it can hold
     * quotes of its own: {@code "${d["key"]}"} is one string. A string must end on its line.
     */
    private TokenType readString() {
        advance(); // the opening quote
        while (position < end) {
            char c = peek(0);
            if (c == '"') {
                advance();
                return TokenType.STRING_LITERAL;
            }
            if (c == '\n' || c == '\r') {
                break;
            }
            if (c == '\\') {
                advance();
                if (position < end && peek(0) != '\n' && peek(0) != '\r') {
                    advance();
                }
            } else if (c == '$' && peek(1) == '{' && interpolationEnd() > 0) {
                advanceTo(interpolationEnd());
            } else {
                advance();
            }
        }
        return TokenType.UNTERMINATED_STRING;
    }

    /**
     * When {@code position} is at the "$" of a complete {@code ${...}} part, the position just
     * after its closing brace. Otherwise -1, and the "$" is read as a plain character.
     */
    private int interpolationEnd() {
        int i = position + 2;
        boolean inQuotes = false;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                return -1;
            }
            if (inQuotes && c == '\\') {
                i += 2;
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == '}' && !inQuotes) {
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    /**
     * A number: an int ({@code 42}), a decimal ({@code 1.5}) or a duration ({@code 30s},
     * {@code 500ms}, {@code 1h30m}).
     */
    private TokenType readNumber() {
        readDigits();
        if (unitLength() > 0) {
            // A duration: one or more parts of digits followed by a unit.
            while (true) {
                advanceTo(position + unitLength());
                if (!isDigit(peek(0))) {
                    return TokenType.DURATION_LITERAL;
                }
                int digitsStart = position;
                int savedLine = line;
                int savedColumn = column;
                readDigits();
                if (unitLength() == 0) {
                    // Digits with no unit after them are a number of their own: go back.
                    position = digitsStart;
                    line = savedLine;
                    column = savedColumn;
                    return TokenType.DURATION_LITERAL;
                }
            }
        }
        if (peek(0) == '.' && isDigit(peek(1))) {
            advance();
            readDigits();
            return TokenType.DECIMAL_LITERAL;
        }
        return TokenType.INT_LITERAL;
    }

    /** The length of the duration unit at {@code position} (ms, s, m or h), or 0 when there is none. */
    private int unitLength() {
        if (peek(0) == 'm' && peek(1) == 's') {
            return 2;
        }
        char c = peek(0);
        return c == 's' || c == 'm' || c == 'h' ? 1 : 0;
    }

    /** A color: {@code #} and 6 or 8 hex digits, for example {@code #FF0000} or {@code #80FF0000}. */
    private TokenType readColor() {
        int hexDigits = 0;
        while (hexDigits < 8 && isHexDigit(peek(1 + hexDigits))) {
            hexDigits++;
        }
        if (hexDigits >= 6) {
            int length = hexDigits == 8 ? 8 : 6;
            advanceTo(position + 1 + length);
            return TokenType.COLOR_LITERAL;
        }
        advance();
        return TokenType.ERROR_CHARACTER;
    }

    /** An operator or punctuation, such as {@code +=} or {@code ;}. Two-character ones are tried first. */
    private TokenType readSymbol() {
        if (position + 2 <= end) {
            TokenType two = TokenType.symbol(text.substring(position, position + 2));
            if (two != null) {
                advanceTo(position + 2);
                return two;
            }
        }
        TokenType one = TokenType.symbol(text.substring(position, position + 1));
        advance();
        return one != null ? one : TokenType.ERROR_CHARACTER;
    }

    private String readName() {
        int start = position;
        while (position < end && isNamePart(peek(0))) {
            advance();
        }
        return text.substring(start, position);
    }

    private void readDigits() {
        while (position < end && isDigit(peek(0))) {
            advance();
        }
    }

    // ----- moving through the text -------------------------------------------------------

    /** The character {@code offset} places ahead, or 0 past the end. */
    private char peek(int offset) {
        int index = position + offset;
        return index < end ? text.charAt(index) : 0;
    }

    /** Moves one character forward, keeping the line and column up to date. */
    private void advance() {
        if (text.charAt(position) == '\n') {
            line++;
            column = 0;
        } else {
            column++;
        }
        position++;
    }

    private void advanceTo(int target) {
        while (position < target) {
            advance();
        }
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f';
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isNameStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isNamePart(char c) {
        return isNameStart(c) || isDigit(c);
    }

    // ----- token types and tokens --------------------------------------------------------

    /**
     * The kinds of token. A kind with fixed text (a keyword or a symbol) has that text;
     * the others (names, numbers, strings, comments) have none.
     *
     * <p>The keywords listed here are the only list of keywords in the program. The editor
     * colours them, and a test checks them against the mapping file's reserved words.
     */
    public enum TokenType {
        // Keywords.
        VARIABLES("variables"), TRIGGERS("triggers"), CONSTRAINTS("constraints"), ACTIONS("actions"),
        IF("if"), ELSE("else"), WHILE("while"), DO("do"), REPEAT("repeat"), FOR("for"),
        BREAK("break"), CONTINUE("continue"), RETURN("return"),
        TRUE("true"), FALSE("false"), NULL("null"), AS("as"), WHEN("when"),
        GLOBAL("global"), SECURE("secure"), IN("in"), OUT("out"),
        BOOL("bool"), INT("int"), STRING("string"), DECIMAL("decimal"), DICT("dict"), ARRAY("array"),
        COLOR("color"), SYS("sys"),

        // Names and values.
        IDENT(null), ANNOTATION(null), INT_LITERAL(null), DECIMAL_LITERAL(null), DURATION_LITERAL(null),
        COLOR_LITERAL(null), STRING_LITERAL(null),

        // Punctuation.
        LPAREN("("), RPAREN(")"), LBRACE("{"), RBRACE("}"), LBRACKET("["), RBRACKET("]"),
        SEMI(";"), COMMA(","), DOT("."), COLON(":"),

        // Operators.
        ASSIGN("="), ADD_ASSIGN("+="), SUB_ASSIGN("-="), MUL_ASSIGN("*="), DIV_ASSIGN("/="), MOD_ASSIGN("%="),
        INCREMENT("++"), DECREMENT("--"),
        EQ("=="), NEQ("!="), LE("<="), GE(">="), LT("<"), GT(">"), AND("&&"), OR("||"), NOT("!"),
        PLUS("+"), MINUS("-"), STAR("*"), SLASH("/"), PERCENT("%"),

        // Text the parser skips: spaces and comments.
        WHITESPACE(null), LINE_COMMENT(null), BLOCK_COMMENT(null), DOC_COMMENT(null),

        // Text that is not valid MacroScript. The parser reports these.
        UNTERMINATED_STRING(null), UNTERMINATED_COMMENT(null), ERROR_CHARACTER(null),

        /** The end of the text. Always the last token. */
        END_OF_FILE(null);

        private final String text;

        TokenType(String text) {
            this.text = text;
        }

        /** The fixed text of a keyword or symbol, or null. */
        public String text() {
            return text;
        }

        public boolean isKeyword() {
            return text != null && Character.isLetter(text.charAt(0));
        }

        /** True for the variable types: bool, int, string, decimal, dict, array, color. */
        public boolean isTypeName() {
            return this == BOOL || this == INT || this == STRING || this == DECIMAL
                    || this == DICT || this == ARRAY || this == COLOR;
        }

        /** The keyword with this text, or null when the text is not a keyword. */
        static TokenType keyword(String word) {
            for (TokenType type : values()) {
                if (type.isKeyword() && type.text.equals(word)) {
                    return type;
                }
            }
            return null;
        }

        /** The punctuation or operator with this text, or null. */
        static TokenType symbol(String symbolText) {
            for (TokenType type : values()) {
                if (type.text != null && !type.isKeyword() && type.text.equals(symbolText)) {
                    return type;
                }
            }
            return null;
        }
    }

    /**
     * One token.
     *
     * @param type   what kind of token it is
     * @param text   the exact source text of the token
     * @param start  the position of its first character in the text (0-based)
     * @param end    the position after its last character
     * @param line   the line it starts on (1-based)
     * @param column the column it starts at (0-based)
     */
    public record Token(TokenType type, String text, int start, int end, int line, int column) {

        /** The place of the token in the source, for error messages. */
        public SourceRange range() {
            return new SourceRange(start, end, line, column);
        }
    }
}
