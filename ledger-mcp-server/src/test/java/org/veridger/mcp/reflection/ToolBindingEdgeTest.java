// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.reflection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
@VeridgerKind("UNIT")
class ToolBindingEdgeTest {

    private final JsonMapper bootMapper = JsonMapper.builder().build();
    private final ToolBindings bindings = new ToolBindings(bootMapper);

    public enum Color {
        RED, GREEN, BLUE
    }

    public record StrictItem(String label, @Nullable Integer count, @JsonIgnore @Nullable String secret) {
    }

    public record PositiveBox(int value) {
        public PositiveBox {
            if (value <= 0) {
                throw new IllegalArgumentException("value must be positive");
            }
        }
    }

    enum Besides {
        NONE, OTHER
    }

    public record NestedChoiceRecord(
            @Choice(from = Color.class) String color,
            @CommonCode(group = CodeGroup.ISSUE_SEVERITY, from = Besides.class, except = "OTHER") String severity) {
    }

    public record NestedListChoice(
            @Choice(from = Color.class) List<@Nullable String> tags,
            @Choice(from = Color.class) @Nullable String primary) {
    }

    public record FailingAccessorRecord(@Choice(from = Color.class) String color) {
        @Override
        public String color() {
            throw new IllegalStateException("accessor exploded");
        }
    }

    public static final class NonRecordVariant implements TaggedVariant {
        @JsonProperty("note")
        public @Nullable String note;
    }

    public static class ExtendedChoiceAdapter {

