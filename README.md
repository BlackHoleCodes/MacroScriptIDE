# MacroScriptIDE

A custom compiler and IDE which allows for the creation of MacroDroid macros in a traditional text-based code environment.

You write a macro as a `.ms` file in **MacroScript**, a small Java-like language. The IDE
compiles it to the JSON that MacroDroid exports and imports. You copy that file to the phone
and import it in MacroDroid. The IDE can also turn an exported macro back into MacroScript.

```
@name("WiFi & Bluetooth Scheduler")
@description("Turns WiFi and Bluetooth on at 7am and off at 11pm, then vibrates")

triggers {
    timer(hour: 7, minute: 0, daysOfWeek: EVERY_DAY) as morning;
    timer(hour: 23, minute: 0, daysOfWeek: EVERY_DAY);
}

actions {
    if (triggeredBy(morning)) {
        setWifi(TURN_ON);
        setBluetooth(TURN_ON);
    } else {
        setWifi(TURN_OFF);
        setBluetooth(TURN_OFF);
    }
    vibrate(SHORT_BUZZ);
}
```

The full language is documented in [docs/MacroScript_Reference.html](docs/MacroScript_Reference.html)
(also in the IDE under **Help > MacroScript Reference**, F1). The `examples/` folder is a
small project you can open.

---

## Requirements

- **Java 21 or newer** (a JDK to build, a JRE is enough to run). Linux, Windows and macOS.
- Nothing else: the Maven wrapper (`mvnw`, `mvnw.cmd`) downloads Maven the first time.

## Build

```sh
./mvnw package          # Linux / macOS
mvnw.cmd package        # Windows
```

This runs the tests and writes one runnable file: `target/macroscript-ide-1.0.0.jar`.
Add `-DskipTests` to build faster.

The project also builds in an IDE (IntelliJ IDEA, Eclipse, VS Code) without running Maven
first: open `pom.xml` as a Maven project. Set the project JDK to 21 or newer.

## Run

- Double-click `target/macroscript-ide-1.0.0.jar`, or
- `./macroscript.sh` (Linux/macOS) or `macroscript.bat` (Windows), or
- `java -jar target/macroscript-ide-1.0.0.jar [project folder]`

The IDE reopens the last project.

## Install on Linux

`install.sh` builds the jar if needed, then adds a `macroscript` command, a menu entry
(under Development) and an icon:

```sh
./install.sh                    # for you only, in ~/.local (no root needed)
sudo ./install.sh --system      # for every user, in /opt and /usr
```

Run it again after pulling changes to upgrade. To remove it:

```sh
./uninstall.sh                  # or ~/.local/share/macroscript-ide/uninstall.sh
sudo ./uninstall.sh --system    # for an install for every user
./uninstall.sh --purge          # also remove your IDE settings (theme, recent projects)
```

The uninstaller never touches your projects or `.ms` files. A copy of it is kept with the
program, so it still works after you delete the source folder.

## Using the IDE

| Task | How |
| --- | --- |
| Make a project | **File > New Project**, choose an empty folder. A starter macro is created. |
| Open a project | **File > Open Project** (Ctrl+Shift+O), or **File > Recent Projects**. |
| New macro / action block | **File > New Macro** (Ctrl+N) / **New Action Block** (Ctrl+Shift+N), or right-click a folder in the project tree. |
| See errors | Errors and warnings are underlined as you type. Hover for the message. All of them are in the **Problems** panel; double-click one to go there. |
| Complete a name | Ctrl+Space: commands (with their arguments), keywords, annotations, `sys.` values. |
| Build the current file | **Build > Build Current File** (Ctrl+Shift+F9). |
| Build every macro | **Build > Build Project** (Ctrl+F9). Action block files are built into the macros that call them. |
| Find the output | **Build > Open Output Folder**. Each macro becomes `out/<file name>.json`. |
| Decompile an export | **File > Decompile MacroDroid Export...**, or right-click a `.json`/`.macro` file in the tree. One `.ms` file is written for the macro and one per action block. |
| Find / replace | Ctrl+F / Ctrl+R. Go to line: Ctrl+G. Toggle comment: Ctrl+/. |
| Theme / font | **View > Toggle Dark Theme**, Ctrl+= and Ctrl+- for the font size. |

On macOS, Ctrl is Cmd.

A project is a folder. The IDE keeps its settings (open tabs, output folder) in the hidden
folder `.macroscript/` inside it. Builds save all open files first.

