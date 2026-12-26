// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;

/** SET-022 and HLP-002: the digest that the seed and the database are compared by. */
@VeridgerKind("UNIT")
class SeedDigestTest {

    private static final SeedCode FIRST = new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a", "설명 가", "about a", 10,
            CodeState.ACTIVE);
    private static final SeedCode SECOND = new SeedCode(CodeGroup.ISSUE_CATEGORY, "BBB", "나", "b", "설명 나", "about b", 20,
            CodeState.ACTIVE);

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2655")
    @DisplayName("SET-022 the digest is 64 lower-case hex characters, does not depend on the order of the codes, and changes with "
            + "every field of a code and with the set of codes")
    void theDigestCoversEveryFieldButNotTheOrder() {
        String digest = SeedDigest.of(List.of(FIRST, SECOND));

        assertThat(digest).matches("[0-9a-f]{64}");
        assertThat(SeedDigest.of(List.of(SECOND, FIRST))).isEqualTo(digest);
        Stream.of(
                new SeedCode(CodeGroup.RELATION_KIND, "AAA", "가", "a", "설명 가", "about a", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAB", "가", "a", "설명 가", "about a", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가!", "a", "설명 가", "about a", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a!", "설명 가", "about a", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a", "설명 가!", "about a", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a", "설명 가", "about a!", 10, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a", "설명 가", "about a", 11, CodeState.ACTIVE),
                new SeedCode(CodeGroup.ISSUE_CATEGORY, "AAA", "가", "a", "설명 가", "about a", 10, CodeState.INACTIVE))
                .forEach(changed -> assertThat(SeedDigest.of(List.of(changed, SECOND))).as("%s", changed).isNotEqualTo(digest));
        assertThat(SeedDigest.of(List.of(FIRST))).isNotEqualTo(digest);
        assertThat(SeedDigest.of(List.of())).isNotEqualTo(digest);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2653")
    @DisplayName("HLP-002 the digest has fixed vectors: the SHA-256 of the lines 'group US code US texts US sort US state LF', an "
            + "absent text as the empty text")
    void theDigestHasFixedVectors() {
        assertThat(SeedDigest.of(List.of(new SeedCode(CodeGroup.ISSUE_CATEGORY, "c", "Ko", "En", "dKo", "dEn", 7, CodeState.ACTIVE))))
                .isEqualTo("ca59eeb9fe41cefbcd860eace8ab38dbe2358d49806ebb9647d4a3d93fd948c3");
        assertThat(SeedDigest.of(List.of(new SeedCode(CodeGroup.RELATION_KIND, "b", "", "", "", "", 1, CodeState.INACTIVE))))
                .isEqualTo("f9515368f76a7a70b63e30cb1f5f29fefb48dc9f26b3ca45f750ff25efe855d3");
        assertThat(SeedDigest.of(List.of())).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
