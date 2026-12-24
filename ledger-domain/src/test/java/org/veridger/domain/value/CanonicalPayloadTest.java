// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.value.CanonicalPayload.Fields;

/** DOM-028: the digest of the canonical payload of a change. */
@VeridgerKind("UNIT")
class CanonicalPayloadTest {

    /** sha256 of {@code t4:save{k2:idt10:E2E-D-0001k1:vt1:1}}, computed independently with sha256sum. */
    private static final String GOLDEN = "700bad380a8773163a485424a6869901846cf6df8a7bd73b9bd477b2dad8f8df";

    @DisplayName("DOM-028: payload digest ignores order and nulls and sees every value")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2231")
    void dom028_payloadDigestIgnoresOrderAndNullsAndSeesEveryValue() {
        Fields a = Fields.empty().text("id", "E2E-I-0001").text("reason", "because of the reason")
                .with("fields", Fields.empty().text("title", "t").text("severity", "P1"));
        Fields b = Fields.empty()
                .with("fields", Fields.empty().text("severity", "P1").text("title", "t"))
                .text("reason", "because of the reason").text("id", "E2E-I-0001");
        assertThat(CanonicalPayload.digest("save", a)).isEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a)).isEqualTo(CanonicalPayload.digest("save", b));
        assertThat(CanonicalPayload.digest("save", a.text("branch", null))).isEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a.text("reason", "another reason entirely")))
                .isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("transition", a)).isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("save", a.with("fields", Fields.empty().text("title", "t2"))))
                .isNotEqualTo(CanonicalPayload.digest("save", a));
        assertThat(CanonicalPayload.digest("x", Fields.empty().text("ab", "c")))
                .isNotEqualTo(CanonicalPayload.digest("x", Fields.empty().text("a", "bc")));
        assertThat(CanonicalPayload.digest("save", Fields.empty().text("id", "E2E-D-0001").text("v", "1")).hex())
                .isEqualTo(GOLDEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7787")
    @Test
    @DisplayName("payloads that differ only in a lone half of a surrogate pair have different digests")
    void loneSurrogatesAreToldApart() {
        List<String> texts = List.of("\uD800", "\uD801", "\uDC00", "?", "\uFFFD");
        assertThat(texts.stream().map(text -> CanonicalPayload.digest("save", Fields.empty().text("title", text))).distinct())
                .hasSameSizeAs(texts);
    }
}