### Importing into MacroDroid

Copy the `.json` file to the phone, then in MacroDroid use **Import Macro** (in the Macros
screen menu). MacroDroid's own export files have the extension `.macro`; the content is the
same JSON, so rename the file if the import screen does not show it. Global variables are
never written to the file: create them on the phone first (see `global` in the reference).

## Command line

The same jar compiles and decompiles without opening a window:

```sh
java -jar target/macroscript-ide-1.0.0.jar compile examples                # every macro in a folder
java -jar target/macroscript-ide-1.0.0.jar compile my.ms -o build          # one file, chosen output folder
java -jar target/macroscript-ide-1.0.0.jar decompile export.json -o src    # export -> .ms files
```

Errors print as `file:line:column: error: message`. The exit code is 1 when a file failed.

---

## How the code is organised

```
src/main/antlr4/.../MacroScript.g4   The grammar. The only list of keywords.
src/main/antlr-generated/            The lexer and parser that ANTLR generates from the grammar.
                                      Committed so IDEs compile without Maven. Change the grammar,
                                      not these files: every build rewrites them from it.
src/main/resources/.../macroscript-mapping.json
                                      The command table: all 419 triggers, constraints and actions.

Every Java file, in src/main/java/com/blackholecodes/macroscript:

Main.java, Log.java          Start the IDE or the command line; the terminal log.
mapping/   Mapping.java      Loads macroscript-mapping.json; system values.
           CommandSpec.java  One trigger, constraint or action.
           ParamSpec.java    One parameter: its kind, constants, unit, range.
parser/    SourceParser.java Parses text; reports syntax errors.
           AstBuilder.java   Turns ANTLR's parse tree into the syntax tree; reads strings.
ast/       MacroFile.java    A parsed file: annotations, declarations, trigger statements...
           Expr.java         Expressions, operators, string parts.
           Stmt.java         Statements of the actions block.
           VarType.java      bool, int, string, decimal, dict, array, color.
diagnostics/Diagnostics.java Errors and warnings, with their place in the source.
compiler/  Compiler.java     The entry point; finds action block files.
           Compilation.java  The state of one compilation: variables, labels, loops.
           MacroCompiler.java Annotations, variables block, triggers block.
           CommandEmitter.java Any command call; wait, waitFor, confirm, raw.
           ConditionCompiler.java Conditions: comparisons, &&, ||, !, constraint calls.
           ActionCompiler.java The actions block: if, loops, for, calls.
           AssignmentCompiler.java x = ..., x++, d["k"] = ...
           ActionBlockLinker.java callBlock(...) and block(...).
           MagicText.java    ${...} to {lv=name}; what a name refers to.
           Items.java        Helpers to build MacroDroid JSON.
kinds/     ParamKinds.java   The kind handler interface and registry.
           ScalarKinds.java  bool, int, decimal, string, text, enum, flags, duration, color.
           CompositeKinds.java variables, apps, contacts, lists, objects, blocks, triggers.
decompiler/Decompiler.java   The entry point; one macro or action block file.
           ItemDecompiler.java One item as a call, or raw(...).
           ConditionDecompiler.java Constraints back to conditions.
           ActionDecompiler.java The action list back to statements and assignments.
           MagicTextReader.java {lv=name} back to ${name}.
           Decompilation.java The state of one decompilation: variables, loops.
           SourceWriter.java Writes source text, string and JSON literals.
build/     BuildService.java Compile to files, decompile to files. Used by IDE and CLI.
cli/       CommandLine.java  The compile and decompile commands.
ide/       IdeLauncher.java  Starts the window; reports freezes.
           IdeController.java What the menus and panels do.
           MainWindow.java   The window: status bar, Problems and Build panels, Find.
           MenuBarBuilder.java The menus and shortcuts.
           EditorTabs.java   The tabs and editors; live error check; completion.
           ProjectView.java  The project tree.
           Project.java      A project folder and its settings; new file templates.
           IdeSettings.java  Theme, font size, recent projects.
           editor/MacroScriptTokenMaker.java Syntax colouring and editor colours.

Small types that only one class uses are nested in that class's file. The top comment of
each file lists them.
```

### The compiler, step by step

1. `SourceParser` parses the text. `AstBuilder` turns the ANTLR tree into the records in
   `ast`; its `StringLiteralReader` splits strings at their `${...}` parts.
