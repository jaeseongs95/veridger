// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import java.io.Serial;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.veridger.mcp.reflection.SlotPath;

/**
 * A JSON schema of a tool as the MCP SDK holds it (a nested map of keywords; the SDK's {@code Tool} offers no other
 * form) with the few edits the catalog makes: close every object, restrict a property to a list of values, name examples, set a
 * description, resolve the descriptions, allow null in an output. The map form is confined to this class.
 *
 * <p>A property is addressed by a {@link SlotPath}: property names separated by dots, an array item is the name
 * followed by {@code []}, and {@code {key=name}} after a union keeps only the variant whose type key is that name. A
 * property that is a {@code $ref} into {@code $defs} is followed to its definition.
 *
 * <p><b>Why the schema is edited here</b> (principle 2.1: the answer to "does Spring offer it?" is recorded here).
 * Spring AI makes the input schema of an {@code @McpTool} method once, with a fixed generator
 * ({@code McpJsonSchemaGenerator}, victools with the Jackson and Swagger modules), and offers no hook to change the
 * result: the schema has no {@code additionalProperties} (spike report c8), it cannot list values that live in the
 * database and change while the server runs, and its descriptions are the annotation texts, not message-bundle
 * texts. The MCP SDK (2.1.1) takes a tool definition as given; {@code McpSyncServerCustomizer} changes the server
 * specification, and the list filter ({@code McpSyncListFilter}) only decides whether a tool is visible. Evidence:
 * the bytecode of spring-ai-mcp-annotations 2.0.4, spring-ai-mcp 2.0.4 and mcp-core
 * 2.1.1 ({@code javap}), and the spike report (SPIKE_REPORT.md, b and c).
 *
 * <p>Document (read): Spring AI reference "MCP Annotations - Server"
 * (<a href="https://docs.spring.io/spring-ai/reference/api/mcp/mcp-annotations-server.html">
 * https://docs.spring.io/spring-ai/reference/api/mcp/mcp-annotations-server.html</a>). It does not describe a
 * customization of the input schema ({@code additionalProperties}, enumerations); the attributes of
 * {@code @McpToolParam} are only {@code description} and {@code required}: the documentation has no such feature.
 * Its section on dynamic schemas says "Tools can accept {@code CallToolRequest} for runtime schema handling", that is
 * the tool takes {@code request.arguments()} (a {@code Map<String, Object>}) and handles the arguments itself; a
 * schema that changes while the server runs, like the common codes here, is handled at the arguments in the same way
 * the official documentation shows. The Javadoc of the MCP Java SDK was not opened; the SDK statements rest on {@code javap}.
 * The map form is the SDK's own type for a schema ({@code Tool.inputSchema()}); this class and {@code LiveSchema} are
 * the only places that hold it, and the edits are the minimum the catalog needs.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class SchemaDocument {

    private static final String PROPERTIES = "properties";
    private static final String DESCRIPTION = "description";
    private static final String DEFS = "$defs";

    private final Map<String, Object> root;

    /** A deep copy of the schema of the SDK, so the original (the base of later builds) is never edited. */
    static SchemaDocument copyOf(Map<String, Object> schema) {
        return new SchemaDocument(copy(schema));
    }

    Map<String, Object> toSdk() {
        return root;
    }

    /** No object accepts a key that its schema does not list; an object that already says what it accepts keeps it. */
    void closeObjects() {
        close(root);
    }

    /** Restricts the property to the values; no values leaves it as it is. */
    void restrict(String path, List<String> values) {
        if (!values.isEmpty()) {
            nodes(path).forEach(node -> node.put("enum", new ArrayList<>(values)));
        }
    }

    /** Names values of the property without closing it: {@code examples} is an annotation, so another value stays valid. */
    void suggest(String path, List<String> values) {
        nodes(path).forEach(node -> node.put("examples", new ArrayList<>(values)));
    }

    Optional<String> description(String path) {
        return nodes(path).stream().findFirst().map(node -> node.get(DESCRIPTION)).filter(String.class::isInstance)
                .map(String.class::cast);
    }

    void describe(String path, String text) {
        nodes(path).forEach(node -> node.put(DESCRIPTION, text));
    }

    void addResponseOptions(String fieldsDescription, String structuredDescription) {
        Map<String, Object> properties = Objects.requireNonNull(
                map(root.computeIfAbsent(PROPERTIES, ignored -> new SchemaNode())));
        properties.put(ResultOptions.FIELD_SELECTION_ARGUMENT, copy(Map.of("type", "array", "minItems", 1,
                "items", Map.of("type", "string", "maxLength", ResultOptions.MAX_PATH_LENGTH), DESCRIPTION, fieldsDescription)));
        properties.put(ResultOptions.STRUCTURED_ONLY, copy(Map.of("type", "boolean", DESCRIPTION, structuredDescription)));
    }

    boolean supportsField(String path) {
        return supports(root, StringUtils.delimitedListToStringArray(path, "."), 0);
    }

    /**
     * The paths of the fields under {@code prefix} (empty: the whole answer), two levels deep, each written from the root.
     * The keys of a free map have no names in the schema and are not listed.
     */
    List<String> fieldsBelow(String prefix) {
        Map<String, Object> node = root;
        for (String name : StringUtils.delimitedListToStringArray(prefix, ".")) {
            Map<String, Object> current = entry(node);
            Map<String, Object> properties = map(current.get(PROPERTIES));
            Map<String, Object> field = properties == null ? null : map(properties.get(name));
            node = field != null ? field : map(current.get("additionalProperties"));
            if (node == null) {
                return List.of();
            }
        }
        List<String> fields = new ArrayList<>();
        collect(node, prefix.isEmpty() ? "" : prefix + ".", 2, fields);
        return fields;
    }

    private void collect(Map<String, Object> node, String parent, int levels, List<String> fields) {
        Map<String, Object> properties = map(entry(node).get(PROPERTIES));
        if (properties == null || levels == 0) {
            return;
        }
        properties.forEach((name, value) -> {
            fields.add(parent + name);
            Map<String, Object> field = map(value);
            if (field != null) {
                collect(field, parent + name + '.', levels - 1, fields);
            }
        });
    }

    /** The definition of the node, and for a list that of its entries, because a path goes through a list. */
    private Map<String, Object> entry(Map<String, Object> node) {
        Map<String, Object> current = resolve(node);
        Map<String, Object> item = map(current.get("items"));
        return item == null ? current : entry(item);
    }

    private boolean supports(Map<String, Object> schema, String[] path, int index) {
        if (index == path.length) {
            return true;
        }
        Map<String, Object> current = resolve(schema);
        if (current.isEmpty()) {
            return true;
        }
        Map<String, Object> item = map(current.get("items"));
        if (item != null) {
            return supports(item, path, index);
        }
        Map<String, Object> properties = map(current.get(PROPERTIES));
        Map<String, Object> field = properties == null ? null : map(properties.get(path[index]));
        if (field != null) {
            return supports(field, path, index + 1);
        }
        Object additional = current.get("additionalProperties");
        if (Boolean.TRUE.equals(additional) || "object".equals(current.get("type")) && properties == null
                && additional == null) {
            return true;
        }
        Map<String, Object> additionalType = map(additional);
        return additionalType != null && supports(additionalType, path, index + 1);
    }

    /** Replaces every description with the result of the operator (the message keys become their texts). */
    void rewriteDescriptions(UnaryOperator<String> resolve) {
        rewrite(root, resolve);
    }

    /** Lets every property of an output hold null, which the output records produce for an absent value. */
    void allowNullProperties() {
        nullable(root);
    }

    void allowFieldSelection() {
        optional(root);
    }

    private static void optional(Map<String, Object> node) {
        node.remove("required");
        for (String key : List.of(PROPERTIES, DEFS, "patternProperties")) {
            Map<String, Object> properties = map(node.get(key));
            if (properties != null) {
                properties.values().forEach(value -> visit(value, SchemaDocument::optional));
            }
        }
        for (String key : List.of("items", "additionalProperties", "anyOf", "oneOf", "allOf")) {
            visit(node.get(key), SchemaDocument::optional);
        }
    }

    /** Wraps the current output object schema inside the standard {@code ApiResult.v1} envelope schema. */
    void wrapAsApiResult() {
        Object schemaUri = root.remove("$schema");
        Object defs = root.remove(DEFS);
        Map<String, Object> dataSchema = copy(root);
        dataSchema.put("type", "object");

        Map<String, Object> issueProps = new LinkedHashMap<>();
        issueProps.put("path", Map.of("type", "string"));
        issueProps.put("reason", Map.of("type", "string"));
        issueProps.put("allowed", Map.of("type", "array", "items", Map.of("type", "string")));
        Map<String, Object> issueSchema = closedObjectSchema(issueProps);

        Map<String, Object> errorProps = new LinkedHashMap<>();
        errorProps.put("code", Map.of("type", "string"));
        errorProps.put("message", Map.of("type", "string"));
        errorProps.put("details", Map.of("type", "object"));
        errorProps.put("issues", Map.of("type", "array", "items", issueSchema));
        Map<String, Object> errorSchema = closedObjectSchema(errorProps);

        Map<String, Object> envelopeProps = new LinkedHashMap<>();
        envelopeProps.put("schemaVersion", Map.of("type", "string"));
        envelopeProps.put("ok", Map.of("type", "boolean"));
        envelopeProps.put("data", dataSchema);
        envelopeProps.put("error", errorSchema);

        root.clear();
        if (schemaUri != null) {
            root.put("$schema", schemaUri);
        }
        if (defs != null) {
            root.put(DEFS, defs);
        }
        root.put("type", "object");
        root.put("additionalProperties", Boolean.FALSE);
        root.put("required", List.of("schemaVersion", "ok"));
        root.put(PROPERTIES, copy(envelopeProps));
    }

    private static Map<String, Object> closedObjectSchema(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("additionalProperties", Boolean.FALSE);
        schema.put(PROPERTIES, properties);
        return schema;
    }

    private List<Map<String, Object>> nodes(String path) {
        List<Map<String, Object>> current = List.of(root);
        for (SlotPath.Segment segment : SlotPath.parse(path)) {
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> node : current) {
                for (Map<String, Object> candidate : variants(resolve(node))) {
                    Map<String, Object> properties = map(candidate.get(PROPERTIES));
                    Map<String, Object> field = map(properties == null ? null : properties.get(segment.name()));
                    if (field == null) {
                        continue;
                    }
                    Map<String, Object> target = segment.item() ? map(resolve(field).get("items")) : field;
                    if (target != null) {
                        next.addAll(segment.selectsVariant() ? branches(target, segment) : List.of(resolve(target)));
                    }
                }
            }
            if (next.isEmpty()) {
                return List.of();
            }
            current = next;
        }
        return current;
    }

    /**
     * The branches of the union at {@code union} that are the variant the step names: those whose type key holds that
     * name as its constant. The generator gives a variant as its definition and the constant of the type key, merged
     * into one object or side by side in an {@code allOf}, the definition inline or as a {@code $ref}.
     */
    private List<Map<String, Object>> branches(Map<String, Object> union, SlotPath.Segment segment) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> resolved = resolve(union);
        for (String keyword : List.of("anyOf", "oneOf")) {
            if (resolved.get(keyword) instanceof List<?> alternatives) {
                for (Object alternative : alternatives) {
                    Map<String, Object> branch = map(alternative);
                    String key = segment.typeKey();
                    String name = segment.typeName();
                    if (branch != null && key != null && name != null && names(branch, key, name)) {
                        out.addAll(parts(branch));
                    }
                }
            }
        }
        return out;
    }

    /** The objects a branch is made of: the branch, its definition, and the definition of each part of its {@code allOf}. */
    private List<Map<String, Object>> parts(Map<String, Object> branch) {
        List<Map<String, Object>> parts = new ArrayList<>(List.of(branch));
        Map<String, Object> definition = resolve(branch);
        if (definition != branch) {
            parts.add(definition);
        }
        if (branch.get("allOf") instanceof List<?> all) {
            for (Object part : all) {
                Map<String, Object> object = map(part);
                if (object != null) {
                    parts.add(resolve(object));
                }
            }
        }
        return parts;
    }

    /** Whether a part of the branch holds {@code name} as the constant of the type key. */
    private boolean names(Map<String, Object> branch, String key, String name) {
        for (Map<String, Object> part : parts(branch)) {
            Map<String, Object> properties = map(part.get(PROPERTIES));
            Map<String, Object> typeKey = properties == null ? null : map(properties.get(key));
            if (typeKey != null && (Objects.equals(name, typeKey.get("const"))
                    || Objects.equals(List.of(name), typeKey.get("enum")))) {
                return true;
            }
        }
        return false;
    }

    private List<Map<String, Object>> variants(Map<String, Object> resolved) {
        for (String keyword : List.of("anyOf", "oneOf")) {
            if (resolved.get(keyword) instanceof List<?> branches && !branches.isEmpty()) {
                List<Map<String, Object>> out = new ArrayList<>(branches.size());
                for (Object branch : branches) {
                    Map<String, Object> branchMap = map(branch);
                    if (branchMap != null) {
                        out.add(resolve(branchMap));
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            }
        }
        return List.of(resolved);
    }

    /** The definition a {@code $ref} points to, or the node itself. */
    private Map<String, Object> resolve(Map<String, Object> node) {
        Object ref = node.get("$ref");
        if (ref instanceof String text && text.startsWith("#/" + DEFS + "/")) {
            Map<String, Object> defs = map(root.get(DEFS));
            Map<String, Object> target = defs == null ? null : map(defs.get(text.substring(("#/" + DEFS + "/").length())));
            return target == null ? node : target;
        }
        return node;
    }

    private static void close(Map<String, Object> node) {
        // an object without listed properties is a map of free keys (a Map argument); it stays open
        if ("object".equals(node.get("type")) && node.containsKey(PROPERTIES)
                && !node.containsKey("additionalProperties")) {
            node.put("additionalProperties", Boolean.FALSE);
        }
        for (Object value : List.copyOf(node.values())) {
            visit(value, SchemaDocument::close);
        }
    }

    private static void rewrite(Map<String, Object> node, UnaryOperator<String> resolve) {
        for (Map.Entry<String, Object> entry : node.entrySet()) {
            if (DESCRIPTION.equals(entry.getKey()) && entry.getValue() instanceof String text) {
                entry.setValue(resolve.apply(text));
            } else {
                visit(entry.getValue(), child -> rewrite(child, resolve));
            }
        }
    }

    private static void nullable(Map<String, Object> node) {
        Map<String, Object> properties = map(node.get(PROPERTIES));
        if (properties != null) {
            properties.values().forEach(property -> {
                Map<String, Object> schema = map(property);
                if (schema != null && schema.get("type") instanceof String type && !"null".equals(type)) {
                    schema.put("type", List.of(type, "null"));
                }
            });
        }
        for (Object value : List.copyOf(node.values())) {
            visit(value, SchemaDocument::nullable);
        }
    }

    private static void visit(@Nullable Object value, java.util.function.Consumer<Map<String, Object>> action) {
        Map<String, Object> map = map(value);
        if (map != null) {
            action.accept(map);
        } else if (value instanceof List<?> list) {
            list.forEach(element -> visit(element, action));
        }
    }

    /**
     * The value as an object of the schema, or null if it is not one. Every map of the document is a {@link SchemaNode}
     * (the copy makes it so), so the type is told by the class of the value and not by a cast.
     */
    private static @Nullable Map<String, Object> map(@Nullable Object value) {
        return value instanceof SchemaNode node ? node : null;
    }

    private static SchemaNode copy(Map<?, ?> source) {
        SchemaNode out = new SchemaNode();
        source.forEach((key, value) -> out.put(String.valueOf(key), copyValue(value)));
        return out;
    }

    private static Object copyValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return copy(map);
        }
        if (value instanceof List<?> list) {
            return new ArrayList<>(list.stream().map(SchemaDocument::copyValue).toList());
        }
        return value;
    }

    /** An object of a JSON schema: a map of keywords, and the class that tells the maps of the document from other values. */
    private static final class SchemaNode extends LinkedHashMap<String, Object> {

        @Serial
        private static final long serialVersionUID = 1L;
    }
}
