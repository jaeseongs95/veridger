// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Tokens;

/** DOM-021, DOM-022, LDIR-01: the catalog of the codes of a group. */
class CodeCatalogTest {

    private static CommonCode code(CodeGroup group, String code, int order, CodeState state) {
        return new CommonCode(group, CodeValue.of(code), code, code, null, null, order, state, null, AuthorId.OWNER);
    }

    private static CommonCode relationKind(String code, int order, CodeState state,
            @Nullable CodeDirection direction) {
        return new CommonCode(CodeGroup.RELATION_KIND, CodeValue.of(code), code, code, null, null, order, state,
                direction, AuthorId.OWNER);
    }

    private static CodeCatalog severity() {
        return new CodeCatalog(CodeGroup.ISSUE_SEVERITY, List.of(code(CodeGroup.ISSUE_SEVERITY, "P3", 3,
                CodeState.ACTIVE), code(CodeGroup.ISSUE_SEVERITY, "P1", 1, CodeState.ACTIVE),
                code(CodeGroup.ISSUE_SEVERITY, "P2", 2, CodeState.ACTIVE),
                code(CodeGroup.ISSUE_SEVERITY, "UNRATED", 9, CodeState.INACTIVE)));
    }

    private static CodeCatalog category() {
        return new CodeCatalog(CodeGroup.ISSUE_CATEGORY, List.of(code(CodeGroup.ISSUE_CATEGORY, "PROCESS", 0,
                CodeState.ACTIVE), code(CodeGroup.ISSUE_CATEGORY, "RETIRED", 0, CodeState.INACTIVE)));
    }

    @DisplayName("LDIR-01: the direction is a property of the relation kind code")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.ldir01_theDirectionIsAPropertyOfTheRelationKindCode()")
    void ldir01_theDirectionIsAPropertyOfTheRelationKindCode() {
        CodeCatalog kinds = new CodeCatalog(CodeGroup.RELATION_KIND, List.of(
                relationKind("caused_by", 2, CodeState.ACTIVE, CodeDirection.GIVEN),
                relationKind("same_site", 1, CodeState.ACTIVE, null),
                relationKind("retired_directed", 3, CodeState.INACTIVE, CodeDirection.GIVEN)));
        assertThat(kinds.directionOf(CodeValue.of("caused_by"))).contains(CodeDirection.GIVEN);
        assertThat(kinds.directionOf(CodeValue.of("same_site"))).as("no direction is the canonical order")
                .contains(CodeDirection.CANONICAL);
        assertThat(kinds.directionOf(CodeValue.of("retired_directed"))).as("a retired kind keeps its direction")
                .contains(CodeDirection.GIVEN);
        assertThat(kinds.directionOf(CodeValue.of("unknown_kind"))).isEmpty();
        assertThat(Tokens.allowed(CodeDirection.values())).containsExactly("GIVEN", "CANONICAL");
        Expect.assertInvalid(() -> new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of("UI"), "ui", null, null, null, 1,
                CodeState.ACTIVE, CodeDirection.GIVEN, AuthorId.OWNER));
        assertThat(new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of("UI"), "ui", null, null, null, 1,
                CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER).direction())
                .isEqualTo(CodeDirection.CANONICAL);
    }

    @DisplayName("DOM-021: code policy")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.dom021_codePolicy()")
    void dom021_codePolicy() {
        CodeValue p2 = CodeValue.of("P2");
        Expect.assertFailsWith(ValidationCode.CODE_INVALID,
                () -> severity().check("issue.severity", CodeValue.of("P9"), null));
        Expect.assertFailsWith(ValidationCode.CODE_REQUIRED, () -> severity().check("issue.severity", null, null));
        Expect.assertFailsWith(ValidationCode.CODE_REQUIRED, () -> category().check("issue.category", null, null));
        severity().check("issue.severity", p2, null);
        Expect.assertFailsWith(ValidationCode.CODE_INVALID,
                () -> category().check("issue.category", CodeValue.of("RETIRED"), null));
        Expect.assertFailsWith(ValidationCode.CODE_INVALID,
                () -> category().check("issue.category", CodeValue.of("RETIRED"), CodeValue.of("PROCESS")));
        category().check("issue.category", CodeValue.of("RETIRED"), CodeValue.of("RETIRED"));
        var retired = Expect.failsWith(ValidationCode.CODE_INVALID,
                () -> severity().check("issue.severity", CodeValue.of("UNRATED"), CodeValue.of("UNRATED")));
        assertThat(retired.details().get("holdsRetiredValue")).containsExactly("true");
        var notRetired = Expect.failsWith(ValidationCode.CODE_INVALID,
                () -> severity().check("issue.severity", CodeValue.of("P9"), null));
        assertThat(notRetired.details().get("holdsRetiredValue")).containsExactly("false");
    }

    @DisplayName("DOM-022: valid list holds active codes in sort order")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.dom022_validListHoldsActiveCodesInSortOrder()")
    void dom022_validListHoldsActiveCodesInSortOrder() {
        assertThat(severity().validCodes()).extracting(CodeValue::value).containsExactly("P1", "P2", "P3");
        var failure = Expect.failsWith(ValidationCode.CODE_INVALID,
                () -> severity().check("issue.severity", CodeValue.of("UNRATED"), null));
        assertThat(failure.details().get("valid")).containsExactly("P1", "P2", "P3");
        CodeCatalog tied = new CodeCatalog(CodeGroup.ISSUE_CATEGORY, List.of(
                code(CodeGroup.ISSUE_CATEGORY, "ZED", 1, CodeState.ACTIVE),
                code(CodeGroup.ISSUE_CATEGORY, "ALPHA", 1, CodeState.ACTIVE)));
        assertThat(tied.validCodes()).extracting(CodeValue::value).containsExactly("ALPHA", "ZED");
    }
}
