// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;

/**
 * SVC-GATE-21 and SVC-GATE-22: what the real verifier answers for a value that is not a token of the format: the old unsigned
 * form, text that is no author, and text that is a token with a part that is not canonical. No answer echoes the text.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AttestationTextRowsTest {

    private static final String TOOL = "ledger_issue_save";
    private static final String KEY = "op-key-text";
    private static final ToolCall CALL = new ToolCall.Digested(TOOL, TestKeyRing.DIRECT_DIGEST);

    private static TestKeyRing host(Scenario s) {
        s.bean(SigningAttestationVerifier.class).enroll();
        return s.ctx().keys();
    }

    private static void requireRefusedWithoutEcho(SignedAttestationVerifier verifier, String text, TrustCode code) {
        LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(text, CALL, KEY), code);
        assertThat(failure.args()).as("no argument for %s", code).isEmpty();
        assertThat(Expect.message(failure)).doesNotContain(text);
        assertThat(String.valueOf(failure.getMessage())).doesNotContain(text);
        assertThat(failure.details().toString()).doesNotContain(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8103")
    @Test
    @DisplayName("SVC-GATE-21: the real verifier answers a bare <vendor>:<session-id> or user:owner with ATTESTATION_UNSIGNED, text that is no author (claude, user:someone, claude:bad id) with AUTHOR_ID_FORMAT, and a missing or blank value with HOST_ATTESTATION_REQUIRED; nothing is echoed")
    void gate21_theOldFormatAndTextThatIsNoAuthor(Scenario s) {
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);

        for (String bare : List.of("claude:abc", "gemini:019a-b.c_d", "codex:session-1", "user:owner")) {
            requireRefusedWithoutEcho(verifier, bare, TrustCode.ATTESTATION_UNSIGNED);
        }
        for (String noAuthor : List.of("claude", "user:someone", "claude:bad id", "no-colon", "Claude:abc")) {
            requireRefusedWithoutEcho(verifier, noAuthor, TrustCode.AUTHOR_ID_FORMAT);
        }
        for (@Nullable String missing : new @Nullable String[] {null, "", "   ", "\t", Character.toString(0x3164)}) {
            Expect.fails(() -> verifier.verifyForWrite(missing, CALL, KEY), TrustCode.HOST_ATTESTATION_REQUIRED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8104")
    @Test
    @DisplayName("SVC-GATE-22: a token whose text is not canonical (an empty rest, a part too few or too many, a part that is not base64url or has padding, a time with a leading zero, a digest that is not 64 lower-case hex, a key id that is no fingerprint, a short signature) is ATTESTATION_MALFORMED, with no argument and no echo")
    void gate22_aTokenThatIsNotCanonicalIsMalformed(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        String valid = keys.token("claude:s-22", TOOL, KEY, s.ctx().clock().instant());
        assertThat(verifier.verifyForWrite(valid, CALL, KEY).value()).isEqualTo("claude:s-22");
        String[] parts = valid.split("\\.", -1);
        assertThat(parts).hasSize(9);

        List<String> malformed = new ArrayList<>();
        malformed.add("ala5.");
        // a later format without a client version, and prefixes that are none of the ledger
        malformed.addAll(List.of("ala6.c2l4dGVlbg.YQ", "pgla2.x", "ALA5.x.y", "token.with.dots"));
        malformed.add(String.join(".", Arrays.copyOf(parts, 8)));
        malformed.add(valid + ".extra");
        malformed.add(valid + ".");
        malformed.add(with(parts, 1, "!!"));
        // the client version "15.0" is no MAJOR.MINOR.PATCH
        malformed.add(with(parts, 1, "MTUuMA"));
        malformed.add(with(parts, 2, "!!"));
        malformed.add(with(parts, 2, parts[2] + "="));
        malformed.add(with(parts, 4, "a+b/c"));
        malformed.add(with(parts, 6, "0" + parts[6]));
        malformed.add(with(parts, 6, "-1"));
        malformed.add(with(parts, 5, parts[5].toUpperCase(Locale.ROOT)));
        malformed.add(with(parts, 5, parts[5].substring(1)));
        malformed.add(with(parts, 5, parts[5] + "0"));
        malformed.add(with(parts, 7, "zz"));
        malformed.add(with(parts, 7, parts[7].toUpperCase(Locale.ROOT)));
        malformed.add(with(parts, 8, parts[8].substring(1)));
        malformed.add(with(parts, 8, parts[8] + "AA"));
        for (String text : malformed) {
            requireRefusedWithoutEcho(verifier, text, TrustCode.ATTESTATION_MALFORMED);
        }
    }

    private static String with(String[] parts, int index, String value) {
        String[] changed = parts.clone();
        changed[index] = value;
        return String.join(".", changed);
    }
}
