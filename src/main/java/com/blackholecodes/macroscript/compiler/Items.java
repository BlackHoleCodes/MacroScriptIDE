package com.blackholecodes.macroscript.compiler;

import com.blackholecodes.macroscript.ast.Expr;
import com.blackholecodes.macroscript.ast.MacroFile.ItemMeta;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Small helpers for building MacroDroid JSON items. Every trigger, constraint and action in an
 * export is an "item": a JSON object with an {@code m_classType} (what it is, for example
 * {@code "SetWifiAction"}), an {@code m_SIGUID} (a unique ID) and its own fields.
 *
 * <p>Where it fits: used by every part of the compiler that writes JSON.
 *
 * <p>Also in this file: {@link ConstraintList}, {@link JsonPaths}, {@link DictionaryKeys},
 * {@link JsonText}.
 */
public final class Items {

    private Items() {
    }

    /** A new item with {@code m_classType} and {@code m_SIGUID} 0. */
    public static ObjectNode create(String classType) {
        ObjectNode item = JsonNodeFactory.instance.objectNode();
        item.put("m_classType", classType);
        item.put("m_SIGUID", 0L);
        return item;
    }

    /** Adds a condition to an item as {@code m_constraintList} and {@code m_isOrCondition}. */
    public static void setConstraints(ObjectNode item, ConstraintList constraints) {
        if (constraints == null || constraints.items().isEmpty()) {
            return;
        }
        item.set("m_constraintList", constraints.toJson());
        if (constraints.isOr()) {
            item.put("m_isOrCondition", true);
        }
    }

    /** Writes {@code @disabled} and the comment of a statement. */
    public static void applyMeta(ObjectNode item, ItemMeta meta) {
        if (meta.disabled()) {
            item.put("m_isDisabled", true);
        }
        if (meta.comment() != null) {
            item.put("m_comment", meta.comment());
        }
    }

    /**
     * A compiled condition: the constraint items and whether they are joined with OR.
     *
     * @param isOr true when any one item is enough (m_isOrCondition), false when all must be true
     */
    public record ConstraintList(List<ObjectNode> items, boolean isOr) {

        public static final ConstraintList EMPTY = new ConstraintList(List.of(), false);

        public ArrayNode toJson() {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            for (ObjectNode item : items) {
                array.add(item);
            }
            return array;
        }
    }

    /** Reads and writes fields at dotted paths such as {@code requestConfig.urlToOpen}. */
    public static final class JsonPaths {

        private JsonPaths() {
        }

        public static void put(ObjectNode root, String path, JsonNode value) {
            String[] parts = path.split("\\.");
            ObjectNode parent = root;
            for (int i = 0; i < parts.length - 1; i++) {
                JsonNode child = parent.get(parts[i]);
                parent = child instanceof ObjectNode childObject ? childObject : parent.putObject(parts[i]);
            }
            parent.set(parts[parts.length - 1], value);
        }

        /** The value at the path, or null when any part of the path is missing. */
        public static JsonNode get(JsonNode root, String path) {
            JsonNode node = root;
            for (String part : path.split("\\.")) {
                if (node == null || !node.isObject()) {
                    return null;
                }
                node = node.get(part);
            }
            return node;
        }

        /** Removes the field at the path, if it is there. */
        public static void remove(ObjectNode root, String path) {
            int dot = path.lastIndexOf('.');
            JsonNode parent = dot < 0 ? root : get(root, path.substring(0, dot));
            if (parent instanceof ObjectNode parentObject) {
                parentObject.remove(path.substring(dot + 1));
            }
        }

        /** The path of a field that sits next to the field at {@code siblingPath}. */
        public static String sibling(String siblingPath, String field) {
            int dot = siblingPath.lastIndexOf('.');
            return dot < 0 ? field : siblingPath.substring(0, dot + 1) + field;
        }
    }

    /**
     * The path to a dict or array entry, as MacroDroid stores it. Some fields take a plain list
     * of strings, others take an object: {@code {"keys": ["a", "b"]}}.
     */
    public static final class DictionaryKeys {

        private DictionaryKeys() {
        }

        /** Renders the key expressions of an entry reference as strings. */
        public static Optional<List<String>> render(Compilation compilation, List<Expr> keys) {
            List<String> rendered = new ArrayList<>();
            for (Expr key : keys) {
                Optional<String> text = compilation.magicText().key(key);
                if (text.isEmpty()) {
                    return Optional.empty();
                }
                rendered.add(text.get());
            }
            return Optional.of(rendered);
        }

        public static ArrayNode list(List<String> keys) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            for (String key : keys) {
                array.add(key);
            }
            return array;
        }

        /** The {@code {"keys": [...]}} form. */
        public static ObjectNode keysObject(List<String> keys) {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.set("keys", list(keys));
            return node;
        }

        public static JsonNode toJson(List<String> keys, boolean asKeysObject) {
            return asKeysObject ? keysObject(keys) : list(keys);
        }
    }

    /** Reads and writes JSON text. */
    public static final class JsonText {

        private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

        private JsonText() {
        }

        public static String pretty(JsonNode node) {
            try {
                return MAPPER.writeValueAsString(node) + System.lineSeparator();
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("A JSON tree could not be written", e);
            }
        }

        /** Parses JSON text. Throws {@link JsonProcessingException} when the text is not valid JSON. */
        public static JsonNode parse(String text) throws JsonProcessingException {
            return MAPPER.readTree(text);
        }
    }
}
