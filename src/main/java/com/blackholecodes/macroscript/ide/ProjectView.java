package com.blackholecodes.macroscript.ide;

import com.blackholecodes.macroscript.Log;

import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** The project tool window: a tree of the files in the project folder. */
final class ProjectView extends JPanel {

    /** What the project view asks the IDE to do. */
    interface Listener {
        void openFile(Path file);

        void newFile(Path folder, boolean actionBlock);

        void newFolder(Path folder);

        void rename(Path path);

        void delete(Path path);

        void decompile(Path exportFile);

        void reveal(Path path);
    }

    private final JTree tree = new JTree(new DefaultTreeModel(new DefaultMutableTreeNode("No project")));
    private final Listener listener;
    private Project project;

    ProjectView(Listener listener) {
        super(new BorderLayout());
        this.listener = listener;
        tree.setRootVisible(true);
        tree.setShowsRootHandles(true);
        tree.setCellRenderer(new FileRenderer());
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                if (event.getPath().getLastPathComponent() instanceof FileNode node && !node.loaded) {
                    node.loadChildren();
                    ((DefaultTreeModel) tree.getModel()).nodeStructureChanged(node);
                }
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
                // Nothing to do: the entries stay loaded until the next refresh.
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && !e.isPopupTrigger()) {
                    openSelectedFile();
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                showMenu(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                showMenu(e);
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open");
        tree.getActionMap().put("open", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openSelectedFile();
            }
        });
        add(new JScrollPane(tree), BorderLayout.CENTER);
    }

    /** The tree, for tests. */
    JTree tree() {
        return tree;
    }

    void setProject(Project newProject) {
        project = newProject;
        refresh();
        tree.expandRow(0);
    }

    /**
     * Reads the project folder again. Folders that were open stay open. Only the open
     * folders are read, so this is quick also for a large project.
     */
    void refresh() {
        if (project == null) {
            tree.setModel(new DefaultTreeModel(new DefaultMutableTreeNode("No project")));
            return;
        }
        List<Path> expanded = expandedPaths();
        Optional<Path> selected = selectedPath();
        FileNode root = new FileNode(project.root(), true);
        // Read the project folder before the tree shows the model, so the tree sees its entries.
        root.loadChildren();
        tree.setModel(new DefaultTreeModel(root));
        // Parents first, so each folder's node exists when it is opened.
        expanded.sort(Comparator.comparingInt(Path::getNameCount));
        for (Path folder : expanded) {
            Optional<FileNode> node = find(root, folder);
            if (node.isPresent()) {
                tree.expandPath(new TreePath(node.get().getPath()));
            }
        }
        if (selected.isPresent()) {
            Optional<FileNode> node = find(root, selected.get());
            if (node.isPresent()) {
                tree.setSelectionPath(new TreePath(node.get().getPath()));
            }
        }
    }

    /** Opens the selected file in the editor (a folder is not opened). */
    private void openSelectedFile() {
        Optional<Path> selected = selectedPath();
        if (selected.isPresent() && Files.isRegularFile(selected.get())) {
            listener.openFile(selected.get());
        }
    }

    /** The node of a path, if its folder is open (loaded). */
    private static Optional<FileNode> find(FileNode root, Path path) {
        if (!path.startsWith(root.path)) {
            return Optional.empty();
        }
        FileNode current = root;
        for (Path part : root.path.relativize(path)) {
            if (part.toString().isEmpty()) {
                break;
            }
            Optional<FileNode> child = current.loadedChild(current.path.resolve(part));
            if (child.isEmpty()) {
                return Optional.empty();
            }
            current = child.get();
        }
        return Optional.of(current);
    }

    /** The selected file or folder. */
    Optional<Path> selectedPath() {
        TreePath selection = tree.getSelectionPath();
        if (selection == null || !(((DefaultMutableTreeNode) selection.getLastPathComponent()).getUserObject() instanceof Path path)) {
            return Optional.empty();
        }
        return Optional.of(path);
    }

    /** The selected folder, the folder of the selected file, or the project folder. */
    Optional<Path> selectedFolder() {
        Optional<Path> selected = selectedPath();
        if (selected.isPresent()) {
            return Optional.of(Files.isDirectory(selected.get()) ? selected.get() : selected.get().getParent());
        }
        return project == null ? Optional.empty() : Optional.of(project.root());
    }

    private List<Path> expandedPaths() {
        List<Path> expanded = new ArrayList<>();
        Enumeration<TreePath> paths = tree.getExpandedDescendants(new TreePath(tree.getModel().getRoot()));
        if (paths != null) {
            while (paths.hasMoreElements()) {
                if (paths.nextElement().getLastPathComponent() instanceof FileNode node) {
                    expanded.add(node.path);
                }
            }
        }
        return expanded;
    }

    /**
     * A file or folder in the tree. A folder reads its entries only when it is first opened,
     * so a large project does not freeze the window. Until then it holds one placeholder
     * child, so the tree still shows that it can be opened.
     */
    private static final class FileNode extends DefaultMutableTreeNode {

        private final Path path;
        private final boolean directory;
        private boolean loaded;

        FileNode(Path path, boolean directory) {
            super(path);
            this.path = path;
            this.directory = directory;
            if (directory) {
                add(new DefaultMutableTreeNode("Loading..."));
            }
        }

        @Override
        public boolean isLeaf() {
            return !directory;
        }

        /** Reads the folder's entries, the first time only. */
        void loadChildren() {
            if (!directory || loaded) {
                return;
            }
            loaded = true;
            removeAllChildren();
            List<Path> entries = listFolder(path);
            Log.info("Read folder " + path + ": " + entries.size() + " entries");
            for (Path child : entries) {
                add(new FileNode(child, Files.isDirectory(child)));
            }
        }

        Optional<FileNode> loadedChild(Path childPath) {
            for (int i = 0; loaded && i < getChildCount(); i++) {
                if (getChildAt(i) instanceof FileNode child && child.path.equals(childPath)) {
                    return Optional.of(child);
                }
            }
            return Optional.empty();
        }
    }

    /** The visible entries of one folder: folders first, then files, by name. Hidden files are left out. */
    private static List<Path> listFolder(Path folder) {
        List<Path> folders = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> entries = Files.list(folder)) {
            for (Path entry : entries.toList()) {
                if (entry.getFileName().toString().startsWith(".")) {
                    continue; // hidden, for example .macroscript
                }
                if (Files.isDirectory(entry)) {
                    folders.add(entry);
                } else {
                    files.add(entry);
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        sortByName(folders);
        sortByName(files);
        List<Path> sorted = new ArrayList<>(folders);
        sorted.addAll(files);
        return sorted;
    }

    /** Sorts paths by file name, ignoring upper and lower case. */
    private static void sortByName(List<Path> paths) {
        paths.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
    }

    private void showMenu(MouseEvent e) {
        if (!e.isPopupTrigger() || project == null) {
            return;
        }
        TreePath path = tree.getPathForLocation(e.getX(), e.getY());
        if (path != null) {
            tree.setSelectionPath(path);
        }
        Path folder = selectedFolder().orElse(project.root());
        Optional<Path> selected = selectedPath();

        JPopupMenu menu = new JPopupMenu();
        menu.add(item("New Macro...", () -> listener.newFile(folder, false)));
        menu.add(item("New Action Block...", () -> listener.newFile(folder, true)));
        menu.add(item("New Folder...", () -> listener.newFolder(folder)));
        if (selected.isPresent() && !selected.get().equals(project.root())) {
            menu.addSeparator();
            menu.add(item("Rename...", () -> listener.rename(selected.get())));
            menu.add(item("Delete", () -> listener.delete(selected.get())));
        }
        if (selected.isPresent() && isExport(selected.get())) {
            menu.addSeparator();
            menu.add(item("Decompile to MacroScript", () -> listener.decompile(selected.get())));
        }
        menu.addSeparator();
        menu.add(item("Show in File Manager", () -> listener.reveal(selected.orElse(project.root()))));
        menu.add(item("Refresh", this::refresh));
        menu.show(tree, e.getX(), e.getY());
    }

    private static boolean isExport(Path path) {
        String name = path.getFileName().toString();
        return Files.isRegularFile(path) && (name.endsWith(".json") || name.endsWith(".macro"));
    }

    private static JMenuItem item(String text, Runnable action) {
        JMenuItem item = new JMenuItem(text);
        item.addActionListener(e -> action.run());
        return item;
    }

    /** Shows file names, and folder icons also for empty folders. */
    private static final class FileRenderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected, boolean expanded,
                                                      boolean leaf, int row, boolean hasFocus) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus);
            if (value instanceof FileNode node) {
                Path fileName = node.path.getFileName();
                setText(fileName == null ? node.path.toString() : fileName.toString());
                if (node.directory) {
                    setIcon(expanded ? getOpenIcon() : getClosedIcon());
                }
            }
            return this;
        }
    }
}
