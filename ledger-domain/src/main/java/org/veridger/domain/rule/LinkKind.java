// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;

/**
 * The structural kinds of link. Any other kind token names a relation between two issues; the allowed relation
 * kinds are data (common codes of group RELATION_KIND).
 */
@RequiredArgsConstructor
public enum LinkKind implements Token {
    ISSUE_TASK("issue_task"),
    ISSUE_SPEC("issue_spec"),
    SPEC_TASK("spec_task"),
    CRITERION_TASK("criterion_task"),
    CRITERION_ISSUE("criterion_issue"),
    CRITERION_SPEC("criterion_spec"),
    ISSUE_RULE("issue_rule"),
    TEST_CASE_MILESTONE("test_case_milestone"),
    TEST_CASE_SPEC("test_case_spec"),
    RELATION("relation");

    @Getter
    private final String token;

    /** The structural link kind that a wire token names; every non-structural token is treated as a RELATION_KIND code. */
    public static LinkKind ofToken(@Nullable String wireToken) {
        return Arrays.stream(values())
                .filter(kind -> kind != RELATION && Objects.equals(kind.token, wireToken))
                .findFirst()
                .orElse(RELATION);
    }
}
