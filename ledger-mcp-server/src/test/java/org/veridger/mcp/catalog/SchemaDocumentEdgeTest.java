// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Edge-case unit tests for {@link SchemaDocument} and {@link LiveSchema} covering empty/open/typed-map
 * {@code supportsField} paths, missing {@code $defs} resolution, non-string metadata, recursive optionality, and
 * atomic live schema switching.
 */
@VeridgerKind("UNIT")
class SchemaDocumentEdgeTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6652")
    @Test
    @DisplayName("supportsField handles empty schemas, open objects, boolean additionalProperties, typed additionalProperties, and scalars")
    void supportsFieldAllSchemaShapes() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("anything", Map.of());
        properties.put("openObject", Map.of("type", "object"));
        properties.put("closedEmptyObject", Map.of("type", "object", "additionalProperties", Boolean.FALSE));
        properties.put("openWithProps", Map.of("type", "object", "properties", Map.of("known", Map.of("type", "string")),
                "additionalProperties", Boolean.TRUE));
        properties.put("typedMap", Map.of("type", "object", "additionalProperties", Map.of(
                "type", "object",
                "properties", Map.of("count", Map.of("type", "integer")))));
        properties.put("label", Map.of("type", "string"));

        SchemaDocument doc = SchemaDocument.copyOf(Map.of("type", "object", "properties", properties));

        assertThat(doc.supportsField("anything.deep.path")).isTrue();
        assertThat(doc.supportsField("openObject.anyKey.sub")).isTrue();
        assertThat(doc.supportsField("closedEmptyObject.anyKey")).isFalse();
        assertThat(doc.supportsField("openWithProps.known")).isTrue();
        assertThat(doc.supportsField("openWithProps.extraKey")).isTrue();
        assertThat(doc.supportsField("typedMap.dynamicKey.count")).isTrue();
        assertThat(doc.supportsField("typedMap.dynamicKey.missing")).isFalse();
        assertThat(doc.supportsField("label")).isTrue();
        assertThat(doc.supportsField("label.sub")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6653")
    @Test
    @DisplayName("resolve, description, rewriteDescriptions, allowNullProperties, and addResponseOptions handle absent $defs and non-string values")
    void resolveMetadataNullabilityAndResponseOptionsEdges() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("refWithoutDefs", Map.of("$ref", "#/$defs/Missing"));
        props.put("nonStringRef", Map.of("$ref", 123, "description", 99));
        props.put("alreadyListType", Map.of("type", List.of("string", "null"), "description", "key.list"));
        props.put("numericField", Map.of("type", "integer", "description", "key.num"));
        props.put("noDesc", Map.of("type", "boolean"));

        SchemaDocument doc = SchemaDocument.copyOf(Map.of("type", "object", "properties", props));

        assertThat(doc.description("refWithoutDefs.child")).isEmpty();
        assertThat(doc.description("nonStringRef")).isEmpty();
        assertThat(doc.description("noDesc")).isEmpty();
        assertThat(doc.description("openMap.child")).isEmpty();

        doc.rewriteDescriptions(key -> "resolved:" + key);
        assertThat(doc.description("alreadyListType")).contains("resolved:key.list");
        assertThat(doc.description("numericField")).contains("resolved:key.num");
        assertThat(doc.description("nonStringRef")).isEmpty();

        doc.allowNullProperties();
        Map<?, ?> rootProps = asMap(doc.toSdk().get("properties"));
        assertThat(asMap(rootProps.get("alreadyListType")).get("type")).isEqualTo(List.of("string", "null"));
        assertThat(asMap(rootProps.get("numericField")).get("type")).isEqualTo(List.of("integer", "null"));

        // addResponseOptions creates properties map when absent on root
        SchemaDocument bare = SchemaDocument.copyOf(Map.of("type", "object"));
        bare.addResponseOptions("select fields", "structured only");
        assertThat(bare.description("fields")).contains("select fields");
        assertThat(bare.description("structured_only")).contains("structured only");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6654")
    @Test
    @DisplayName("allowFieldSelection removes required recursively across properties, $defs, patternProperties, items, additionalProperties, anyOf, oneOf, and allOf")
    void allowFieldSelectionRemovesRequiredRecursively() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("type", "object");
        raw.put("required", List.of("a"));
        raw.put("$defs", Map.of("D", Map.of("type", "object", "required", List.of("d"))));
        raw.put("patternProperties", Map.of("^x_", Map.of("type", "object", "required", List.of("p"))));
        raw.put("items", Map.of("type", "object", "required", List.of("i")));
        raw.put("additionalProperties", Map.of("type", "object", "required", List.of("ap")));
        raw.put("anyOf", List.of(Map.of("type", "object", "required", List.of("any"))));
        raw.put("oneOf", List.of(Map.of("type", "object", "required", List.of("one"))));
        raw.put("allOf", List.of(Map.of("type", "object", "required", List.of("all"))));

        SchemaDocument doc = SchemaDocument.copyOf(raw);
        doc.allowFieldSelection();

        Map<String, Object> sdk = doc.toSdk();
        assertThat(sdk).doesNotContainKey("required");
        assertThat(asMap(asMap(sdk.get("$defs")).get("D")).containsKey("required")).isFalse();
        assertThat(asMap(asMap(sdk.get("patternProperties")).get("^x_")).containsKey("required")).isFalse();
        assertThat(asMap(sdk.get("items")).containsKey("required")).isFalse();
        assertThat(asMap(sdk.get("additionalProperties")).containsKey("required")).isFalse();
        assertThat(asMap(asList(sdk.get("anyOf")).getFirst()).containsKey("required")).isFalse();
        assertThat(asMap(asList(sdk.get("oneOf")).getFirst()).containsKey("required")).isFalse();
        assertThat(asMap(asList(sdk.get("allOf")).getFirst()).containsKey("required")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6655")
    @Test
    @DisplayName("LiveSchema delegates map lookups and atomically switches to a replacement schema")
    void liveSchemaAtomicallySwitchesUnderlyingMap() {
        LiveSchema live = new LiveSchema(Map.of("type", "object", "title", "v1"));

        assertThat(live).hasSize(2).containsEntry("type", "object").containsEntry("title", "v1");
        assertThat(live.containsKey("title")).isTrue();
        assertThat(live.containsKey("missing")).isFalse();
        assertThat(live.get("title")).isEqualTo("v1");
        assertThat(live.entrySet()).hasSize(2);

        live.switchTo(Map.of("type", "object", "title", "v2", "additionalProperties", Boolean.FALSE));

        assertThat(live).hasSize(3)
                .containsEntry("title", "v2")
                .containsEntry("additionalProperties", Boolean.FALSE);
    }

    private static Map<?, ?> asMap(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<?, ?>) value;
    }

    private static List<?> asList(Object value) {
        assertThat(value).isInstanceOf(List.class);
        return (List<?>) value;
    }
}
