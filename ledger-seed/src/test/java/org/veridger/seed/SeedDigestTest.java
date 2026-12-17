// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** SET-022 and HLP-002: the digest that the seed and the database are compared by. */
class SeedDigestTest {

    private static final SeedCode FIRST = new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a", "설명 가", "about a", 10, "ACTIVE");
    private static final SeedCode SECOND = new SeedCode("DEFECT_CATEGORY", "BBB", "나", "b", "설명 나", "about b", 20, "ACTIVE");

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.theDigest()")
    @DisplayName("SET-022 the digest is 64 lower-case hex characters, does not depend on the order of the codes, and changes with "
            + "every field of a code and with the set of codes")
    void theDigestCoversEveryFieldButNotTheOrder() {
        String digest = SeedDigest.of(List.of(FIRST, SECOND));

        assertThat(digest).matches("[0-9a-f]{64}");
        assertThat(SeedDigest.of(List.of(SECOND, FIRST))).isEqualTo(digest);
        Stream.of(
                new SeedCode("RELATION_KIND", "AAA", "가", "a", "설명 가", "about a", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAB", "가", "a", "설명 가", "about a", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가!", "a", "설명 가", "about a", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a!", "설명 가", "about a", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a", "설명 가!", "about a", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a", "설명 가", "about a!", 10, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a", "설명 가", "about a", 11, "ACTIVE"),
                new SeedCode("DEFECT_CATEGORY", "AAA", "가", "a", "설명 가", "about a", 10, "INACTIVE"))
                .forEach(changed -> assertThat(SeedDigest.of(List.of(changed, SECOND))).as("%s", changed).isNotEqualTo(digest));
        assertThat(SeedDigest.of(List.of(FIRST))).isNotEqualTo(digest);
        assertThat(SeedDigest.of(List.of())).isNotEqualTo(digest);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.theDigestHasFixedVectors()")
    @DisplayName("HLP-002 the digest has fixed vectors: the SHA-256 of the lines 'group US code US texts US sort US state LF', an "
            + "absent text as the empty text")
    void theDigestHasFixedVectors() {
        assertThat(SeedDigest.of(List.of(new SeedCode("g", "c", "Ko", "En", "dKo", "dEn", 7, "ACTIVE"))))
                .isEqualTo("c6f62c81189e297fee7194d09b36b139c9c366b7775969b57733b588f7379c26");
        assertThat(SeedDigest.of(List.of(new SeedCode("a", "b", null, null, null, null, 1, "S"))))
                .isEqualTo("86bc10f810b9b05a7a843fc22a3302dc289f44e818ca859e8a2ab4ba62095db1");
        assertThat(SeedDigest.of(List.of())).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