2. `Compiler` creates a `Compilation` (the state of one file) and runs `MacroCompiler`, which
   calls, in order, its `AnnotationCompiler`, `VariableCompiler` and `TriggerCompiler`, then
   `ConditionCompiler` (constraints block), `ActionCompiler` (actions block).
3. A call such as `setWifi(TURN_ON)` goes to `CommandEmitter`. It looks the command up in the
   mapping, matches the arguments to parameters, and asks the handler of each parameter's kind
   (`kinds` package) to write the JSON. It also checks required arguments and leaves out
   arguments that hold the default value.
4. Language syntax has its own classes: `AssignmentCompiler` (`x = ...` to SetVariableAction),
   `ConditionCompiler` (comparisons, `&&`, `||`, `!`), `ActionCompiler` (if, loops, for),
   `HelperCalls` in CommandEmitter.java (`wait`, `waitFor`, `confirm`, `raw`), `ActionBlockLinker`
   (`callBlock`, `block`).
5. `MagicText` writes MacroDroid's `{lv=name}` codes for `${name}`.

Every part reports problems to the `Compilation` and carries on, so one run finds all errors.

The decompiler mirrors this: `MacroDecompiler` (in Decompiler.java) writes the blocks,
`ItemDecompiler` uses the same mapping and kind handlers in reverse, and `ConditionDecompiler`
and `ActionDecompiler` (with its `AssignmentDecompiler`) undo the syntax. Anything it cannot write exactly becomes `raw(...)`, so
decompiling and compiling again gives the same macro.

### Changing things

- **A command is missing or wrong**: edit `macroscript-mapping.json`. The compiler, the
  decompiler, completion and the tests read it; no Java change is needed.
- **A new parameter kind**: add it to `ParamKind` (in ParamSpec.java), write a handler in
  ScalarKinds.java or CompositeKinds.java, and register it in `ParamKinds`. The program refuses to start if a kind has no handler.
- **A new helper like `wait(...)`**: add a method to `HelperCalls` (in CommandEmitter.java) and a case to
  `ActionCompiler.compileCall`; add the reverse to `ActionDecompiler`.
- **A change to the grammar**: edit `MacroScript.g4`, then run `./mvnw generate-sources` (any
  Maven build does it too) and commit the files it changes in `src/main/antlr-generated/`.
  `GeneratedParserTest` fails if you forget.
- **A new keyword**: add it to the grammar as above. The editor colours it automatically (it
  reads the keywords from the generated lexer). Add it to `reservedWords` in the mapping too;
  `KeywordsTest` fails if the two lists differ.

### Tests

`./mvnw test` runs about 490 tests:

- `GeneratedParserTest` checks that the committed parser matches the grammar.
- `AllCommandsTest` calls every command of the mapping with sample values, compiles it,
  decompiles it and compiles it again, and checks the JSON is the same.
- `LanguageFeaturesTest` and `ReferenceExamplesTest` check the rows and examples of the
  language reference, including the exact output the reference shows for the scheduler example.
- `CompileErrorsTest` checks the error messages.
- `BrokenInputTest` compiles every prefix of the examples, as if typed one character at a
  time, and thousands of randomly damaged copies; the compiler must never crash.
  `DamagedExportTest` does the same for the decompiler with damaged exports.
- `DecompilerTest`, `BuildServiceTest`, `CommandLineTest`, `MacroScriptTokenMakerTest`,
  `KeywordsTest` and `MappingLoaderTest` cover the rest.

### Choices the reference leaves open

- **Optional arguments with their default value are left out** of the JSON, as the compiler
  rules say. The decompiler still shows a command's main argument: `airplaneMode(false)`.
- **Arguments that the mapping marks `requiredWhen`** give a warning, not an error, when they
  are missing. The mapping's conditions do not know every alternative a command has; for
  example the reference's own `playSound(staticFilename: false, useAllFilesAccess: true, ...)`
  example would otherwise fail. Arguments marked `required` are errors.
- **`callBlock` inputs and outputs** are written as `inputVarsMap: {blockVariable: value}`
  (value as magic text) and `outputVarsMap: {blockVariable: macroVariable}`. Dict entries add
  `inputDictionaryMap` / `outputDictionaryMap`.
- **A global variable used only inside text** is declared `global string` by the decompiler,
  with a comment, because an export does not say its type.
