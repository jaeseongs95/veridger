// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.ToolCall;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationClaims.Field;

/**
 * REM-003: the check of the three fields of a call against the claims of an attestation is made in one place,
 * {@link AttestationClaims#firstMismatch}. {@code SignedAttestationVerifier.verifyBinding} only hands the call on, and each
 * variant of {@link ToolCall} only hands over what it knows.
 */
@VeridgerKind("UNIT")
class BindingDelegationTest {

    private static final Path GATE = Path.of("src", "main", "java", "org", "veridger", "application", "gate");
    private static final String DIGEST_A = "a".repeat(64);
    private static final String DIGEST_C = "c".repeat(64);
    private static final AttestationClaims CLAIMS = new AttestationClaims("claude:s-1", "tool-a", "key-a", DIGEST_A, 1L,
            "b".repeat(64));

    private static String methodBody(String source) {
        String signature = "private static void verifyBinding(";
        int start = source.indexOf(signature);
        assertThat(start).as("the method %s exists", signature).isNotNegative();
        int open = source.indexOf('{', start);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (source.charAt(i) == '{') {
                depth++;
            } else if (source.charAt(i) == '}' && --depth == 0) {
                return source.substring(open, i + 1);
            }
        }
        throw new AssertionError("the method " + signature + " does not end");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1431")
    @Test
    @DisplayName("REM-003: SignedAttestationVerifier.verifyBinding delegates the three-field check solely to firstMismatch of the call (and so of AttestationClaims): it compares no field itself")
    void rem003_verifyBindingOnlyDelegates() throws IOException {
        String verifier = Files.readString(GATE.resolve("SignedAttestationVerifier.java"));
        String body = methodBody(verifier);

        assertThat(body).contains("call.firstMismatch(claims, operationKey)");
        assertThat(body).doesNotContain("Objects.equals").doesNotContain(".tool()").doesNotContain(".operationKey()")
                .doesNotContain(".argumentsDigest()").doesNotContain("isTool(").doesNotContain("carries(");
        // nowhere else in the verifier is a field of the claims compared with the call
        assertThat(verifier).doesNotContain("claims.tool()").doesNotContain("claims.operationKey()")
                .doesNotContain("claims.argumentsDigest()").doesNotContain("claims().tool()")
                .doesNotContain("claims().operationKey()").doesNotContain("claims().argumentsDigest()");

        String call = Files.readString(GATE.resolve("ToolCall.java"));
        assertThat(call.split("claims\\.firstMismatch\\(", -1)).as("one hand-over in each of the three variants")
                .hasSize(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1432")
    @Test
    @DisplayName("REM-003: every variant of the call answers what AttestationClaims.firstMismatch answers for what it knows, in the order tool, operationKey, arguments, and keeps ATTESTATION_BINDING_MISMATCH details.field")
    void rem003_callsAnswerAsTheClaimsDo() {
        for (String tool : new String[] {"tool-a", "tool-b"}) {
            for (@Nullable String key : new @Nullable String[] {"key-a", "key-b", null}) {
                for (String digest : new String[] {DIGEST_A, DIGEST_C}) {
                    assertThat(new ToolCall.Digested(tool, digest).firstMismatch(CLAIMS, key))
                            .isEqualTo(CLAIMS.firstMismatch(tool, key, digest));
                }
                assertThat(new ToolCall.Named(tool).firstMismatch(CLAIMS, key))
                        .isEqualTo(CLAIMS.firstMismatch(tool, key, null));
            }
        }
        for (@Nullable String key : new @Nullable String[] {"key-a", "key-b", null}) {
            assertThat(new ToolCall.Outside().firstMismatch(CLAIMS, key)).isEqualTo(CLAIMS.firstMismatch(null, key, null));
        }

        assertThat(new ToolCall.Digested("tool-b", DIGEST_C).firstMismatch(CLAIMS, "key-b"))
                .contains(Field.TOOL).map(Field::token).contains("tool");
        assertThat(new ToolCall.Digested("tool-a", DIGEST_C).firstMismatch(CLAIMS, "key-b")).map(Field::token)
                .contains("operationKey");
        assertThat(new ToolCall.Digested("tool-a", DIGEST_C).firstMismatch(CLAIMS, "key-a")).map(Field::token)
                .contains("arguments");
        assertThat(new ToolCall.Digested("tool-a", DIGEST_A).firstMismatch(CLAIMS, "key-a")).isEqualTo(Optional.empty());
        assertThat(new ToolCall.Named("tool-a").firstMismatch(CLAIMS, "key-a")).contains(Field.ARGUMENTS);
        assertThat(new ToolCall.Outside().firstMismatch(CLAIMS, "key-a")).contains(Field.TOOL);
    }
}
