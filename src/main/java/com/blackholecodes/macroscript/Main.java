package com.blackholecodes.macroscript;

import com.blackholecodes.macroscript.cli.CommandLine;
import com.blackholecodes.macroscript.ide.IdeLauncher;

/**
 * Starts the program. This is the class that {@code java -jar macroscript-ide.jar} runs.
 *
 * <p>With {@code compile} or {@code decompile} as the first argument the program runs on the
 * command line ({@link com.blackholecodes.macroscript.cli.CommandLine}); otherwise it opens the
 * IDE window ({@link com.blackholecodes.macroscript.ide.IdeLauncher}).
 * <pre>
 * java -jar macroscript-ide.jar                      opens the IDE
 * java -jar macroscript-ide.jar compile examples     compiles every .ms file in examples/
 * </pre>
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        if (CommandLine.handles(args)) {
            System.exit(new CommandLine(System.out, System.err).run(args));
        }
        IdeLauncher.launch(args);
    }
}
