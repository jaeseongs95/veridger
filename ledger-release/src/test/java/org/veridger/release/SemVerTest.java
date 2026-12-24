// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class SemVerTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7131")
    @Test
    @DisplayName("Parses strict MAJOR.MINOR.PATCH with optional v prefix and rejects pre-releases, malformed text, and overflow")
    void parsesStrictVersionsOnly() {
        assertThat(SemVer.parse("v4.1.0")).contains(new SemVer(4, 1, 0));
        assertThat(SemVer.parse("12.34.56")).contains(new SemVer(12, 34, 56));
        assertThat(SemVer.parse("0.0.0")).contains(new SemVer(0, 0, 0));

        assertThat(SemVer.parse(null)).isEmpty();
        for (String invalid : List.of("", "v4.1", "v4.1.0-rc1", "v4.1.0+build.1", "4.1.0.2", "V4.1.0",
                "nightly", "v999999999999.0.0", " 4.1.0", "4.1.0 ", "4.1.0\n")) {
            assertThat(SemVer.parse(invalid)).as(invalid).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7132")
    @Test
    @DisplayName("Agrees with the shared tag vectors: a number has ASCII digits and no leading zero, and no part is empty")
    void agreesWithSharedTagVectors() {
        assertThat(ReleaseOptionVectors.VALID_TAGS).allSatisfy(tag ->
                assertThat(SemVer.parse(tag)).get().extracting(version -> "v" + version.text()).isEqualTo(tag));
        assertThat(ReleaseOptionVectors.INVALID_TAGS).allSatisfy(tag -> assertThat(SemVer.parse(tag)).as(tag).isEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7133")
    @Test
    @DisplayName("Compares major, minor, and patch order and formats canonical text without v prefix")
    void comparesAndFormatsVersions() {
        SemVer base = new SemVer(4, 1, 2);
        assertThat(base.text()).isEqualTo("4.1.2");
        assertThat(new SemVer(4, 1, 3).isNewerThan(base)).isTrue();
        assertThat(new SemVer(4, 2, 0).isNewerThan(base)).isTrue();
        assertThat(new SemVer(5, 0, 0).isNewerThan(base)).isTrue();
        assertThat(new SemVer(4, 1, 2).isNewerThan(base)).isFalse();
        assertThat(new SemVer(4, 1, 1).isNewerThan(base)).isFalse();
        assertThat(new SemVer(4, 0, 9).isNewerThan(base)).isFalse();

        assertThat(new SemVer(5, 0, 0).isMajorUpgradeFrom(base)).isTrue();
        assertThat(new SemVer(4, 9, 9).isMajorUpgradeFrom(base)).isFalse();
        assertThat(new SemVer(4, 1, 2).compareTo(new SemVer(4, 1, 2))).isZero();
        assertThat(new SemVer(3, 9, 9)).isLessThan(base);
    }
}
