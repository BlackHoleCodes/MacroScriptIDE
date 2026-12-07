package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.Log;
import com.blackholecodes.macroscript.compiler.Compiler.CompileResult;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.Diagnostic;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import com.blackholecodes.macroscript.ide.editor.MacroScriptTokenMaker.EditorTheme;
import com.blackholecodes.macroscript.ide.editor.MacroScriptTokenMaker.MacroScriptLanguage;
import com.blackholecodes.macroscript.mapping.CommandSpec.CommandCategory;
import com.blackholecodes.macroscript.mapping.CommandSpec;
import com.blackholecodes.macroscript.mapping.Mapping.SystemValue;
import com.blackholecodes.macroscript.mapping.Mapping;
import com.blackholecodes.macroscript.mapping.ParamSpec;
import com.blackholecodes.macroscript.parser.Lexer;
import com.formdev.flatlaf.FlatClientProperties;
import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.CompletionProvider;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.fife.ui.rsyntaxtextarea.ErrorStrip;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.parser.AbstractParser;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParseResult;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParserNotice;
import org.fife.ui.rsyntaxtextarea.parser.ParseResult;
import org.fife.ui.rsyntaxtextarea.parser.ParserNotice;
import org.fife.ui.rtextarea.RTextScrollPane;

import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

/**
 * The editor tabs. Each open file has one tab with an RSyntaxTextArea editor; a tab can be
 * closed with its close button.
 *
 * <p>While you type, each editor compiles its text in the background (see
 * {@link DiagnosticsParser}) and underlines the errors and warnings, the same ones that a build
 * would report. Ctrl+Space offers commands, keywords and annotations (see
 * {@link CompletionSetup}); the keywords come from the
 * {@link com.blackholecodes.macroscript.parser.Lexer}.
 *
 * <p>Also in this file: {@link EditorTab}, {@link EditorServices}, {@link DiagnosticsParser},
 * {@link CompletionSetup}.
 */
final class EditorTabs extends JTabbedPane {

    private final EditorServices services;
    private final Predicate<EditorTab> confirmClose;

