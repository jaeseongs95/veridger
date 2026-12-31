// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests covering argument parsing, boundary validation, subtree subsumption, automatic metadata preservation, and
 * edge-case projection branches of {@link ResultOptions}.
 */
@VeridgerKind("UNIT")
class ResultOptionsTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private static SchemaDocument sampleOutputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("id", Map.of("type", "string"));
        properties.put("optionalField", Map.of("type", "string"));
        properties.put("text", Map.of("type", "string"));
        properties.put("data", Map.of("type", "string"));
        properties.put("offsetBytes", Map.of("type", "integer"));
        properties.put("size", Map.of("type", "integer"));
        properties.put("totalBytes", Map.of("type", "integer"));
        properties.put("truncated", Map.of("type", "boolean"));
        properties.put("next_cursor", Map.of("type", "string"));
        properties.put("not_found", Map.of("type", "array", "items", Map.of("type", "string")));
        properties.put("nested", Map.of("type", "object", "properties", Map.of(
                "child", Map.of("type", "string"),
                "other", Map.of("type", "integer"))));
        properties.put("meta", Map.of("type", "object"));
        Map<String, Object> chain = Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of(
                "id", Map.of("type", "string"))));
        properties.put("chain", chain);
        properties.put("chain_truncated", Map.of("type", "boolean"));
        properties.put("details", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of(
                "chain", chain, "chain_truncated", Map.of("type", "boolean")))));
        properties.put("items", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of(
                "id", Map.of("type", "string"),
                "title", Map.of("type", "string")))));
        for (int i = 1; i <= 17; i++) {
            properties.put("f" + i, Map.of("type", "string"));
        }
        return SchemaDocument.copyOf(Map.of("type", "object", "properties", properties));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6647")
    @Test
    @DisplayName("null arguments and absent options return default options that leave output untouched")
    void nullArgumentsAndDefaults() {
        SchemaDocument schema = sampleOutputSchema();
        Object original = Map.of("id", "I-1", "text", "hello");

        ResultOptions fromNull = ResultOptions.parse(null, schema);
        assertThat(fromNull.structuredOnly()).isFalse();
        assertThat(fromNull.fields().project(original, mapper)).isSameAs(original);

        ResultOptions fromEmpty = ResultOptions.parse(Map.of(), schema);
        assertThat(fromEmpty.structuredOnly()).isFalse();
        assertThat(fromEmpty.fields().project(original, mapper)).isSameAs(original);

        ResultOptions structuredTrue = ResultOptions.parse(Map.of("structured_only", Boolean.TRUE), schema);
        assertThat(structuredTrue.structuredOnly()).isTrue();
        assertThat(structuredTrue.fields().project(original, mapper)).isSameAs(original);

        ResultOptions structuredFalse = ResultOptions.parse(Map.of("structured_only", Boolean.FALSE), schema);
        assertThat(structuredFalse.structuredOnly()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6648")
    @Test
    @DisplayName("parse rejects invalid structured_only types, invalid fields container, count bounds, element types, syntax, length, and "
            + "unknown paths")
    void parseValidationBoundaries() {
        SchemaDocument schema = sampleOutputSchema();

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("structured_only", "true"), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("structured_only");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                        assertThat(issue.reasonArgs()).containsExactly("boolean");
                    });
                });

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", "id"), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("fields");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                            assertThat(issue.reasonArgs()).containsExactly("array");
                        }));

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of()), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("fields");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.REQUIRED);
                        }));

        List<String> many = IntStream.rangeClosed(1, 17).mapToObj(i -> "f" + i).toList();
        assertThat(ResultOptions.parse(Map.of("fields", many), schema).structuredOnly()).isFalse();

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", Collections.singletonList(null)), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("fields");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                            assertThat(issue.reasonArgs()).containsExactly("string");
                        }));

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of(42)), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE)));

        String overLimit = "a".repeat(121);
        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of(overLimit)), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
                            assertThat(issue.reasonArgs()).containsExactly("a".repeat(120));
                        }));

        for (String badSyntax : List.of("", "1startsWithDigit", "a..b", "a.b.c.d.e")) {
            assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of(badSyntax)), schema))
                    .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                            .satisfies(issue -> assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE)));
        }

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of("nested.unknownKey")), schema))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("fields");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
                            assertThat(issue.reasonArgs()).containsExactly("nested.unknownKey");
                        }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6649")
    @Test
    @DisplayName("selecting both a parent and its child path in either order projects the entire parent object")
    void parentSubsumesChildInEitherOrder() {
        SchemaDocument schema = sampleOutputSchema();
        Map<String, Object> payload = Map.of(
                "id", "I-1",
                "nested", Map.of("child", "c", "other", 99));

        ResultOptions childThenParent = ResultOptions.parse(
                Map.of("fields", List.of("nested.child", "nested")), schema);
        assertThat(childThenParent.fields().project(payload, mapper))
                .isEqualTo(Map.of("nested", Map.of("child", "c", "other", 99)));

        ResultOptions parentThenChild = ResultOptions.parse(
                Map.of("fields", List.of("nested", "nested.child")), schema);
        assertThat(parentThenChild.fields().project(payload, mapper))
                .isEqualTo(Map.of("nested", Map.of("child", "c", "other", 99)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6650")
    @Test
    @DisplayName("project preserves pagination, not_found, and artifact byte-window metadata according to selected fields")
    void projectMetadataPreservationRules() {
        SchemaDocument schema = sampleOutputSchema();

        Map<String, Object> pagedPayload = Map.of(
                "items", List.of(Map.of("id", "I-1", "title", "First"), Map.of("id", "I-2", "title", "Second")),
                "truncated", Boolean.TRUE,
                "next_cursor", "cur-2",
                "not_found", List.of("I-99"));
        ResultOptions itemsOnly = ResultOptions.parse(Map.of("fields", List.of("items.id")), schema);
        assertThat(itemsOnly.fields().project(pagedPayload, mapper)).isEqualTo(Map.of(
                "items", List.of(Map.of("id", "I-1"), Map.of("id", "I-2")),
                "truncated", Boolean.TRUE,
                "next_cursor", "cur-2",
                "not_found", List.of("I-99")));

        // Selecting items when truncated / next_cursor / not_found are absent omits them
        Map<String, Object> unpagedPayload = Map.of("items", List.of(Map.of("id", "I-1", "title", "Only")));
        assertThat(itemsOnly.fields().project(unpagedPayload, mapper))
                .isEqualTo(Map.of("items", List.of(Map.of("id", "I-1"))));

        // Artifact payload with totalBytes: selecting text OR data preserves offsetBytes, size, totalBytes
        Map<String, Object> artifactPayload = Map.of(
                "id", "A-1",
                "text", "hello",
                "data", "aGVsbG8=",
                "offsetBytes", 0,
                "size", 5,
                "totalBytes", 10);
        ResultOptions textOption = ResultOptions.parse(Map.of("fields", List.of("text")), schema);
        assertThat(textOption.fields().project(artifactPayload, mapper)).isEqualTo(Map.of(
                "text", "hello",
                "offsetBytes", 0,
                "size", 5,
                "totalBytes", 10));

        ResultOptions dataOption = ResultOptions.parse(Map.of("fields", List.of("data")), schema);
        assertThat(dataOption.fields().project(artifactPayload, mapper)).isEqualTo(Map.of(
                "data", "aGVsbG8=",
                "offsetBytes", 0,
                "size", 5,
                "totalBytes", 10));

        // Selecting id on artifact payload does NOT include byte-window fields
        ResultOptions idOption = ResultOptions.parse(Map.of("fields", List.of("id")), schema);
        assertThat(idOption.fields().project(artifactPayload, mapper)).isEqualTo(Map.of("id", "A-1"));

        // Selecting text when totalBytes is absent does NOT add byte-window fields
        Map<String, Object> plainTextPayload = Map.of("id", "N-1", "text", "plain");
        assertThat(textOption.fields().project(plainTextPayload, mapper)).isEqualTo(Map.of("text", "plain"));

        // Attachment transfer plans preserve transferUrl even when fields narrows the response
        SchemaDocument transferSchema = SchemaDocument.copyOf(Map.of("type", "object", "properties", Map.of(
                "attachmentId", Map.of("type", "string"),
                "downloadTicket", Map.of("type", "string"),
                "files", Map.of("type", "array"),
                "transferUrl", Map.of("type", "string"))));
        ResultOptions ticketOnly = ResultOptions.parse(Map.of("fields", List.of("downloadTicket")), transferSchema);
        Map<String, Object> downloadPlan = Map.of("downloadTicket", "tok", "transferUrl", "https://ledger.example");
        assertThat(ticketOnly.fields().project(downloadPlan, mapper))
                .isEqualTo(Map.of("downloadTicket", "tok", "transferUrl", "https://ledger.example"));

        ResultOptions idOnlyTransfer = ResultOptions.parse(Map.of("fields", List.of("attachmentId")), transferSchema);
        Map<String, Object> uploadPlan = Map.of("attachmentId", "att-1", "files", List.of(),
                "transferUrl", "https://ledger.example");
        assertThat(idOnlyTransfer.fields().project(uploadPlan, mapper))
                .isEqualTo(Map.of("attachmentId", "att-1", "transferUrl", "https://ledger.example"));

        // Non-transfer payload with transferUrl does not force transferUrl preservation
        Map<String, Object> unrelated = Map.of("attachmentId", "att-1", "transferUrl", "https://ledger.example");
        assertThat(idOnlyTransfer.fields().project(unrelated, mapper)).isEqualTo(Map.of("attachmentId", "att-1"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7970")
    @Test
    @DisplayName("a selected chain of decisions keeps the mark that it was cut, also in a list of records; an answer without the chain "
            + "does not get the mark")
    void aSelectedChainKeepsTheMarkThatItWasCut() {
        Map<String, Object> cut = Map.of("id", "D-1", "chain", List.of(Map.of("id", "D-2", "depth", 1)), "chain_truncated", true);
        Map<String, Object> narrowed = Map.of("chain", List.of(Map.of("id", "D-2")), "chain_truncated", true);

        assertThat(narrowed("chain.id", cut)).isEqualTo(narrowed);
        assertThat(narrowed("details.chain.id", Map.of("details", List.of(cut)))).isEqualTo(Map.of("details", List.of(narrowed)));
        assertThat(narrowed("id", cut)).isEqualTo(Map.of("id", "D-1"));
    }

    private Object narrowed(String field, Map<String, Object> output) {
        return ResultOptions.parse(Map.of("fields", List.of(field)), sampleOutputSchema()).fields().project(output, mapper);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6651")
    @Test
    @DisplayName("project handles null nested values, non-map scalar nested values, and absent optional properties")
    void projectEdgeValues() {
        SchemaDocument schema = sampleOutputSchema();
        Map<String, @Nullable Object> payload = new LinkedHashMap<>();
        payload.put("id", "I-1");
        payload.put("nested", null);
        payload.put("meta", "scalar-instead-of-object");

        ResultOptions options = ResultOptions.parse(
                Map.of("fields", List.of("id", "optionalField", "nested.child", "meta.sub")), schema);
        Map<String, @Nullable Object> expected = new LinkedHashMap<>();
        expected.put("id", "I-1");
        expected.put("nested", null);
        expected.put("meta", Map.of());

        assertThat(options.fields().project(payload, mapper)).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8718")
    @Test
    @DisplayName("a refused path is answered with the paths that the answer has below its longest known part, two levels deep")
    void aRefusedPathNamesThePathsThatTheAnswerHas() {
        SchemaDocument schema = SchemaDocument.copyOf(Map.of("type", "object",
                "$defs", Map.of("Case", Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")))),
                "properties", Map.of(
                        "version", Map.of("type", "integer"),
                        "deliverable_id", Map.of("type", "integer"),
                        "test_case", Map.of("$ref", "#/$defs/Case"),
                        "items", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of(
                                "title", Map.of("type", "string")))),
                        "counts", Map.of("type", "object", "additionalProperties", Map.of("type", "integer")))));

        assertThat(allowedFor("id", schema)).containsExactlyInAnyOrder(
                "version", "deliverable_id", "test_case", "test_case.id", "items", "items.title", "counts");
        assertThat(allowedFor("test_case.version", schema)).containsExactly("test_case.id");
        assertThat(allowedFor("items.name", schema)).containsExactly("items.title");
        assertThat(allowedFor("test_case.id.more", schema)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWRB03")
    @Test
    @DisplayName("an over-long path is searched for its known part only as far as the refusal repeats it")
    void anOverLongPathIsCutBeforeItIsSearched() {
        SchemaDocument schema = spy(sampleOutputSchema());

        assertThatThrownBy(() -> ResultOptions.parse(Map.of("fields", List.of("a.".repeat(10_000))), schema))
                .isInstanceOf(ValidationException.class);

        // one lookup for each part that the repeated path has, not for each of the 10000 parts
        verify(schema, atMost(ResultOptions.MAX_PATH_LENGTH)).supportsField(anyString());
    }

    private static List<String> allowedFor(String path, SchemaDocument schema) {
        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> ResultOptions.parse(Map.of("fields", List.of(path)), schema));
        return refused.issues().getFirst().allowed();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6626")
    @Test
    @DisplayName("ATA-048: param result_fields names the fields that always stay, and that structured_only turns the text into OK")
    void resultOptionTexts() throws IOException {
        Properties en = texts("/messages/mcp.properties");
        Properties ko = texts("/messages/mcp_ko.properties");

        for (Properties texts : List.of(en, ko)) {
            assertThat(texts.getProperty("param.result_fields"))
                    .contains("truncated", "next_cursor", "at_from", "at_to", "not_found", "chain_truncated");
        }
        assertThat(en.getProperty("param.structured_only")).contains("just OK", "only when the client reads structuredContent");
        assertThat(ko.getProperty("param.structured_only")).contains("OK", "structuredContent");
    }

    private static Properties texts(String resource) throws IOException {
        Properties texts = new Properties();
        try (Reader reader = new InputStreamReader(
                Objects.requireNonNull(ResultOptionsTest.class.getResourceAsStream(resource), resource), StandardCharsets.UTF_8)) {
            texts.load(reader);
        }
        return texts;
    }
}