        @McpTool(name = "extended_choices", description = "Exercises nested record, list, and polymorphic @Choice edges.")
        public List<@Nullable Object> call(
                @McpToolParam(required = false) @Nullable NestedListChoice nestedList,
                @McpToolParam(required = false) @Nullable List<TaggedVariant> variants,
                @McpToolParam(required = false) @Nullable TaggedVariant singleVariant,
                @McpToolParam(required = false) @Nullable FailingAccessorRecord failing) {
            return Arrays.asList(nestedList, variants, singleVariant, failing);
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = VariantA.class, name = "alpha"),
        @JsonSubTypes.Type(value = VariantB.class, name = "beta"),
        @JsonSubTypes.Type(value = NonRecordVariant.class, name = "gamma_class")
    })
    public sealed interface TaggedVariant permits VariantA, VariantB, NonRecordVariant {
    }

    public record VariantA(String name) implements TaggedVariant {
    }

    public record VariantB(int size, @Choice(from = Color.class) @Nullable String accent) implements TaggedVariant {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
    public interface UntaggedVariant {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "op")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = CodedOp.class, name = "coded"),
        @JsonSubTypes.Type(value = ChosenOp.class, name = "chosen"),
        @JsonSubTypes.Type(value = PlainOp.class, name = "plain")
    })
    public sealed interface SharedKeyOp permits CodedOp, ChosenOp, PlainOp {
    }

    /** A variant whose kind is a common code. */
    public record CodedOp(@CommonCode(group = CodeGroup.TEST_CASE_KIND) String kind) implements SharedKeyOp {
    }

    /** A variant whose kind is a value of a closed set. */
    public record ChosenOp(@Choice(from = Color.class) String kind) implements SharedKeyOp {
    }

    /** A variant whose kind is free text. */
    public record PlainOp(String kind) implements SharedKeyOp {
    }

    public static class SharedKeyAdapter {

        @McpTool(name = "shared_keys", description = "Variants that hold a key of the same name with another meaning.")
        public List<@Nullable Object> call(@McpToolParam(required = false) @Nullable List<SharedKeyOp> ops,
                @McpToolParam(required = false) @Nullable SharedKeyOp single) {
            return Arrays.asList(ops, single);
        }
    }

    /** Components with a wire name of their own, and one whose annotation names none. */
    public record RenamedChoices(
            @JsonProperty("main_color") @Choice(from = Color.class) String mainColor,
            @JsonProperty(required = true) @Choice(from = Color.class) String second) {
    }

    /** A union whose type key has the default name of Jackson. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    @JsonSubTypes(@JsonSubTypes.Type(value = DefaultKeyVariant.class, name = "only"))
    public sealed interface DefaultKeyUnion permits DefaultKeyVariant {
    }

    public record DefaultKeyVariant(@Choice(from = Color.class) String color) implements DefaultKeyUnion {
    }

    public static class WireNameAdapter {

        @McpTool(name = "wire_names", description = "Keys whose wire name is not the Java name.")
        public List<@Nullable Object> call(@McpToolParam(required = false) @Nullable RenamedChoices renamed,
                @McpToolParam(required = false) @Nullable DefaultKeyUnion union) {
            return Arrays.asList(renamed, union);
        }
    }

    public static class SampleAdapter {

        @McpTool(name = "sample_bind", description = "Exercises argument binding.")
        public List<@Nullable Object> bindArgs(
                @McpToolParam String title,
                @McpToolParam(required = false) @Nullable Integer count,
                @McpToolParam(required = false) @Nullable List<StrictItem> items,
                @McpToolParam(required = false) @Nullable PositiveBox box,
                @McpToolParam(required = false) @Nullable TaggedVariant variant,
                @McpToolParam(required = false) @Nullable UntaggedVariant untagged,
                @McpToolParam(required = false) @Choice(from = Color.class) @Nullable String color,
                @McpToolParam(required = false) @Choice(from = Color.class) @Nullable List<String> colors,
                @McpToolParam(required = false) @Nullable NestedChoiceRecord recordWithChoice,
                @McpToolParam(required = false) @Nullable List<NestedChoiceRecord> recordsWithChoice,
                @Nullable String unannotated) {
            return Arrays.asList(title, count, items, box, variant, untagged, color, colors, recordWithChoice,
                    recordsWithChoice, unannotated);
        }

        @McpTool(name = "sample_optional", description = "Tool with only optional parameter.")
        public String optionalOnly(@McpToolParam(required = false) @Nullable String note) {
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

        private String secretMethod(String text) {
            return text;
        }
    }

    private ToolBinding find(Object adapter, String name) {
        return bindings.bind(adapter).stream()
                .filter(binding -> name.equals(binding.name()))
                .findFirst()
                .orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6748")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6749")
    @Test
    @DisplayName("structured arguments reject JSON strings while scalar String accepts text, and null array elements report indexed REQUIRED")
    void structuredStringRejectionAndNullArrayElements() {
        ToolBinding main = find(new SampleAdapter(), "sample_bind");

        assertThat(main.call(Map.of("title", "null"))).isEqualTo(
                Arrays.asList("null", null, null, null, null, null, null, null, null, null, null));
        assertThat(main.call(Map.of("title", "ok", "items", List.of(Map.of("label", "a", "count", 1)),
                "box", Map.of("value", 3)))).isEqualTo(
                Arrays.asList("ok", null, List.of(new StrictItem("a", 1, null)), new PositiveBox(3), null, null, null,
                        null, null, null, null));

        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", "[{\"label\":\"a\"}]")))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getCause()).isNull();
                    assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("items");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                        assertThat(issue.reasonArgs()).containsExactly("List");
                    });
                });

        List<@Nullable Object> withNull = Arrays.asList(Map.of("label", "first", "count", 1), null);
        assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", withNull)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("items[1]");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.REQUIRED);
                    }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6750")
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

        // A float or a text where an Integer is expected -> MismatchedInputException -> WRONG_TYPE with Integer
        for (Object count : List.of(1.5, "1")) {
            assertThatThrownBy(() -> main.call(Map.of("title", "ok", "items", List.of(Map.of("label", "x", "count", count)))))
                    .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).singleElement()
                            .satisfies(issue -> {
                                assertThat(issue.path()).isEqualTo("items[0].count");
                                assertThat(issue.reason()).isEqualTo(ValidationReason.WRONG_TYPE);
                                assertThat(issue.reasonArgs()).containsExactly("Integer");
                            }));
        }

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
                            assertThat(issue.allowed()).containsExactly("alpha", "beta", "gamma_class");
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6751")
    @Test
    @DisplayName("choice validation checks scalar strings, string lists, nested record metadata, and rejects empty @Choice sets")
    void choiceValidationAndMetadataCollection() {
        ToolBinding main = find(new SampleAdapter(), "sample_bind");

        assertThat(main.codeSlots()).extracting(CodeSlot::path)
                .containsExactly("recordWithChoice.severity", "recordsWithChoice[].severity");
        assertThat(main.codeSlots().getFirst().group()).isEqualTo(CodeGroup.ISSUE_SEVERITY);
        assertThat(main.codeSlots().getFirst().fixed()).containsExactly("NONE");
        assertThat(main.choiceSlots()).extracting(ChoiceSlot::path)
                .containsExactly("variant{kind=beta}.accent", "color", "colors[]", "recordWithChoice.color",
                        "recordsWithChoice[].color");

        // Valid scalar choice, list choice, nested record, list of records, and polymorphic subtype
        Map<String, Object> validArgs = new LinkedHashMap<>();
        validArgs.put("title", "ok");
        validArgs.put("color", "RED");
        validArgs.put("colors", List.of("GREEN", "BLUE"));
        validArgs.put("recordWithChoice", Map.of("color", "RED", "severity", "NONE"));
        validArgs.put("recordsWithChoice", List.of(Map.of("color", "BLUE", "severity", "NONE")));
        validArgs.put("variant", Map.of("kind", "beta", "size", 3, "accent", "GREEN"));
        assertThat(main.call(validArgs)).isEqualTo(Arrays.asList("ok", null, null, null, new VariantB(3, "GREEN"), null,
                "RED", List.of("GREEN", "BLUE"), new NestedChoiceRecord("RED", "NONE"),
                List.of(new NestedChoiceRecord("BLUE", "NONE")), null));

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6752")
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

        Method hidden = PrivateMethodHost.class.getDeclaredMethod("secretMethod", String.class);
        ToolBinding inaccessible = new ToolBinding("hidden_tool", new PrivateMethodHost(), hidden,
                List.of(), List.of(), List.of(), bootMapper);
        assertThatThrownBy(() -> inaccessible.call(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("hidden_tool")
                .hasMessageContaining("not callable")
                .hasCauseInstanceOf(IllegalAccessException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6753")
    @Test
    @DisplayName("choice validation handles nested @JsonProperty lists, null/empty collections, polymorphic subtypes without the slot, non-record variants, and failing accessors")
    void choiceValidationHandlesNestedListsPolymorphicSubtypesAndAccessorFailures() {
        ToolBinding extended = find(new ExtendedChoiceAdapter(), "extended_choices");

        // Empty list, null nested element, VariantA (lacks accent), NonRecordVariant (not a record), and null accent
        Map<String, Object> validMixed = new LinkedHashMap<>();
        validMixed.put("nestedList", Map.of("tags", Arrays.asList(null, "RED")));
        validMixed.put("variants", List.of(
                Map.of("kind", "alpha", "name", "only-a"),
                Map.of("kind", "gamma_class", "note", "plain-class"),
                Map.of("kind", "beta", "size", 2)));
        validMixed.put("singleVariant", Map.of("kind", "alpha", "name", "single-a"));
        List<?> mixed = (List<?>) extended.call(validMixed);
        assertThat(mixed.get(0)).isEqualTo(new NestedListChoice(Arrays.asList(null, "RED"), null));
        List<?> variants = (List<?>) mixed.get(1);
        assertThat(variants).hasSize(3);
        assertThat(variants.get(0)).isEqualTo(new VariantA("only-a"));
        assertThat(variants.get(1)).isInstanceOfSatisfying(NonRecordVariant.class,
                variant -> assertThat(variant.note).isEqualTo("plain-class"));
        assertThat(variants.get(2)).isEqualTo(new VariantB(2, null));
        assertThat(mixed.get(2)).isEqualTo(new VariantA("single-a"));

        // Empty nested list and empty variants list, plus non-record singleVariant
        List<?> empty = (List<?>) extended.call(Map.of(
                "nestedList", Map.of("tags", List.of(), "primary", "GREEN"),
                "variants", List.of(),
                "singleVariant", Map.of("kind", "gamma_class", "note", "non-record")));
        assertThat(empty.get(0)).isEqualTo(new NestedListChoice(List.of(), "GREEN"));
        assertThat(empty.get(1)).isEqualTo(List.of());
        assertThat(empty.get(2)).isInstanceOfSatisfying(NonRecordVariant.class,
                variant -> assertThat(variant.note).isEqualTo("non-record"));

        // Invalid nested list choice, invalid nested scalar choice, and mixed list with null + VariantA + invalid VariantB
        Map<String, Object> invalidMixed = new LinkedHashMap<>();
        invalidMixed.put("nestedList", Map.of("tags", List.of("RED", "VIOLET"), "primary", "TEAL"));
        invalidMixed.put("variants", Arrays.asList(
                null,
                Map.of("kind", "alpha", "name", "skip-me"),
                Map.of("kind", "beta", "size", 5, "accent", "MAGENTA")));
        assertThatThrownBy(() -> extended.call(invalidMixed))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).containsExactly(
                        new ValidationIssue("variants[0]", ValidationReason.REQUIRED, List.of(), List.of()),
                        new ValidationIssue("nestedList.tags", ValidationReason.UNKNOWN_VALUE, List.of("VIOLET"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("nestedList.primary", ValidationReason.UNKNOWN_VALUE, List.of("TEAL"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("variants[2].accent", ValidationReason.UNKNOWN_VALUE, List.of("MAGENTA"),
                                List.of("RED", "GREEN", "BLUE"))));

        // Record accessor throwing during choice inspection wraps InvocationTargetException in IllegalStateException
        assertThatThrownBy(new FailingAccessorRecord("RED")::color).hasMessage("accessor exploded");
        assertThatThrownBy(() -> extended.call(Map.of("failing", Map.of("color", "RED"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("extended_choices")
                .hasMessageContaining("cannot read component color")
                .hasCauseInstanceOf(java.lang.reflect.InvocationTargetException.class)
                .hasRootCauseMessage("accessor exploded");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6903")
    @Test
    @DisplayName("a key that several variants of a union hold is the place of a code or a choice only in the variant that "
            + "declares it: the slots name the variant, and a value of another variant is never checked against them")
    void aKeyOfAVariantIsThePlaceOfThatVariantOnly() {
        ToolBinding shared = find(new SharedKeyAdapter(), "shared_keys");

        assertThat(shared.codeSlots()).extracting(CodeSlot::path)
                .containsExactly("ops[]{op=coded}.kind", "single{op=coded}.kind");
        assertThat(shared.choiceSlots()).extracting(ChoiceSlot::path)
                .containsExactly("ops[]{op=chosen}.kind", "single{op=chosen}.kind");

        // a plain op holds free text and a coded op holds a code: neither is checked against the choice of the chosen op
        assertThat(shared.call(Map.of("ops", List.of(
                Map.of("op", "plain", "kind", "anything"),
                Map.of("op", "coded", "kind", "UNIT"),
                Map.of("op", "chosen", "kind", "RED")),
                "single", Map.of("op", "plain", "kind", "free text")))).isEqualTo(List.of(
                List.of(new PlainOp("anything"), new CodedOp("UNIT"), new ChosenOp("RED")), new PlainOp("free text")));

        assertThatThrownBy(() -> shared.call(Map.of("ops", List.of(
                Map.of("op", "plain", "kind", "PINK"),
                Map.of("op", "chosen", "kind", "PINK")),
                "single", Map.of("op", "chosen", "kind", "TEAL"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).containsExactly(
                        new ValidationIssue("ops[1].kind", ValidationReason.UNKNOWN_VALUE, List.of("PINK"),
                                List.of("RED", "GREEN", "BLUE")),
                        new ValidationIssue("single.kind", ValidationReason.UNKNOWN_VALUE, List.of("TEAL"),
                                List.of("RED", "GREEN", "BLUE"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6904")
    @Test
    @DisplayName("a path names the variant of a union after it, and a malformed variant step is refused")
    void slotPathsNameTheVariant() {
        assertThat(SlotPath.variant("ops[]", "op", "test_case_save")).isEqualTo("ops[]{op=test_case_save}");
        assertThat(SlotPath.parse("ops[]{op=test_case_save}.kind")).containsExactly(
                new SlotPath.Segment("ops", true, "op", "test_case_save"),
                new SlotPath.Segment("kind", false, null, null));
        assertThat(SlotPath.parse("fields.category")).extracting(SlotPath.Segment::selectsVariant)
                .containsExactly(false, false);
        assertThatThrownBy(() -> SlotPath.parse("ops[]{op}.kind")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SlotPath.parse("ops[]{op=x.kind")).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6905")
    @Test
    @DisplayName("a slot is addressed by the key on the wire: the name of @JsonProperty, the component when it names none, and the "
            + "default type key of a union that names none; an issue names the same key")
    void slotsUseTheKeysOfTheWire() {
        ToolBinding binding = find(new WireNameAdapter(), "wire_names");

        assertThat(binding.choiceSlots()).extracting(ChoiceSlot::path)
                .containsExactly("renamed.main_color", "renamed.second", "union{@type=only}.color");
        assertThat(binding.call(Map.of("renamed", Map.of("main_color", "RED", "second", "BLUE"),
                "union", Map.of("@type", "only", "color", "GREEN"))))
                .isEqualTo(List.of(new RenamedChoices("RED", "BLUE"), new DefaultKeyVariant("GREEN")));
        assertThatThrownBy(() -> binding.call(Map.of(
                "renamed", Map.of("main_color", "PINK", "second", "TEAL"),
                "union", Map.of("@type", "only", "color", "GREY"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues())
                        .extracting(ValidationIssue::path)
                        .containsExactly("renamed.main_color", "renamed.second", "union.color"));
        assertThatThrownBy(() -> binding.call(Map.of("union", Map.of("color", "RED"))))
                .isInstanceOfSatisfying(ValidationException.class, ex -> assertThat(ex.issues()).containsExactly(
                        new ValidationIssue("union.@type", ValidationReason.REQUIRED, List.of(), List.of())));
    }
}
