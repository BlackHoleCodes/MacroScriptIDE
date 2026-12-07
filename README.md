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
src/main/resources/.../macroscript-mapping.json
                                      The command table: all 419 triggers, constraints and actions.

Every Java file, in src/main/java/com/blackholecodes/macroscript:

Main.java, Log.java          Start the IDE or the command line; the terminal log.
mapping/   Mapping.java      Loads macroscript-mapping.json; system values.
           CommandSpec.java  One trigger, constraint or action.
           ParamSpec.java    One parameter: its kind, constants, unit, range.
parser/    Lexer.java        Splits text into tokens. Holds the only list of keywords.
           Parser.java       Reads the tokens and builds the syntax tree; syntax errors.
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

1. `Lexer` splits the text into tokens and `Parser` builds the records in `ast` from them;
   its `readString` method splits strings at their `${...}` parts.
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

### Walkthrough: one macro from text to JSON

This follows one small macro through every step. The output shown is what the compiler really
writes (shortened with `...` where marked). Run it yourself with
`java -jar target/macroscript-ide-1.0.0.jar compile "Night Mode.ms"`.

```
@name("Night Mode")
@description("Turns WiFi off when the battery is low")
variables { int count = 0; }
triggers { shakeDevice(); }
actions {
    if (sys.battery_int < 20) { setWifi(TURN_OFF); }
    count += 1;
    vibrate(SHORT_BUZZ);
}
```

**Step 1: the lexer makes tokens** (`parser/Lexer.java`). A token is one "word" of the
language with its type. The lexer reads the text one character at a time and does not care
what the words mean, only what kind of word each one is. The first lines become:

```
ANNOTATION @name   LPAREN (   STRING_LITERAL "Night Mode"   RPAREN )
ANNOTATION @description   LPAREN (   STRING_LITERAL "Turns WiFi off..."   RPAREN )
VARIABLES variables   LBRACE {   INT int   IDENT count   ASSIGN =   INT_LITERAL 0   SEMI ;   RBRACE }
```

`variables` and `int` are keywords, so they get their own token types; `count` is a name
(`IDENT`). Spaces and comments become tokens too (the editor colours them), but the parser
skips them.

**Step 2: the parser builds the syntax tree** (`parser/Parser.java`). The parser checks the
tokens are in an allowed order (`variables` must be followed by `{`, a declaration ends with
`;`, ...) and builds records from the `ast` package. It is a *recursive descent* parser: one
method per construct (`parseIfStatement`, `parseCall`, `parseExpression`, ...), each of which calls the
methods for the parts inside it. For the macro above the tree is, roughly:

```
MacroFile
 ├─ annotations: Annotation(name, "Night Mode"), Annotation(description, "Turns WiFi...")
 ├─ variables:   Declaration(type INT, name "count", initializer IntLiteral 0)
 ├─ triggers:    TriggerStatement(Call shakeDevice, no arguments)
 ├─ constraints: null (the file has no constraints block)
 └─ actions:
     ├─ If(branch: condition Binary(LESS, SysValue battery_int, IntLiteral 20)
     │            body: CallStatement(Call setWifi, argument Name TURN_OFF))
     ├─ Assignment(target "count", op ADD, value IntLiteral 1)
     └─ CallStatement(Call vibrate, argument Name SHORT_BUZZ)
```

If a token is out of place (for example a missing `)`), the parser reports
"Expected ')' but found ...", skips to the end of that statement and carries on, so one run
finds every syntax error.

**Step 3: the compiler turns the tree into MacroDroid items** (`compiler` package).
`MacroCompiler` handles each block in turn:

- The annotations become `"m_name": "Night Mode"` and `"m_description": "..."`.
- The variables block declares `count` as a local integer variable.
- `shakeDevice()` is looked up in the mapping file, which says it is the trigger
  `ShakeDeviceTrigger` with no parameters.
