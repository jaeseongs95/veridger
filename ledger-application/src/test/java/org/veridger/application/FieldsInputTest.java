// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.write.FieldsInput;
import org.veridger.domain.value.Patch;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

/**
 * SVC-DIG-02: JSON binding of {@link FieldsInput} (three-state patches: set, empty-to-clear, absent).
 */
@VeridgerKind("UNIT")
class FieldsInputTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1283")
    @Test
    @DisplayName("SVC-DIG-02: text is set, empty text clears, JSON null and omitted keys are absent")
    void threeStates() {
        FieldsInput fields = MAPPER.readValue("{\"title\":\"x\",\"owner_actor_id\":null,\"root_cause\":\"\"}",
                FieldsInput.class);

        assertThat(fields.title()).isEqualTo(Patch.set("x"));
        assertThat(fields.ownerActorId()).isEqualTo(Patch.absent());
        assertThat(fields.ownerActorId().mentioned()).isFalse();
        assertThat(fields.rootCause()).isEqualTo(Patch.set(""));
        assertThat(fields.rootCause().mentioned()).isTrue();
        assertThat(fields.projectId()).isEqualTo(Patch.absent());
        assertThat(fields.symptom()).isEqualTo(Patch.absent());
        assertThat(fields.criterionText()).isEqualTo(Patch.absent());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1284")
    @Test
    @DisplayName("SVC-DIG-02: empty object leaves every key absent; JSON null equals omitted")
    void emptyObject() {
        FieldsInput fields = MAPPER.readValue("{}", FieldsInput.class);

        assertThat(fields).isEqualTo(new FieldsInput(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null));
        assertThat(fields.title().mentioned()).isFalse();
        assertThat(MAPPER.readValue("{\"title\":null}", FieldsInput.class)).isEqualTo(fields);
        assertThat(MAPPER.readValue("{\"title\":\"\"}", FieldsInput.class).title()).isNotEqualTo(fields.title());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1279")
    @Test
    @DisplayName("SVC-DIG-02: map with null values converts identically to JSON text")
    void aMapIsConvertedLikeItsText() {
        Map<String, @Nullable Object> written = new LinkedHashMap<>();
        written.put("project_id", "p1");
        written.put("success_condition", null);
        written.put("origin_quote", "the words");

        FieldsInput fields = MAPPER.convertValue(written, FieldsInput.class);

        assertThat(fields.projectId()).isEqualTo(Patch.set("p1"));
        assertThat(fields.successCondition()).isEqualTo(Patch.absent());
        assertThat(fields.originQuote()).isEqualTo(Patch.set("the words"));
        assertThat(fields.originRef()).isEqualTo(Patch.absent());
        assertThat(fields).isEqualTo(MAPPER.readValue(
                "{\"project_id\":\"p1\",\"success_condition\":null,\"origin_quote\":\"the words\"}",
                FieldsInput.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1280")
    @Test
    @DisplayName("SVC-DIG-02: unknown keys and non-scalar values are refused")
    void unknownKeyAndWrongType() {
        assertThatThrownBy(() -> MAPPER.readValue("{\"titel\":\"x\"}", FieldsInput.class))
                .isInstanceOfSatisfying(UnrecognizedPropertyException.class,
                        refused -> assertThat(refused.getPropertyName()).isEqualTo("titel"));
        assertThatThrownBy(() -> MAPPER.readValue("{\"title\":{\"a\":1}}", FieldsInput.class))
                .isInstanceOfSatisfying(MismatchedInputException.class, refused -> {
                    assertThat(refused.getTargetType()).isEqualTo(String.class);
                    assertThat(refused.getPath().getFirst().getPropertyName()).isEqualTo("title");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1281")
    @Test
    @DisplayName("SVC-DIG-02: null passed to constructor component means absent")
    void nullInCodeMeansAbsent() {
        FieldsInput fields = new FieldsInput(Patch.set("p"), null, null, null, null, null, null, null, null, null,
                Patch.set(null), null, null, null, null, null, null, null, null);

        assertThat(fields.title()).isEqualTo(Patch.absent());
        assertThat(fields.projectId().mentioned()).isTrue();
        assertThat(fields.ownerActorId().mentioned()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1285")
    @Test
    @DisplayName("the fields of the flat save tools set the texts that are given (an empty one clears) and leave the "
            + "others and the keys of another kind of record absent")
    void theFieldsOfTheFlatTools() {
        assertThat(FieldsInput.issue("p", "t", "cat", "sev", "sym", "root", "own")).isEqualTo(new FieldsInput(
                Patch.set("p"), Patch.absent(), Patch.set("t"), Patch.set("cat"), Patch.set("sev"), Patch.set("sym"),
                Patch.set("root"), Patch.absent(), Patch.absent(), Patch.absent(), Patch.set("own"), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(),
                Patch.absent()));
        assertThat(FieldsInput.spec("p", "par", "t", "sum", "acc", "pri", "own", "ref", "quote")).isEqualTo(
                new FieldsInput(Patch.set("p"), Patch.set("par"), Patch.set("t"), Patch.absent(), Patch.absent(),
                        Patch.absent(), Patch.absent(), Patch.set("sum"), Patch.set("acc"), Patch.set("pri"),
                        Patch.set("own"), Patch.absent(), Patch.absent(), Patch.set("ref"), Patch.set("quote"),
                        Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent()));
        assertThat(FieldsInput.task("p", "t", "purpose", "success", "own", "ref", "quote")).isEqualTo(new FieldsInput(
                Patch.set("p"), Patch.absent(), Patch.set("t"), Patch.absent(), Patch.absent(), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.set("own"), Patch.set("purpose"),
                Patch.set("success"), Patch.set("ref"), Patch.set("quote"), Patch.absent(), Patch.absent(),
                Patch.absent(), Patch.absent()));
        assertThat(FieldsInput.criterion("p", "m", "goal", "code", "text")).isEqualTo(new FieldsInput(Patch.set("p"),
                Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.set("m"), Patch.set("goal"), Patch.set("code"),
                Patch.set("text")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1282")
    @Test
    @DisplayName("a text that is not given is not mentioned and an empty text is, in each flat tool")
    void noTextIsNotMentionedAndAnEmptyTextIs() {
        FieldsInput nothing = new FieldsInput(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);

        assertThat(FieldsInput.issue(null, null, null, null, null, null, null)).isEqualTo(nothing);
        assertThat(FieldsInput.spec(null, null, null, null, null, null, null, null, null)).isEqualTo(nothing);
        assertThat(FieldsInput.task(null, null, null, null, null, null, null)).isEqualTo(nothing);
        assertThat(FieldsInput.criterion(null, null, null, null, null)).isEqualTo(nothing);
        assertThat(FieldsInput.issue("", null, null, null, null, null, "").projectId()).isEqualTo(Patch.set(""));
        assertThat(FieldsInput.issue("", null, null, null, null, null, "").ownerActorId()).isEqualTo(Patch.set(""));
        assertThat(FieldsInput.criterion(null, "", null, null, null).milestone().mentioned()).isTrue();
        assertThat(FieldsInput.criterion(null, "", null, null, null).projectId().mentioned()).isFalse();
        assertThat(FieldsInput.text(null)).isEqualTo(Patch.absent());
        assertThat(FieldsInput.text("")).isEqualTo(Patch.set(""));
        assertThat(FieldsInput.text("x")).isEqualTo(Patch.set("x"));
    }
}
