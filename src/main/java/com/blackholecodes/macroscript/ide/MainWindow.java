package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.Log;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.Diagnostic;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.fife.ui.rtextarea.SearchResult;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The main window. It only arranges the parts: the project tree on the left, the editor
 * tabs in the middle, the Problems and Build tool windows at the bottom.
 * {@link IdeController} decides what the parts do.
 *
 * <p>Also in this file: {@link StatusBar}, {@link BuildOutputPanel}, {@link ProblemsPanel},
 * {@link FindReplaceDialog}.
 */
final class MainWindow extends JFrame {

    private static final String EDITORS_CARD = "editors";
    private static final String WELCOME_CARD = "welcome";
    private static final int PROBLEMS_TAB = 0;
    private static final int BUILD_TAB = 1;

    private final JTabbedPane toolWindows = new JTabbedPane(JTabbedPane.TOP);
    private final CardLayout centerCards = new CardLayout();
    private final JPanel center = new JPanel(centerCards);

    MainWindow(ProjectView projectView, EditorTabs tabs, ProblemsPanel problems, BuildOutputPanel buildOutput,
               StatusBar statusBar) {
        super("MacroScript IDE");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(800, 500));

        center.add(tabs, EDITORS_CARD);
        center.add(welcomePanel(), WELCOME_CARD);

        toolWindows.addTab("Problems", problems);
        toolWindows.addTab("Build", buildOutput);

        JSplitPane editorAndTools = new JSplitPane(JSplitPane.VERTICAL_SPLIT, center, toolWindows);
        editorAndTools.setResizeWeight(0.78);
        editorAndTools.setBorder(null);