- In the actions block, `ActionCompiler` turns `if` into an `IfConditionAction`, the actions
  inside it, and an `EndIfAction`. `ConditionCompiler` turns `sys.battery_int < 20` into a
  `CompareValueConstraint` inside the `if`. `sys.battery_int` becomes the magic text
  `{battery_int}` (see `MagicText`).
- `setWifi(TURN_OFF)` goes to `CommandEmitter`. The mapping says setWifi is `SetWifiAction`
  and its first parameter is an `enum` stored in `m_state`, with `TURN_OFF` = 1. The handler
  for the `enum` kind (in `ScalarKinds`) writes `"m_state": 1`.
- `count += 1` goes to `AssignmentCompiler`, which writes a `SetVariableAction` that adds 1.
- `vibrate(SHORT_BUZZ)` works like setWifi.

**Step 4: the JSON is written** (`build/BuildService.java`). The result, shortened:

```json
{
  "macroExportVersion": ...,
  "macro": {
    "m_name": "Night Mode",
    "m_description": "Turns WiFi off when the battery is low",
    "m_triggerList": [ { "m_classType": "ShakeDeviceTrigger", "m_SIGUID": 0, ... } ],
    "m_actionList": [
      { "m_classType": "IfConditionAction", "m_constraintList": [
          { "m_classType": "CompareValueConstraint", "type": 1,
            "value1": "{battery_int}", "value2": "20", "comparisonType": 2, ... } ], ... },
      { "m_classType": "SetWifiAction", "m_state": 1, ... },
      { "m_classType": "EndIfAction", ... },
      { "m_classType": "SetVariableAction",
        "m_variable": { "m_name": "count", "m_type": 1, "isLocalVar": true },
        "m_intValueIncrement": true, ... },
      { "m_classType": "VibrateAction", "m_vibratePattern": 1, ... }
    ],
    "m_constraintList": [],
    "localVariables": [ ... count ... ],
    ...
  },
  ...
}
```

Note that MacroDroid has no nesting: the `if` is three items in a flat list, an
`IfConditionAction`, the actions inside, and an `EndIfAction`. MacroDroid works out the
nesting from the order.

**And back.** The decompiler reads this JSON and walks the same path backwards: it finds
`SetWifiAction` in the mapping, reads `m_state` 1 as `TURN_OFF`, and writes
`setWifi(TURN_OFF);`. `IfConditionAction` ... `EndIfAction` becomes `if (...) { ... }` again.

### Glossary

- **Token**: one "word" of the source text with its type, for example the keyword `if`, the
  name `count`, the number `20` or the symbol `{`. Made by the lexer. See `Lexer.Token`.
- **Lexer** (or tokenizer): the code that splits text into tokens (`parser/Lexer.java`).
- **Parser**: the code that checks the tokens are in a valid order and builds the syntax
  tree (`parser/Parser.java`).
- **Syntax tree / AST** (abstract syntax tree): the program as a tree of Java records, one per
  construct: a `Stmt.If` holds its condition (an `Expr`) and its body (a list of `Stmt`). It is
  "abstract" because it leaves out details that no longer matter, like spaces, `;` and
  brackets. See the `ast` package.
- **Compiler / decompiler**: the compiler turns the syntax tree into MacroDroid JSON; the
  decompiler turns MacroDroid JSON back into MacroScript text.
- **Diagnostic**: an error or warning with its place in the source (file, line, column).
  The editor underlines them and the Problems window lists them.
- **Mapping file**: `src/main/resources/.../macroscript-mapping.json`. The table of all
  MacroDroid triggers, constraints and actions: for each, the MacroScript name
  (`setWifi`), the MacroDroid class (`SetWifiAction`), and its parameters with their JSON
  field, kind and allowed constants. Loaded by `mapping/Mapping.java`. Most "is this command
  supported?" questions are answered by this file, not by Java code.
