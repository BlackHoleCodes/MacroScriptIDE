package com.blackholecodes.macroscript.decompiler;

import com.blackholecodes.macroscript.compiler.Compiler;
import com.blackholecodes.macroscript.compiler.Compiler.CompileResult;
import com.blackholecodes.macroscript.compiler.Compiler.DirectoryActionBlockResolver;
import com.blackholecodes.macroscript.compiler.Compiler.SourceUnit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Exports come from the phone and can be from other MacroDroid versions or edited by hand.
 * Decompiling a damaged export may refuse it as "not a macro", but must never crash.
 */
class DamagedExportTest {

    private static final int DAMAGED_COPIES = 3000;
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    @Test
    void decompilingDamagedExportsNeverCrashes() throws IOException {
        List<JsonNode> exports = compiledExamples();
        Random random = new Random(7);
        for (int i = 0; i < DAMAGED_COPIES; i++) {
            JsonNode copy = exports.get(random.nextInt(exports.size())).deepCopy();
            List<JsonNode> containers = new ArrayList<>();
            collectContainers(copy, containers);
            int changes = 1 + random.nextInt(5);
            for (int c = 0; c < changes; c++) {
                damage(containers.get(random.nextInt(containers.size())), random);
            }
            try {
                new Decompiler().decompile(copy);
            } catch (IllegalArgumentException e) {
                // Refusing JSON that is not a macro any more is fine.
            } catch (RuntimeException | StackOverflowError e) {
                StringBuilder report = new StringBuilder("Decompiling threw " + e + " for:\n" + copy + "\n");
                for (StackTraceElement frame : e.getStackTrace()) {
                    if (frame.getClassName().startsWith("com.blackholecodes")) {
                        report.append("  at ").append(frame).append('\n');
                    }
                }
                fail(report.toString());
            }
        }
    }

    /** Replaces, removes or retypes one value of an object or array. */
    private static void damage(JsonNode container, Random random) {
        JsonNode replacement = switch (random.nextInt(6)) {
            case 0 -> JSON.nullNode();
            case 1 -> JSON.textNode("{lv=x}[");
            case 2 -> JSON.numberNode(-1);
            case 3 -> JSON.booleanNode(true);
            case 4 -> JSON.arrayNode();
            default -> JSON.objectNode();
        };
        if (container instanceof ObjectNode object && !object.isEmpty()) {
            List<String> names = new ArrayList<>();
            object.fieldNames().forEachRemaining(names::add);
            String name = names.get(random.nextInt(names.size()));
            if (random.nextBoolean()) {
                object.remove(name);
            } else {
                object.set(name, replacement);
            }
        } else if (container instanceof ArrayNode array && !array.isEmpty()) {
            array.set(random.nextInt(array.size()), replacement);
        }
    }

    private static void collectContainers(JsonNode node, List<JsonNode> out) {
        if (node.isContainerNode()) {
            out.add(node);
            Iterator<JsonNode> children = node.elements();
            while (children.hasNext()) {
                collectContainers(children.next(), out);
            }
        }
    }

    private static List<JsonNode> compiledExamples() throws IOException {
        List<JsonNode> exports = new ArrayList<>();
        Path examples = Path.of("examples");
        try (Stream<Path> files = Files.walk(examples)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".ms")).sorted().toList()) {
                CompileResult result = new Compiler().compile(new SourceUnit(file, Files.readString(file)),
                        new DirectoryActionBlockResolver(examples));
                if (result.output() != null) {
                    exports.add(result.output());
                }
            }
        }
        return exports;
    }
}