    /**
     * @param confirmClose asks what to do with unsaved changes; false keeps the tab open
     */
    EditorTabs(EditorServices services, Predicate<EditorTab> confirmClose) {
        this.services = services;
        this.confirmClose = confirmClose;
        setTabLayoutPolicy(SCROLL_TAB_LAYOUT);
        putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, true);
        putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_TOOLTIPTEXT, "Close");
        putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_CALLBACK, (IntConsumer) index -> close(tabAt(index)));
    }

    /** Opens a file, or selects its tab when it is already open. */
    EditorTab open(Path file) throws IOException {
        Path normalized = file.toAbsolutePath().normalize();
        Optional<EditorTab> existing = find(normalized);
        if (existing.isPresent()) {
            setSelectedComponent(existing.get());
            return existing.get();
        }
        return add(new EditorTab(normalized, Files.readString(normalized), services));
    }

    /** Opens an empty tab for a file that is not saved yet. */
    EditorTab openUntitled(String text) {
        return add(new EditorTab(null, text, services));
    }

    private EditorTab add(EditorTab tab) {
        addTab(tab.title(), tab);
        int index = indexOfComponent(tab);
        setToolTipTextAt(index, tab.file() == null ? "Not saved yet" : tab.file().toString());
        setSelectedIndex(index);
        tab.textArea().requestFocusInWindow();
        return tab;
    }

    Optional<EditorTab> current() {
        return getSelectedComponent() instanceof EditorTab tab ? Optional.of(tab) : Optional.empty();
    }

    Optional<EditorTab> find(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        for (EditorTab tab : tabs()) {
            if (normalized.equals(tab.file())) {
                return Optional.of(tab);
            }
        }
        return Optional.empty();
    }

    /** The editor text of an open file, so the compiler can use changes that are not saved. */
    Optional<String> openText(Path file) {
        Optional<EditorTab> tab = find(file);
        if (tab.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(tab.get().text());
    }

    List<EditorTab> tabs() {
        List<EditorTab> tabs = new ArrayList<>();
        for (int i = 0; i < getTabCount(); i++) {
            tabs.add(tabAt(i));
        }
        return tabs;
    }

    /** The files of the open tabs, in tab order. */
    List<Path> openFiles() {
        List<Path> files = new ArrayList<>();
        for (EditorTab tab : tabs()) {
            if (tab.file() != null) { // a new tab has no file until it is saved
                files.add(tab.file());
            }
        }
        return files;
    }

    /**
     * Closes a tab after asking about unsaved changes.
     *
     * @return false when the user chose to keep the tab
     */
    boolean close(EditorTab tab) {
        if (tab.isDirty() && !confirmClose.test(tab)) {
            return false;
        }
        remove(tab);
        return true;
    }

    /** Closes every tab. Returns false when the user kept one of them open. */
    boolean closeAll() {
        for (EditorTab tab : tabs()) {
            if (!close(tab)) {
                return false;
            }
        }
        return true;
    }

    /** Closes the tab of a file without asking, for example after the file was deleted. */
    void discard(Path file) {
        Optional<EditorTab> tab = find(file);
        if (tab.isPresent()) {
            remove(tab.get());
        }
    }

    void updateTitle(EditorTab tab) {
        int index = indexOfComponent(tab);
        if (index >= 0) {
            setTitleAt(index, tab.title());
            setToolTipTextAt(index, tab.file() == null ? "Not saved yet" : tab.file().toString());
        }
    }

    void applyTheme(EditorTheme theme) {
        for (EditorTab tab : tabs()) {
            tab.applyTheme(theme);
        }
    }

    private EditorTab tabAt(int index) {
        return (EditorTab) getComponentAt(index);
    }

    /** One open file: the text area with line numbers, folding and live error underlines. */
    static final class EditorTab extends JPanel {

        /** How long to wait after typing stops before the text is compiled again. */
        private static final int DIAGNOSTICS_DELAY_MS = 600;

        private final RSyntaxTextArea textArea = new RSyntaxTextArea(30, 100);
        private final DiagnosticsParser diagnosticsParser;
        private final EditorServices services;
        private Path file;
        private boolean dirty;
        private List<Diagnostic> diagnostics = List.of();

        EditorTab(Path file, String text, EditorServices services) {
            super(new BorderLayout());
            this.file = file;
            this.services = services;

            textArea.setSyntaxEditingStyle(MacroScriptLanguage.SYNTAX_STYLE);
            textArea.setCodeFoldingEnabled(true);
            textArea.setAutoIndentEnabled(true);
            textArea.setCloseCurlyBraces(true);
            textArea.setBracketMatchingEnabled(true);
            textArea.setPaintMatchedBracketPair(true);
            textArea.setMarkOccurrences(true);
            textArea.setTabSize(4);
            textArea.setTabsEmulated(true);
            textArea.setAntiAliasingEnabled(true);
            textArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, services.fontSize()));
            textArea.setText(text);
            textArea.setCaretPosition(0);
            textArea.discardAllEdits();
            applyTheme(services.theme());

            diagnosticsParser = new DiagnosticsParser(file, source -> services.compile(this.file, source), this::onDiagnostics);
            textArea.addParser(diagnosticsParser);
            textArea.setParserDelay(DIAGNOSTICS_DELAY_MS);
            CompletionSetup.install(textArea, services.completions());

            RTextScrollPane scrollPane = new RTextScrollPane(textArea);
            scrollPane.setFoldIndicatorEnabled(true);
            scrollPane.setBorder(null);
            add(scrollPane, BorderLayout.CENTER);
            add(new ErrorStrip(textArea), BorderLayout.LINE_END);

            textArea.addCaretListener(e -> services.caretMoved(this));
            textArea.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    markDirty();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    markDirty();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    // Style changes do not change the text.
                }
            });
        }

        RSyntaxTextArea textArea() {
            return textArea;
        }

        /** The file, or null for a new file that has not been saved yet. */
        Path file() {
            return file;
        }

        String text() {
            return textArea.getText();
        }

        boolean isDirty() {
            return dirty;
        }

        List<Diagnostic> diagnostics() {
            return diagnostics;
        }

        /** The tab title: the file name, with a star when there are unsaved changes. */
        String title() {
            String name = file == null ? "Untitled" : file.getFileName().toString();
            return dirty ? "*" + name : name;
        }

        void save() throws IOException {
            Files.writeString(file, textArea.getText());
            setDirty(false);
        }

        void saveAs(Path newFile) throws IOException {
            file = newFile;
            diagnosticsParser.setFile(newFile);
            save();
        }

        /** Called when the file was renamed or moved in the project view. */
        void fileMoved(Path newFile) {
            file = newFile;
            diagnosticsParser.setFile(newFile);
            services.dirtyChanged(this);
        }

        /** Moves the caret to an offset and shows that line. */
        void goTo(int offset) {
            textArea.setCaretPosition(Math.max(0, Math.min(offset, textArea.getDocument().getLength())));
            textArea.requestFocusInWindow();
        }

        void applyTheme(EditorTheme theme) {
            theme.applyTo(textArea);
        }

        void setFontSize(int size) {
            textArea.setFont(textArea.getFont().deriveFont((float) size));
            applyTheme(services.theme());
        }

        private void onDiagnostics(List<Diagnostic> newDiagnostics) {
            diagnostics = newDiagnostics;
            services.diagnosticsChanged(this, newDiagnostics);
        }

        private void markDirty() {
            setDirty(true);
        }

        private void setDirty(boolean value) {
            if (dirty != value) {
                dirty = value;
                services.dirtyChanged(this);
            }
        }
    }

    /** What an editor tab needs from the rest of the IDE. */
    interface EditorServices {

        /** Compiles the text of a file for the live error underlines. */
        CompileResult compile(Path file, String text);

        CompletionProvider completions();

        EditorTheme theme();

        int fontSize();

        /** Called on the event thread when the messages of a tab change. */
        void diagnosticsChanged(EditorTab tab, List<Diagnostic> diagnostics);

        /** Called when a tab's text changes from saved to modified or back. */
        void dirtyChanged(EditorTab tab);

        /** Called when the caret of a tab moves. */
        void caretMoved(EditorTab tab);
    }

    /**
     * Runs the compiler on the editor text after each pause in typing, and shows the errors
     * and warnings as wavy underlines with the message as tool tip.
     */
    public static final class DiagnosticsParser extends AbstractParser {

        private static final Color ERROR_COLOR = new Color(0xE0, 0x40, 0x40);
        private static final Color WARNING_COLOR = new Color(0xD0, 0x9A, 0x20);

        private final Function<String, CompileResult> compile;
        private final Consumer<List<Diagnostic>> listener;
        private Path file;

        /**
         * @param compile  compiles the editor text
         * @param listener gets the messages for this file after each run, on the event thread
         */
        public DiagnosticsParser(Path file, Function<String, CompileResult> compile, Consumer<List<Diagnostic>> listener) {
            this.file = file;
            this.compile = compile;
            this.listener = listener;
        }

        /** Called when the file is saved under a new name. */
        public void setFile(Path file) {
            this.file = file;
        }

        @Override
        public ParseResult parse(RSyntaxDocument document, String style) {
            DefaultParseResult result = new DefaultParseResult(this);
            long start = System.currentTimeMillis();
            String text;
            try {
                text = document.getText(0, document.getLength());
            } catch (BadLocationException e) {
                result.setError(e);
                return result;
            }
            List<Diagnostic> diagnostics = new ArrayList<>();
            try {
                for (Diagnostic diagnostic : compile.apply(text).diagnostics()) {
                    if (isForThisFile(diagnostic)) {
                        diagnostics.add(diagnostic);
                    }
                }
            } catch (RuntimeException e) {
                // A bug in the compiler must not break the editor. Show it as one message.
                diagnostics = List.of();
                result.setError(e);
            }
            Element root = document.getDefaultRootElement();
            for (Diagnostic diagnostic : diagnostics) {
                int offset = Math.min(diagnostic.range().start(), Math.max(0, document.getLength() - 1));
                int length = Math.max(1, Math.min(diagnostic.range().length(), document.getLength() - offset));
                int line = root.getElementIndex(offset);
                DefaultParserNotice notice = new DefaultParserNotice(this, diagnostic.message(), line, offset, length);
                notice.setLevel(diagnostic.isError() ? ParserNotice.Level.ERROR : ParserNotice.Level.WARNING);
                notice.setColor(diagnostic.isError() ? ERROR_COLOR : WARNING_COLOR);
                notice.setShowInEditor(true);
                result.addNotice(notice);
            }
            result.setParseTime(System.currentTimeMillis() - start);
            int errors = Diagnostics.countErrors(diagnostics);
            Log.info("Checked " + (file == null ? "an unsaved file" : file.getFileName()) + " in " + result.getParseTime()
                    + " ms: " + errors + " errors, " + (diagnostics.size() - errors) + " warnings");
            result.setParsedLines(0, root.getElementCount() - 1);
            List<Diagnostic> forListener = diagnostics;
            SwingUtilities.invokeLater(() -> listener.accept(forListener));
            return result;
        }

        private boolean isForThisFile(Diagnostic diagnostic) {
            return diagnostic.file() == null || diagnostic.file().equals(file);
        }
    }

    /**
     * Code completion with Ctrl+Space: keywords, annotations, helpers, every command of the
     * mapping and every sys value. Each command shows its arguments and description.
     */
    public static final class CompletionSetup {

        private static final List<String> FILE_ANNOTATIONS = List.of("@name(\"\")", "@description(\"\")", "@category(\"\")",
                "@enabled(false)", "@favourite", "@headingColor(#FF2196F3)", "@noLog", "@logLevel(TRIGGERS_ONLY)",
                "@actionBlock", "@disabled", "@comment(\"\")");
        private static final List<String[]> HELPERS = List.of(
                new String[] {"manual()", "A trigger for a macro that you start by hand."},
                new String[] {"triggeredBy(", "Condition: true when the labeled trigger started the macro."},
                new String[] {"confirm(", "Condition of an if: asks the user. confirm(title:, text:, yes:, no:, timeout:)"},
                new String[] {"xor(", "Condition: exactly one of the conditions is true."},
                new String[] {"wait(", "Waits: wait(2s), wait(500ms), wait(count, MINUTES)."},
                new String[] {"waitFor(", "Waits for a trigger: waitFor(shakeDevice(), timeout: 30s)."},
                new String[] {"callBlock(", "Runs an action block: callBlock(\"Name\", inputs: {...}, outputs: {...})."},
                new String[] {"block(", "An action block for a button: block(\"Name\", inputs: {...})."},
                new String[] {"random(", "A random number: x = random(1, 10);"},
                new String[] {"prompt(", "Asks the user for a value: s = prompt(title: \"...\", message: \"...\");"},
                new String[] {"contact(", "A contact: contact(\"Mom\") or contact(\"Mom\", \"+15551234567\")."},
                new String[] {"app(", "An app: app(\"com.whatsapp\", \"WhatsApp\")."},
                new String[] {"raw(", "Any MacroDroid item: raw(\"ClassName\", {\"m_field\": 1})."});

        private CompletionSetup() {
        }

        /** Builds the completion list once; it can be shared by all editors. */
        public static CompletionProvider createProvider(Mapping mapping) {
            try (Log.Step step = Log.step("Building the code completion list")) {
                return buildProvider(mapping);
            }
        }

        private static CompletionProvider buildProvider(Mapping mapping) {
            DefaultCompletionProvider provider = new DefaultCompletionProvider() {
                @Override
                protected boolean isValidChar(char ch) {
                    return Character.isLetterOrDigit(ch) || ch == '_' || ch == '.' || ch == '@';
                }
            };
            for (String keyword : Lexer.keywords()) {
                provider.addCompletion(new BasicCompletion(provider, keyword, "keyword"));
            }
            for (String annotation : FILE_ANNOTATIONS) {
                provider.addCompletion(new BasicCompletion(provider, annotation, "annotation"));
            }
            for (String[] helper : HELPERS) {
                provider.addCompletion(new BasicCompletion(provider, helper[0], "helper", helper[1]));
            }
            for (CommandCategory category : CommandCategory.values()) {
                for (CommandSpec command : mapping.commands(category)) {
                    if (command.status().isCallable()) {
                        provider.addCompletion(new BasicCompletion(provider, command.name() + "(",
                                category.displayName(), summary(command)));
                    }
                }
            }
            for (SystemValue value : mapping.systemValues()) {
                provider.addCompletion(new BasicCompletion(provider, "sys." + value.name(), "sys value",
                        value.magicText() + " (" + value.source() + ")"));
            }
            return provider;
        }

        public static void install(RSyntaxTextArea textArea, CompletionProvider provider) {
            AutoCompletion completion = new AutoCompletion(provider);
            completion.setShowDescWindow(true);
            completion.setAutoCompleteSingleChoices(false);
            completion.setTriggerKey(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, InputEvent.CTRL_DOWN_MASK));
            completion.install(textArea);
        }

        /** The HTML shown next to a command in the completion list. */
        private static String summary(CommandSpec command) {
            StringBuilder html = new StringBuilder("<b>").append(escape(command.name())).append("</b> &nbsp;<i>")
                    .append(command.classType()).append("</i><br>").append(escape(command.description())).append("<br><br>");
            for (ParamSpec param : command.params()) {
                if (!param.isWrittenByUser()) {
                    continue;
                }
                html.append(param.required() ? "<b>" : "").append(escape(param.name())).append(param.required() ? "</b>" : "?")
                        .append(param.positional() ? " (can be unnamed)" : "")
                        .append(": ").append(param.kind().name().toLowerCase(java.util.Locale.ROOT));
                if (!param.constants().isEmpty() && param.constants().size() <= 12) {
                    html.append(" — ").append(String.join(", ", param.constantNames()));
                }
                html.append("<br>");
            }
            return html.toString();
        }

        private static String escape(String text) {
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
