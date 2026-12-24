// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

/** The values a caller gives for the attributes of a project. */
@VeridgerKind("UNIT")
class ProjectAttrInputTest {

    private static final ActorId AUTHOR = ActorId.ofStored("owner");

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static CodeCatalog projectKindCatalog() {
        return new CodeCatalog(CodeGroup.PROJECT_KIND, List.of(
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", "Web", null, null, 1,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR),
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("CLI"), "CLI", "CLI", null, null, 2,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR),
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("API"), "API", "API", null, null, 3,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR)));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2219")
    void projectAttrInputValidatesEmptyNonCodeTextLengthAndCodeConstraints() {
        ProjectAttrInput fromNulls = new ProjectAttrInput("note", null, "   ");
        assertThat(fromNulls.values()).isEmpty();
        assertThat(fromNulls.main()).isNull();

        ProjectAttrInput filtered = new ProjectAttrInput("kind", Arrays.asList(null, "  ", " WEB "), " WEB ");
        assertThat(filtered.values()).containsExactly("WEB");
        assertThat(filtered.main()).isEqualTo("WEB");

        assertThat(ProjectAttrInput.single("note", null).values()).isEmpty();
        assertThat(ProjectAttrInput.single("note", "hello").values()).containsExactly("hello");

        ProjectAttrDef requiredText = ProjectAttrDef.of("owner_team", "담당팀", "Team", AttributeFormat.TEXT, null,
                false, false, true, false, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef optionalText = ProjectAttrDef.of("memo", "메모", "Memo", AttributeFormat.TEXT, null,
                false, false, false, false, 1, null, null, 2, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef multiCodeWithMain = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, true, false, false, 2, null, null, 3, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef multiCodeNoMain = ProjectAttrDef.of("tags", "태그", "Tags", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, false, false, false, 2, null, null, 4, CodeState.ACTIVE, 1, AUTHOR, NOW);
        CodeCatalog catalog = projectKindCatalog();

        // Empty values: required throws REQUIRED; main without values throws REQUIRED_WHEN_SET.
        assertThatThrownBy(() -> new ProjectAttrInput("owner_team", List.of(), null)
                .rows(requiredText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> new ProjectAttrInput("memo", List.of(), "WEB")
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED_WHEN_SET));

        // Non-CODE with main set throws EXISTS_ONLY_FOR; TEXT exceeding max length throws MUST_BE_AT_MOST_CHARS.
        assertThatThrownBy(() -> new ProjectAttrInput("memo", List.of("hello"), "hello")
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        String tooLong = "a".repeat(TextRule.ATTRIBUTE_TEXT.max() + 1);
        assertThatThrownBy(() -> ProjectAttrInput.single("memo", tooLong)
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));

        // CODE: duplicate values, > maxCount, main on non-main def, main not in selected codes.
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB", "WEB"), null)
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.LISTED_TWICE));
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB", "CLI", "API"), null)
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_HOLD_ITEMS));
        assertThatThrownBy(() -> new ProjectAttrInput("tags", List.of("WEB"), "WEB")
                .rows(multiCodeNoMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB"), "CLI")
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_MATCH));
    }

    private static ProjectAttrDef code(String name, boolean multi, boolean main, int maxCount) {
        return ProjectAttrDef.of(name, "코드", "Code", AttributeFormat.CODE, CodeGroup.PROJECT_KIND, multi, main, false, false, maxCount,
                null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
    }

    private static ValidationIssue refusal(ThrowingCallable call) {
        return catchThrowableOfType(ValidationException.class, call).issues().getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7766")
    @Test
    @DisplayName("a value of invisible characters is no value, and one with a control or format character is refused as such on its attribute")
    void valuesFollowTheVisibleTextPolicy() {
        String filler = Character.toString(0x3164);
        ProjectAttrInput input = new ProjectAttrInput("kind", List.of(filler, "\u00A0WEB" + filler), "\u00A0");
        assertThat(input.values()).containsExactly("WEB");
        assertThat(input.main()).isNull();

        ValidationIssue value = refusal(() -> ProjectAttrInput.single("memo", "a\u202Eb"));
        assertThat(value.path()).isEqualTo("attributes.memo");
        assertThat(value.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        ValidationIssue main = refusal(() -> new ProjectAttrInput("kind", List.of("WEB"), "WEB\t"));
        assertThat(main.path()).isEqualTo("attributes.kind.main");
        assertThat(main.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5885")
    @Test
    @DisplayName("codes become one row each in the order given; the main one is the one named, else the first, and only where the "
            + "definition has a main code")
    void codesBecomeRows() {
        CodeCatalog catalog = projectKindCatalog();

        List<ProjectAttrValue> first = new ProjectAttrInput("kind", List.of("WEB", "CLI"), null).rows(code("kind", true, true, 2), catalog,
                List.of());
        List<ProjectAttrValue> named = new ProjectAttrInput("kind", List.of("WEB", "CLI"), "CLI").rows(code("kind", true, true, 2), catalog,
                List.of());
        List<ProjectAttrValue> noMain = new ProjectAttrInput("tags", List.of("WEB", "API"), null).rows(code("tags", true, false, 2),
                catalog, List.of());

        assertThat(first).containsExactly(ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), true),
                ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("CLI"), false));
        assertThat(named).extracting(ProjectAttrValue::isMainCode).containsExactly(false, true);
        assertThat(noMain).extracting(ProjectAttrValue::isMainCode).containsExactly(false, false);
        assertThat(new ProjectAttrInput("kind", List.of(), null).rows(code("kind", true, true, 2), catalog, List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5886")
    @Test
    @DisplayName("codes are refused when one is listed twice, when there are more than the most the definition allows (exactly the most "
            + "pass), when the main one is not among them, and when a main one is named where there is none")
    void codesAreRefused() {
        CodeCatalog catalog = projectKindCatalog();
        ProjectAttrDef two = code("kind", true, true, 2);

        ValidationIssue twice = refusal(() -> new ProjectAttrInput("kind", List.of("WEB", "WEB"), null).rows(two, catalog, List.of()));
        ValidationIssue tooMany = refusal(() -> new ProjectAttrInput("kind", List.of("WEB", "CLI", "API"), null).rows(two, catalog,
                List.of()));
        ValidationIssue strangeMain = refusal(() -> new ProjectAttrInput("kind", List.of("WEB"), "CLI").rows(two, catalog, List.of()));
        ValidationIssue noMainHere = refusal(() -> new ProjectAttrInput("tags", List.of("WEB"), "WEB").rows(code("tags", true, false, 2),
                catalog, List.of()));

        assertThat(twice.path()).isEqualTo("attributes.kind");
        assertThat(twice.reason()).isEqualTo(ValidationReason.LISTED_TWICE);
        assertThat(twice.reasonArgs()).containsExactly("WEB");
        assertThat(tooMany.reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(tooMany.reasonArgs()).containsExactly("0", "2");
        assertThat(strangeMain.path()).isEqualTo("attributes.kind.main");
        assertThat(strangeMain.reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(strangeMain.reasonArgs()).containsExactly("attributes.kind");
        assertThat(noMainHere.path()).isEqualTo("attributes.tags.main");
        assertThat(noMainHere.reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        assertThat(noMainHere.reasonArgs()).containsExactly("main_use");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5887")
    @Test
    @DisplayName("a retired code may stay where the project holds it already, and is refused where it would be new")
    void aRetiredCodeStaysOnlyWhereItIsHeld() {
        CodeCatalog catalog = new CodeCatalog(CodeGroup.PROJECT_KIND, List.of(new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("OLD"),
                "옛", "Old", null, null, 1, CodeState.INACTIVE, CodeDirection.CANONICAL, AUTHOR)));
        ProjectAttrValue held = ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("OLD"), false);
        ProjectAttrValue other = ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), false);
        ProjectAttrInput input = new ProjectAttrInput("kind", List.of("OLD"), null);

        assertThat(input.rows(code("kind", false, false, 1), catalog, List.of(other, held))).singleElement()
                .satisfies(row -> assertThat(row.code()).isEqualTo(CodeValue.of("OLD")));
        assertThatThrownBy(() -> input.rows(code("kind", false, false, 1), catalog, List.of(other)))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.code()).isEqualTo(ValidationCode.CODE_INVALID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5888")
    @Test
    @DisplayName("a value of another format is one row of its normalised text; two values are refused; a text longer than an attribute "
            + "text is refused on the field of the attribute")
    void otherFormatsAreOneText() {
        ProjectAttrDef integer = ProjectAttrDef.of("count", "수", "Count", AttributeFormat.INTEGER, null, false, false, false, false, 1, null,
                null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef flag = ProjectAttrDef.of("on", "켬", "On", AttributeFormat.FLAG, null, false, false, false, false, 1, null, null, 1,
                CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef text = ProjectAttrDef.of("memo", "메모", "Memo", AttributeFormat.TEXT, null, false, false, false, false, 1, null, null,
                1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        String longest = "t".repeat(TextRule.ATTRIBUTE_TEXT.max());

        assertThat(new ProjectAttrInput("count", List.of(" 007 "), null).rows(integer, null, List.of()))
                .containsExactly(ProjectAttrValue.ofText("count", "7"));
        assertThat(new ProjectAttrInput("on", List.of("y"), null).rows(flag, null, List.of())).containsExactly(ProjectAttrValue.ofText("on", "Y"));
        assertThat(new ProjectAttrInput("memo", List.of(longest), null).rows(text, null, List.of()))
                .containsExactly(ProjectAttrValue.ofText("memo", longest));
        ValidationIssue two = refusal(() -> new ProjectAttrInput("count", List.of("1", "2"), null).rows(integer, null, List.of()));
        ValidationIssue tooLong = refusal(() -> new ProjectAttrInput("memo", List.of(longest + "t"), null).rows(text, null, List.of()));
        assertThat(two.reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(two.reasonArgs()).containsExactly("0", "1");
        assertThat(tooLong.path()).isEqualTo("attributes.memo");
        assertThat(tooLong.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(tooLong.reasonArgs()).containsExactly(String.valueOf(TextRule.ATTRIBUTE_TEXT.max()));
    }
}
