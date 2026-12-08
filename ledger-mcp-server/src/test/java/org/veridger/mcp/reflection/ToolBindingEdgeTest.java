// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests covering parameter validation, Jackson error mapping, polymorphic type-id errors, closed-set choice
 * checks, and reflective exception unwrapping in {@link ToolBinding} and {@link ToolBindings}.
 */
class ToolBindingEdgeTest {

    private final JsonMapper bootMapper = JsonMapper.builder().build();
    private final ToolBindings bindings = new ToolBindings(bootMapper);

    public enum Color {
        RED, GREEN, BLUE
    }

    public record StrictItem(String label, Integer count, @JsonIgnore String secret) {
    }

    public record PositiveBox(int value) {
        public PositiveBox {
            if (value <= 0) {
                throw new IllegalArgumentException("value must be positive");
            }
        }
    }

    public record NestedChoiceRecord(
            @Choice(from = Color.class) String color,
            @CommonCode(group = CodeGroup.ISSUE_SEVERITY, fixed = "NONE") String severity) {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = VariantA.class, name = "alpha"),
        @JsonSubTypes.Type(value = VariantB.class, name = "beta")
    })
    public sealed interface TaggedVariant permits VariantA, VariantB {
    }

    public record VariantA(String name) implements TaggedVariant {
    }

    public record VariantB(int size, @Choice(from = Color.class) String accent) implements TaggedVariant {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
    public interface UntaggedVariant {
    }

    public static class SampleAdapter {

        @McpTool(name = "sample_bind", description = "Exercises argument binding.")
        public String bindArgs(
                @McpToolParam(required = true) String title,
                @McpToolParam(required = false) Integer count,
                @McpToolParam(required = false) List<StrictItem> items,
                @McpToolParam(required = false) PositiveBox box,
                @McpToolParam(required = false) TaggedVariant variant,
                @McpToolParam(required = false) UntaggedVariant untagged,
                @McpToolParam(required = false) @Choice(from = Color.class) String color,
                @McpToolParam(required = false) @Choice(from = Color.class) List<String> colors,
                @McpToolParam(required = false) NestedChoiceRecord recordWithChoice,
                @McpToolParam(required = false) List<NestedChoiceRecord> recordsWithChoice,
                String unannotated) {
            return title + ":" + count + ":" + unannotated;
        }

        @McpTool(name = "sample_optional", description = "Tool with only optional parameter.")
        public String optionalOnly(@McpToolParam(required = false) String note) {
            return note == null ? "none" : note;
        }

        @McpTool(name = "sample_runtime", description = "Throws a RuntimeException.")
        public String failRuntime() {
            throw new IllegalArgumentException("boom runtime");
        }

        @McpTool(name = "sample_error", description = "Throws an AssertionError.")
        public String failError() {
            throw new AssertionError("boom error");
        }

        @McpTool(name = "sample_checked", description = "Throws a checked IOException.")
        public String failChecked() throws IOException {
            throw new IOException("boom checked");
        }
    }

    public static class EmptyChoiceAdapter {

        @McpTool(name = "empty_choice", description = "Invalid empty choice.")
        public String emptyChoice(
                @McpToolParam(required = false)
                @Choice(from = IssueStatus.class, only = "VERIFIED", verification = Choice.Verification.EXCLUDED)
                String status) {
            return status;
        }
    }

    private static final class PrivateMethodHost {

        private String secretMethod() {
            return "hidden";
        }
    }

    private ToolBinding find(Object adapter, String name) {
        return bindings.bind(adapter).stream()
                .filter(binding -> name.equals(binding.name()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("null arguments default to empty map, response options are ignored, and unknown keys are reported sorted")
    void nullArgumentsResponseOptionsAndUnknownKeys() {
        SampleAdapter adapter = new SampleAdapter();
        ToolBinding optional = find(adapter, "sample_optional");
        ToolBinding main = find(adapter, "sample_bind");

        assertThat(optional.call(null)).isEqualTo("none");
        assertThat(optional.call(Map.of("fields", List.of("a"), "structured_only", true),
                Set.of("fields", "structured_only"))).isEqualTo("none");

        assertThatThrownBy(() -> main.call(Map.of("zeta", 1, "alpha", 2, "fields", List.of("x")), Set.of("fields")))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(ex.getCause()).isNull();
                    assertThat(ex.issues()).containsExactly(
                            new ValidationIssue("alpha", ValidationReason.UNKNOWN_ARGUMENT, List.of(), List.of()),
                            new ValidationIssue("zeta", ValidationReason.UNKNOWN_ARGUMENT, List.of(), List.of()),
                            new ValidationIssue("title", ValidationReason.REQUIRED, List.of(), List.of()));
                });
    }

    @Test
    @DisplayName("structured arguments reject JSON strings while scalar String accepts text, and null array elements report indexed REQUIRED")
    void structuredStringRejectionAndNullArrayElements() {
        ToolBinding main = find(new SampleAdapter(), "sample_bind");

        assertThat(main.call(Map.of("title", "null"))).isEqualTo("null:null:null");

        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", "[{\"label\":\"a\"}]")))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getCause()).isNull();
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("items");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                        assertThat(issue.reasonArgs()).containsExactly("List");
                    });
                });

        List<Object> withNull = Arrays.asList(Map.of("label", "first", "count", 1), null);
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", withNull)))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("items[1]");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.REQUIRED);
                    });
                });
    }

    @Test
    @DisplayName("Jackson binding failures map unknown properties, ignored properties, type mismatches, polymorphic type IDs, and instantiation errors")
    void jacksonErrorMappingAndNestedPaths() {
        ToolBinding main = find(new SampleAdapter(), "sample_bind");

        // Unknown property inside nested list item -> PropertyBindingException -> UNKNOWN_ARGUMENT at items[0].extra
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", List.of(Map.of("label", "x", "extra", 1)))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getCause()).isInstanceOf(JacksonException.class);
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("items[0].extra");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_ARGUMENT);
                    });
                });

        // @JsonIgnore property -> FAIL_ON_IGNORED_PROPERTIES -> PropertyBindingException -> UNKNOWN_ARGUMENT
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", List.of(Map.of("label", "x", "secret", "s")))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("items[0].secret");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_ARGUMENT);
                        }));

        // Float where Integer expected -> MismatchedInputException -> WRONG_TYPE with Integer
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", List.of(Map.of("label", "x", "count", 1.5)))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("items[0].count");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                            assertThat(issue.reasonArgs()).containsExactly("Integer");
                        }));

        // Polymorphic @JsonTypeInfo + @JsonSubTypes missing discriminator -> REQUIRED at variant.kind
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "variant", Map.of("name", "a"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("variant.kind");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.REQUIRED);
                        }));

        // Polymorphic @JsonTypeInfo + @JsonSubTypes unknown discriminator -> UNKNOWN_VALUE with subtype names
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "variant", Map.of("kind", "gamma"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("variant.kind");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
                            assertThat(issue.reasonArgs()).containsExactly("gamma");
                            assertThat(issue.allowed()).containsExactly("alpha", "beta");
                        }));

        // Polymorphic @JsonTypeInfo WITHOUT @JsonSubTypes -> InvalidTypeIdException falls back to INVALID_JSON
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "untagged", Map.of("kind", "unknown"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                        .satisfies(issue -> {
                            assertThat(issue.path()).isEqualTo("untagged");
                            assertThat(issue.reason()).isEqualTo(ValidationReason.INVALID_JSON);
                        }));

        // Record compact constructor throwing IllegalArgumentException -> ValueInstantiationException -> INVALID_JSON
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "box", Map.of("value", 0))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getCause()).isInstanceOf(JacksonException.class);
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("box");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.INVALID_JSON);
                    });
                });
    }

    @Test
    @DisplayName("choice validation checks scalar strings, string lists, nested record metadata, and rejects empty @Choice sets")
    void choiceValidationAndMetadataCollection() {
        ToolBinding main = find(new SampleAdapter(), "sample_bind");

        assertThat(main.codeSlots()).extracting(CodeSlot::path)
                .containsExactly("recordWithChoice.severity", "recordsWithChoice[].severity");
        assertThat(main.codeSlots().getFirst().group()).isEqualTo(CodeGroup.ISSUE_SEVERITY);
        assertThat(main.codeSlots().getFirst().fixed()).containsExactly("NONE");
        assertThat(main.choiceSlots()).extracting(ChoiceSlot::path)
                .containsExactly("variant.accent", "color", "colors[]", "recordWithChoice.color",
                        "recordsWithChoice[].color");

        // Valid scalar choice, list choice, nested record, list of records, and polymorphic subtype
        Map<String, Object> validArgs = new LinkedHashMap<>();
        validArgs.put("title", "ok");
        validArgs.put("color", "RED");
        validArgs.put("colors", List.of("GREEN", "BLUE"));
        validArgs.put("recordWithChoice", Map.of("color", "RED", "severity", "NONE"));
        validArgs.put("recordsWithChoice", List.of(Map.of("color", "BLUE", "severity", "NONE")));
        validArgs.put("variant", Map.of("kind", "beta", "size", 3, "accent", "GREEN"));
        assertThat(main.call(validArgs)).isEqualTo("ok:null:null");

        // Invalid scalar, list, nested record, record-list, and subtype @Choice values produce UNKNOWN_VALUE
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "color", "PURPLE",
                "colors", List.of("RED", "YELLOW"),
                "recordWithChoice", Map.of("color", "ORANGE", "severity", "NONE"),
                "recordsWithChoice", List.of(Map.of("color", "RED"), Map.of("color", "CYAN")),
                "variant", Map.of("kind", "beta", "size", 1, "accent", "PINK"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).containsExactly(
                        new ValidationIssue("variant.accent", ValidationReason.UNKNOWN_VALUE, List.of("PINK"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("color", ValidationReason.UNKNOWN_VALUE, List.of("PURPLE"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("colors", ValidationReason.UNKNOWN_VALUE, List.of("YELLOW"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("recordWithChoice.color", ValidationReason.UNKNOWN_VALUE, List.of("ORANGE"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("recordsWithChoice[1].color", ValidationReason.UNKNOWN_VALUE,
                                List.of("CYAN"), List.of("RED", "GREEN", "BLUE"))));

        // @Choice that filters out every constant throws IllegalStateException at bind time
        assertThatThrownBy(() -> bindings.bind(new EmptyChoiceAdapter()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allows nothing");
    }

    @Test
    @DisplayName("reflective invocation unwraps RuntimeException and Error, wraps checked exceptions, and wraps IllegalAccessException")
    void reflectiveInvocationExceptionHandling() throws NoSuchMethodException {
        SampleAdapter adapter = new SampleAdapter();

        ToolBinding runtimeTool = find(adapter, "sample_runtime");
        assertThatThrownBy(() -> runtimeTool.call(Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("boom runtime");

        ToolBinding errorTool = find(adapter, "sample_error");
        assertThatThrownBy(() -> errorTool.call(Map.of()))
                .isInstanceOf(AssertionError.class)
                .hasMessage("boom error");

        ToolBinding checkedTool = find(adapter, "sample_checked");
        assertThatThrownBy(() -> checkedTool.call(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sample_checked")
                .hasMessageContaining("checked exception")
                .hasCauseInstanceOf(IOException.class);

        Method hidden = PrivateMethodHost.class.getDeclaredMethod("secretMethod");
        ToolBinding inaccessible = new ToolBinding("hidden_tool", new PrivateMethodHost(), hidden,
                List.of(), List.of(), List.of(), bootMapper);
        assertThatThrownBy(() -> inaccessible.call(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("hidden_tool")
                .hasMessageContaining("not callable")
                .hasCauseInstanceOf(IllegalAccessException.class);
    }
}
