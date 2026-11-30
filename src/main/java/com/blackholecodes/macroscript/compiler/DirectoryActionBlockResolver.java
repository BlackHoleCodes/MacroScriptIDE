package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.MacroFile;
import com.blackholecodes.macroscript.parser.SourceParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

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
public final class DirectoryActionBlockResolver implements ActionBlockResolver {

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
            } else if (headerOnDisk(file).map(header -> header.isBlockNamed(name)).orElse(false)) {
                return readFromDisk(file);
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
            MacroFile parsed = SourceParser.parse(unit.text()).file();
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