        projectView.setPreferredSize(new Dimension(250, 400));
        JSplitPane main = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, projectView, editorAndTools);
        main.setResizeWeight(0.0);
        main.setBorder(null);

        getContentPane().add(main, BorderLayout.CENTER);
        getContentPane().add(statusBar, BorderLayout.PAGE_END);
        setSize(1280, 820);
        setLocationRelativeTo(null);
    }

    /** Shows the editors, or the welcome text when no file is open. */
    void showEditors(boolean anyOpen) {
        centerCards.show(center, anyOpen ? EDITORS_CARD : WELCOME_CARD);
    }

    void showProblems() {
        toolWindows.setSelectedIndex(PROBLEMS_TAB);
    }

    void showBuildOutput() {
        toolWindows.setSelectedIndex(BUILD_TAB);
    }

    void setProblemsTitle(String title) {
        toolWindows.setTitleAt(PROBLEMS_TAB, title);
    }

    private static JPanel welcomePanel() {
        JPanel panel = new JPanel(new BorderLayout());
        JLabel label = new JLabel("<html><div style='text-align:center'>"
                + "<h2>MacroScript IDE</h2>"
                + "Open a project folder with <b>File &gt; Open Project</b>,<br>"
                + "or make one with <b>File &gt; New Project</b>.<br><br>"
                + "Then double-click a <b>.ms</b> file in the project tree.</div></html>", SwingConstants.CENTER);
        label.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));
        panel.add(label, BorderLayout.CENTER);
        return panel;
    }

    /** The line at the bottom of the window: a message on the left, the caret position on the right. */
    static final class StatusBar extends JPanel {

        private final JLabel message = new JLabel(" ");
        private final JLabel position = new JLabel(" ");

        StatusBar() {
            super(new BorderLayout());
            setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
            add(message, BorderLayout.CENTER);
            add(position, BorderLayout.LINE_END);
        }

        void setMessage(String text) {
            message.setText(text);
        }

        void setPosition(int line, int column) {
            position.setText(line + ":" + column);
        }

        void clearPosition() {
            position.setText(" ");
        }
    }

    /** The Build tool window: what the last builds did. */
    static final class BuildOutputPanel extends JPanel {

        private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

        private final JTextArea text = new JTextArea();

        BuildOutputPanel() {
            super(new BorderLayout());
            text.setEditable(false);
            text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
            add(new JScrollPane(text), BorderLayout.CENTER);
        }

        void clear() {
            text.setText("");
        }

        /** Adds a line. It also goes to the log, so builds can be followed from a terminal. */
        void println(String line) {
            Log.info("Build panel: " + line);
            text.append(LocalTime.now().format(TIME) + "  " + line + "\n");
            text.setCaretPosition(text.getDocument().getLength());
        }
    }

    /** The Problems tool window: the errors and warnings of the current file. Double-click to go to one. */
    static final class ProblemsPanel extends JPanel {

        private final ProblemsModel model = new ProblemsModel();
        private final JTable table = new JTable(model);

        ProblemsPanel(Consumer<Diagnostic> navigate) {
            super(new BorderLayout());
            table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            table.setFillsViewportHeight(true);
            table.getColumnModel().getColumn(0).setMaxWidth(80);
            table.getColumnModel().getColumn(2).setMaxWidth(70);
            table.getColumnModel().getColumn(3).setPreferredWidth(160);
            table.getColumnModel().getColumn(3).setMaxWidth(260);
            table.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    int row = table.getSelectedRow();
                    if (e.getClickCount() == 2 && row >= 0) {
                        navigate.accept(model.rows.get(table.convertRowIndexToModel(row)));
                    }
                }
            });
            add(new JScrollPane(table), BorderLayout.CENTER);
        }

        void show(List<Diagnostic> diagnostics) {
            model.rows = new ArrayList<>(diagnostics);
            model.fireTableDataChanged();
        }

        /** A short summary for the tool window title, for example "2 errors, 1 warning". */
        static String summary(List<Diagnostic> diagnostics) {
            int errors = Diagnostics.countErrors(diagnostics);
            int warnings = diagnostics.size() - errors;
            return errors + (errors == 1 ? " error, " : " errors, ") + warnings + (warnings == 1 ? " warning" : " warnings");
        }

        private static final class ProblemsModel extends AbstractTableModel {

            private static final String[] COLUMNS = {"Type", "Message", "Line", "File"};
            private List<Diagnostic> rows = List.of();

            @Override
            public int getRowCount() {
                return rows.size();
            }

            @Override
            public int getColumnCount() {
                return COLUMNS.length;
            }

            @Override
            public String getColumnName(int column) {
                return COLUMNS[column];
            }

            @Override
            public Object getValueAt(int row, int column) {
                Diagnostic diagnostic = rows.get(row);
                Path file = diagnostic.file();
                return switch (column) {
                    case 0 -> diagnostic.isError() ? "Error" : "Warning";
                    case 1 -> diagnostic.message();
                    case 2 -> diagnostic.range().line();
                    default -> file == null ? "" : file.getFileName().toString();
                };
            }
        }
    }

    /** Find and replace in the current editor. */
    static final class FindReplaceDialog extends JDialog {

        private final Supplier<RSyntaxTextArea> editor;
        private final JTextField findField = new JTextField(28);
        private final JTextField replaceField = new JTextField(28);
        private final JCheckBox matchCase = new JCheckBox("Match case");
        private final JCheckBox wholeWord = new JCheckBox("Whole words");
        private final JCheckBox regex = new JCheckBox("Regex");
        private final JLabel status = new JLabel(" ");

        FindReplaceDialog(JFrame owner, Supplier<RSyntaxTextArea> editor) {
            super(owner, "Find and Replace", false);
            this.editor = editor;

            JPanel panel = new JPanel(new GridBagLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(3, 3, 3, 3);
            c.anchor = GridBagConstraints.WEST;
            c.fill = GridBagConstraints.HORIZONTAL;

            c.gridx = 0;
            c.gridy = 0;
            panel.add(new JLabel("Find:"), c);
            c.gridx = 1;
            panel.add(findField, c);
            c.gridx = 2;
            panel.add(button("Next", () -> find(true)), c);
            c.gridx = 3;
            panel.add(button("Previous", () -> find(false)), c);

            c.gridx = 0;
            c.gridy = 1;
            panel.add(new JLabel("Replace:"), c);
            c.gridx = 1;
            panel.add(replaceField, c);
            c.gridx = 2;
            panel.add(button("Replace", this::replace), c);
            c.gridx = 3;
            panel.add(button("Replace All", this::replaceAll), c);

            JPanel options = new JPanel();
            options.add(matchCase);
            options.add(wholeWord);
            options.add(regex);
            c.gridx = 1;
            c.gridy = 2;
            c.gridwidth = 3;
            panel.add(options, c);
            c.gridy = 3;
            panel.add(status, c);

            findField.addActionListener(e -> find(true));
            replaceField.addActionListener(e -> replace());
            getRootPane().registerKeyboardAction(e -> setVisible(false),
                    KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
            setContentPane(panel);
            pack();
            setLocationRelativeTo(owner);
        }

        /** Shows the dialog with the selected text as the search text. */
        void showFor(boolean focusReplace) {
            RSyntaxTextArea textArea = editor.get();
            if (textArea != null && textArea.getSelectedText() != null && !textArea.getSelectedText().contains("\n")) {
                findField.setText(textArea.getSelectedText());
            }
            status.setText(" ");
            setVisible(true);
            (focusReplace ? replaceField : findField).requestFocusInWindow();
            findField.selectAll();
        }

        private void find(boolean forward) {
            run(context -> {
                context.setSearchForward(forward);
                return SearchEngine.find(editor.get(), context);
            });
        }

        private void replace() {
            run(context -> {
                context.setSearchForward(true);
                return SearchEngine.replace(editor.get(), context);
            });
        }

        private void replaceAll() {
            run(context -> SearchEngine.replaceAll(editor.get(), context));
        }

        private void run(java.util.function.Function<SearchContext, SearchResult> search) {
            if (editor.get() == null || findField.getText().isEmpty()) {
                return;
            }
            SearchContext context = new SearchContext(findField.getText());
            context.setReplaceWith(replaceField.getText());
            context.setMatchCase(matchCase.isSelected());
            context.setWholeWord(wholeWord.isSelected());
            context.setRegularExpression(regex.isSelected());
            try {
                SearchResult result = search.apply(context);
                status.setText(result.wasFound() ? result.getCount() + " found" : "Not found");
            } catch (RuntimeException e) {
                // An invalid regular expression.
                status.setText(e.getMessage());
            }
        }

        private static JButton button(String text, Runnable action) {
            JButton button = new JButton(text);
            button.addActionListener(e -> action.run());
            return button;
        }
    }
}
