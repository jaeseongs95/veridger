// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * The part of a JSON schema (an input or an output schema of a tool, which the SDK hands over as a map) that the
 * tests look at, as a record: the type, the properties, what is required, whether the object is closed, the
 * description, the enumeration, the constant, the items, the alternatives and the parts. A property is addressed by a
 * path of names separated by dots; an array item is the name followed by {@code []}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SchemaView(Object type, Map<String, SchemaView> properties, List<String> required,
        @Nullable Object additionalProperties, @Nullable String description, @JsonProperty("enum") List<String> allowed,
        List<String> examples, @Nullable SchemaView items, List<SchemaView> anyOf, @JsonProperty("$defs") Map<String, SchemaView> defs,
        @JsonProperty("$ref") @Nullable String ref, @JsonProperty("const") @Nullable Object constant,
        List<SchemaView> allOf) {

    public SchemaView(Object type, @Nullable Map<String, SchemaView> properties, @Nullable List<String> required,
            @Nullable Object additionalProperties, @Nullable String description,
            @Nullable List<String> allowed, @Nullable List<String> examples, @Nullable SchemaView items,
            @Nullable List<SchemaView> anyOf,
            @Nullable Map<String, SchemaView> defs, @Nullable String ref, @Nullable Object constant,
            @Nullable List<SchemaView> allOf) {
        this.type = type;
        this.properties = properties == null ? Map.of() : Map.copyOf(properties);
        this.required = required == null ? List.of() : List.copyOf(required);
        this.additionalProperties = additionalProperties;
        this.description = description;
        this.allowed = allowed == null ? List.of() : List.copyOf(allowed);
        this.examples = examples == null ? List.of() : List.copyOf(examples);
        this.items = items;
        this.anyOf = anyOf == null ? List.of() : List.copyOf(anyOf);
        this.defs = defs == null ? Map.of() : Map.copyOf(defs);
        this.ref = ref;
        this.constant = constant;
        this.allOf = allOf == null ? List.of() : List.copyOf(allOf);
    }

    /** Reads the schema the SDK holds as a map. */
    public static SchemaView of(JsonMapper mapper, Map<String, Object> schema) {
        return mapper.convertValue(schema, SchemaView.class);
    }

    /** This schema and every schema below it, definitions included. */
    public Stream<SchemaView> nodes() {
        return Stream.of(
                Stream.of(this),
                properties.values().stream().flatMap(SchemaView::nodes),
                Stream.ofNullable(items).flatMap(SchemaView::nodes),
                anyOf.stream().flatMap(SchemaView::nodes),
                defs.values().stream().flatMap(SchemaView::nodes)).flatMap(stream -> stream);
    }

    /** The nodes that declare properties: the objects of the schema. */
    public Stream<SchemaView> objects() {
        return nodes().filter(node -> !node.properties().isEmpty());
    }

    /** The schema at the path, or empty. */
    public Optional<SchemaView> at(String path) {
        int dot = path.indexOf('.');
        String head = dot < 0 ? path : path.substring(0, dot);
        boolean item = head.endsWith("[]");
        String name = item ? head.substring(0, head.length() - 2) : head;
        Optional<SchemaView> next = Optional.ofNullable(properties.get(name))
                .map(property -> item ? property.items() : property);
        return dot < 0 ? next : next.flatMap(node -> node.at(path.substring(dot + 1)));
    }

    /** The object does not accept a key that it does not list. */
    public boolean closed() {
        return Boolean.FALSE.equals(additionalProperties);
    }

    /** The names of the properties this schema lists. */
    public List<String> propertyNames() {
        return properties.keySet().stream().sorted().toList();
    }
}
