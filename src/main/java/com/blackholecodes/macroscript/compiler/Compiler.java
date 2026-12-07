package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.MacroFile;
import com.blackholecodes.macroscript.compiler.Compilation.GuidAllocator;
import com.blackholecodes.macroscript.compiler.Items.JsonText;
import com.blackholecodes.macroscript.diagnostics.Diagnostics.Diagnostic;
import com.blackholecodes.macroscript.diagnostics.Diagnostics;
import com.blackholecodes.macroscript.mapping.Mapping.MappingLoader;
import com.blackholecodes.macroscript.mapping.Mapping;
import com.blackholecodes.macroscript.parser.Parser.ParseResult;
import com.blackholecodes.macroscript.parser.Parser;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The compiler's front door: turns the text of a {@code .ms} file into MacroDroid export JSON.
 * The IDE and the command line both call {@link #compile}.
 *
 * <p>Where it fits: .ms text → Lexer → Parser → syntax tree → <b>compiler</b> → JSON.
 *
 * <p>What happens inside, in order:
 * <ol>
 *   <li>{@link com.blackholecodes.macroscript.parser.Parser#parse} reads the text into a
 *       syntax tree ({@code MacroFile}).</li>
 *   <li>A new {@link Compilation} holds the state for this one file.</li>
 *   <li>{@link MacroCompiler} walks the tree, block by block, and builds the JSON.</li>
 *   <li>The macro is wrapped the way MacroDroid's own exports are, with the action blocks it
 *       calls in {@code exportedActionBlocks}.</li>
 * </ol>
 * <pre>{@code
 * CompileResult result = new Compiler().compile(new SourceUnit(path, text), new DirectoryActionBlockResolver(projectRoot));
 * if (!result.hasErrors()) {
 *     Files.writeString(outputPath, result.outputText());
 * }
 * }</pre>
 *
 * <p>Also in this file: {@link CompileResult}, {@link SourceUnit}, {@link ActionBlockResolver},
 * {@link DirectoryActionBlockResolver}, {@link SourceFiles}.
 */
public final class Compiler {

    /** The value of macroExportVersion in the output wrapper. */
    private static final int EXPORT_VERSION = 1;

    private final Mapping mapping;

    /** A compiler that uses the mapping file that ships with the program. */
    public Compiler() {
        this(MappingLoader.loadDefault());
    }

    public Compiler(Mapping mapping) {
        this.mapping = mapping;
    }

    /**
     * Compiles one file.
     *
     * @param resolver finds the files of the action blocks that the file calls
     */
    public CompileResult compile(SourceUnit unit, ActionBlockResolver resolver) {
        Diagnostics diagnostics = new Diagnostics();
        ParseResult parsed = Parser.parse(unit.text());
        diagnostics.addAll(parsed.diagnostics());

        GuidAllocator guids = new GuidAllocator();
        ActionBlockLinker linker = new ActionBlockLinker(resolver, mapping, guids);
        Compilation compilation = new Compilation(mapping, diagnostics, linker, guids);
        ObjectNode macro = new MacroCompiler(compilation).compile(parsed.file(), unit.baseName());

        List<ObjectNode> blocks = linker.exportedBlocks();
        if (!blocks.isEmpty()) {
            ArrayNode exported = macro.putArray("exportedActionBlocks");
            for (ObjectNode block : blocks) {
                exported.add(block);
            }
        }

        List<Diagnostic> all = new ArrayList<>();
        for (Diagnostic diagnostic : diagnostics.all()) {
            all.add(diagnostic.inFile(unit.path()));
        }
        all.addAll(linker.blockDiagnostics());
        CompileResult result = new CompileResult(null, List.copyOf(all));
        if (result.hasErrors()) {
            return result; // no output when there is an error
        }
        return new CompileResult(wrap(macro), List.copyOf(all));
    }

    /** Compiles text that calls no action blocks. */
    public CompileResult compile(String text) {
        return compile(new SourceUnit(null, text), ActionBlockResolver.NONE);
    }

    private static ObjectNode wrap(ObjectNode macro) {
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        root.put("macroExportVersion", EXPORT_VERSION);
        root.set("macro", macro);
        root.putArray("globalVariables");
        root.putNull("userIcons");
        return root;
    }

    public Mapping mapping() {
        return mapping;
    }

    /**
     * The result of compiling one file.
     *
     * @param output      the MacroDroid export JSON, or null when there are errors
     * @param diagnostics the errors and warnings, for this file and for the action blocks it calls
     */
    public record CompileResult(ObjectNode output, List<Diagnostic> diagnostics) {

        public boolean hasErrors() {
            for (Diagnostic diagnostic : diagnostics) {
                if (diagnostic.isError()) {
                    return true;
                }
            }
            return false;
        }

        /** The output as indented JSON text. */
        public String outputText() {
            if (output == null) {
                throw new IllegalStateException("The compilation has errors, so there is no output.");
            }
            return JsonText.pretty(output);
        }
    }

    /**
     * The text of one {@code .ms} file.
     *
     * @param path the file, or null for text that is not saved to a file
     * @param text the source code
     */
    public record SourceUnit(Path path, String text) {

        /** The file name without {@code .ms}, used as the macro name when there is no @name. */
        public String baseName() {
            if (path == null) {
                return "Untitled";
            }
            String fileName = path.getFileName().toString();
            return fileName.endsWith(".ms") ? fileName.substring(0, fileName.length() - 3) : fileName;
        }
    }

    /** Finds the source of an action block by its {@code @name}. */
    public interface ActionBlockResolver {

        /** A resolver that finds nothing, for compiling a file on its own. */
        ActionBlockResolver NONE = name -> Optional.empty();

        /** The {@code .ms} file with {@code @actionBlock} and {@code @name(name)}, if there is one. */
        Optional<SourceUnit> find(String name);
    }

    /**
     * Finds action blocks in the {@code .ms} files under a folder, normally the project folder.
     *
     * <p>The IDE passes a function that gives the text of files that are open in an editor, so
     * that changes that are not saved yet are used.
     *
     * <p>The IDE looks for blocks each time it checks the code you are typing, so this must be
     * quick in a large project. Hidden folders are skipped (see {@link SourceFiles}), and what
     * each file on disk says about itself is kept until the file changes.
     */
    public static final class DirectoryActionBlockResolver implements ActionBlockResolver {

        /** The headers of files on disk, shared by all resolvers, so they survive from one check to the next. */
        private static final Map<Path, Header> HEADERS = new ConcurrentHashMap<>();

        private final Path root;
        private final Function<Path, Optional<String>> openFileText;

        public DirectoryActionBlockResolver(Path root) {
            this(root, path -> Optional.empty());
        }

        /**
         * @param openFileText gives the editor text of a file, or empty to read it from disk
         */
        public DirectoryActionBlockResolver(Path root, Function<Path, Optional<String>> openFileText) {
            this.root = root;
            this.openFileText = openFileText;
        }

        @Override
        public Optional<SourceUnit> find(String name) {
            for (Path file : SourceFiles.find(root)) {
                Optional<String> open = openFileText.apply(file);
                if (open.isPresent()) {
                    // An open file can have changes that are not saved, so it is always parsed.
                    SourceUnit unit = new SourceUnit(file, open.get());
                    if (Header.of(unit, 0, 0).isBlockNamed(name)) {
                        return Optional.of(unit);
                    }
                } else {
                    Optional<Header> header = headerOnDisk(file);
                    if (header.isPresent() && header.get().isBlockNamed(name)) {
                        return readFromDisk(file);
                    }
                }
            }
            return Optional.empty();
        }

        /**
         * What a file says about itself: whether it is an action block, and its name.
         *
         * @param modified the file's modification time when it was read, to see if it changed
         * @param size     the file's size when it was read
         */
        private record Header(boolean actionBlock, String name, long modified, long size) {

            static Header of(SourceUnit unit, long modified, long size) {
                MacroFile parsed = Parser.parse(unit.text()).file();
                return new Header(parsed.isActionBlock(), parsed.declaredName().orElse(unit.baseName()), modified, size);
            }

            boolean isBlockNamed(String blockName) {
                return actionBlock && blockName.equals(name);
            }
        }

        /** The header of a file on disk, parsed again only when the file changed. Empty when it cannot be read. */
        private static Optional<Header> headerOnDisk(Path file) {
            try {
                long modified = Files.getLastModifiedTime(file).toMillis();
                long size = Files.size(file);
                Header cached = HEADERS.get(file);
                if (cached != null && cached.modified() == modified && cached.size() == size) {
                    return Optional.of(cached);
                }
                Header header = Header.of(new SourceUnit(file, Files.readString(file)), modified, size);
                HEADERS.put(file, header);
                return Optional.of(header);
            } catch (IOException e) {
                return Optional.empty();
            }
        }

        private static Optional<SourceUnit> readFromDisk(Path file) {
            try {
                return Optional.of(new SourceUnit(file, Files.readString(file)));
            } catch (IOException e) {
                return Optional.empty();
            }
        }
    }

    /** Finds the {@code .ms} files of a project folder. */
    public static final class SourceFiles {

        public static final String EXTENSION = ".ms";

        private SourceFiles() {
        }

        /**
         * The {@code .ms} files under a folder, sorted. Hidden folders (such as {@code .git} and
         * {@code .macroscript}) are skipped, and links to other folders are not followed, so a
         * large or looping folder cannot make this slow or endless.
         */
        public static List<Path> find(Path root) {
            List<Path> files = new ArrayList<>();
            if (root == null || !Files.isDirectory(root)) {
                return files;
            }
            try {
                Files.walkFileTree(root, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                        boolean hidden = !dir.equals(root) && dir.getFileName().toString().startsWith(".");
                        return hidden ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        if (attributes.isRegularFile() && file.getFileName().toString().endsWith(EXTENSION)) {
                            files.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        // An unreadable entry is not a source file of the project; skip it.
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException("Could not list the files in " + root, e);
            }
            files.sort(null);
            return files;
        }
    }
}