- **MacroDroid item**: one trigger, constraint or action in a MacroDroid export: a JSON object.
- **`m_classType`**: the field that says which kind of item a JSON object is, for example
  `"SetWifiAction"`. MacroDroid uses it to know which Java class to load the item into.
- **SIGUID**: `m_SIGUID`, an id field every MacroDroid item has. The compiler writes 0 for
  most items. Only a trigger with a label (`timer(...) as morning;`) gets a real id, so
  that a `triggeredBy(morning)` condition can refer to it.
- **Trigger**: what starts a macro (shaking the phone, a time of day, ...).
- **Constraint**: a condition that must be true for the macro to run, for example "battery
  below 20%". The same JSON items are used for `if` conditions, inside the `if` action.
- **Action**: something the macro does (turn WiFi off, vibrate, set a variable, ...).
- **Magic text**: MacroDroid's way of putting values into text: `{lv=name}` is the local
  variable `name`, `{battery_int}` is the battery level. MacroScript writes `${name}` and
  `sys.battery_int` instead; `MagicText` translates one way and `MagicTextReader` the other.
- **Action block**: MacroDroid's reusable piece of actions with inputs and outputs, like a
  function. In MacroScript it is a file with `@block`; `callBlock(...)` calls one. See
  `ActionBlockLinker`.
- **Parameter kind**: what sort of value a parameter takes (`bool`, `int`, `enum`, `duration`,
  `variable`, `apps`, ...). Each parameter in the mapping file has one.
- **Kind handler**: the Java class that knows how to write one parameter kind to JSON and
  read it back (for example the `enum` handler turns `TURN_OFF` into `1`). They are in
  `kinds/ScalarKinds.java` and `kinds/CompositeKinds.java`, and `ParamKinds` finds the right
  one for a kind. This is the *Strategy* design pattern: one interface, one small class per
  case, chosen at run time.
- **Context object**: `Compilation` (and `Decompilation`) holds everything one compilation
  needs to share (the variables, the diagnostics, the item ids) so it can be passed as one
  argument instead of many.

### Java features you will meet

The code avoids newer or more advanced Java where a plain version is as clear, but a few
features remain:

- **Records** (`record Token(TokenType type, String text, ...)`): a class that only holds
  values. Java writes the constructor, the getters (`token.type()`), `equals` and `toString`.
- **Lambdas and method references** (`() -> save()`, `ide::save`): a small function written
  in place. They are used where Swing asks "what should happen when this is clicked?". `ide::save`
  means "call `ide.save()`".
- **`Optional<T>`**: a return value that may be empty, used instead of returning `null` by
  a few lookup methods such as `Mapping.command(category, name)`. Check it with `isPresent()` / `isEmpty()`
  and read it with `get()`.
- **Interfaces with `instanceof` checks**: `Expr` and `Stmt` are interfaces implemented by
  records. Code that handles them checks the type with `if (expr instanceof Expr.Call call)`,
  which also gives the variable `call` of the right type.

### Changing things

- **A command is missing or wrong**: edit `macroscript-mapping.json`. The compiler, the
  decompiler, completion and the tests read it; no Java change is needed.
- **A new parameter kind**: add it to `ParamKind` (in ParamSpec.java), write a handler in
  ScalarKinds.java or CompositeKinds.java, and register it in `ParamKinds`. The program refuses to start if a kind has no handler.
- **A new helper like `wait(...)`**: add a method to `HelperCalls` (in CommandEmitter.java) and a case to
  `ActionCompiler.compileCall`; add the reverse to `ActionDecompiler`.
- **A change to the syntax**: change the parse method for that construct in `Parser.java`
  (each one has the shape of the code it reads in its comment).
- **A new keyword**: add it to `TokenType` in Lexer.java. The editor colours it
  automatically. Add it to `reservedWords` in the mapping too; `KeywordsTest` fails if the
  two lists differ.

### Tests

`./mvnw test` runs about 490 tests:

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
