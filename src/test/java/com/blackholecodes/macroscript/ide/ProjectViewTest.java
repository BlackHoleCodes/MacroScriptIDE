package com.blackholecodes.macroscript.ide;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The project tree reads a folder only when it is opened. Reading a whole large folder at
 * once froze the window.
 */
class ProjectViewTest {

    private final ProjectView view = new ProjectView(null);

    @Test
    void readsOnlyTheFoldersThatAreOpen(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("a/deep/deeper"));
        Files.writeString(root.resolve("a/deep/deeper/x.ms"), "");
        Files.writeString(root.resolve("top.ms"), "");
        // A link back to the project folder: following it would never end.
        Files.createSymbolicLink(root.resolve("a/loop"), root);

        view.setProject(Project.open(root));
        JTree tree = view.tree();
        TreeNode top = (TreeNode) tree.getModel().getRoot();
        assertEquals(List.of("a", "top.ms"), names(top));
        assertEquals(List.of(root.getFileName().toString(), "a", "top.ms"), visibleRows(tree),
                "the tree shows the project folder's entries");

        TreeNode a = top.getChildAt(0);
        assertEquals(List.of("Loading..."), names(a), "a closed folder is not read");

        tree.expandPath(pathTo(a));
        assertEquals(List.of("deep", "loop"), names(a));
        assertEquals(List.of(root.getFileName().toString(), "a", "deep", "loop", "top.ms"), visibleRows(tree));
        assertEquals(List.of("Loading..."), names(a.getChildAt(1)), "the link is not followed until it is opened");
    }

    @Test
    void refreshKeepsOpenFoldersOpenAndShowsNewFiles(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("blocks"));
        view.setProject(Project.open(root));
        JTree tree = view.tree();
        tree.expandPath(pathTo(((TreeNode) tree.getModel().getRoot()).getChildAt(0)));

        Files.writeString(root.resolve("blocks/new.ms"), "");
        view.refresh();

        TreeNode blocks = ((TreeNode) tree.getModel().getRoot()).getChildAt(0);
        assertTrue(tree.isExpanded(pathTo(blocks)));
        assertEquals(List.of("new.ms"), names(blocks));
        assertEquals(List.of(root.getFileName().toString(), "blocks", "new.ms"), visibleRows(tree));
    }

    private static List<String> names(TreeNode node) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < node.getChildCount(); i++) {
            Object value = ((DefaultMutableTreeNode) node.getChildAt(i)).getUserObject();
            names.add(value instanceof Path path ? path.getFileName().toString() : value.toString());
        }
        return names;
    }

    /** The names on the rows the tree shows, top to bottom. */
    private static List<String> visibleRows(JTree tree) {
        List<String> rows = new ArrayList<>();
        for (int row = 0; row < tree.getRowCount(); row++) {
            Object value = ((DefaultMutableTreeNode) tree.getPathForRow(row).getLastPathComponent()).getUserObject();
            rows.add(value instanceof Path path ? path.getFileName().toString() : value.toString());
        }
        return rows;
    }

    private static TreePath pathTo(TreeNode node) {
        return new TreePath(((DefaultMutableTreeNode) node).getPath());
    }
}
