// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.McpCallerResolver;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.value.AuthorId;

/**
 * CMP-05 to CMP-07: the server works with a client hook of its own major version only (docs/compatibility.md): a hook of
 * another major version, or of a release before the first one that names its version, is refused with
 * {@code CLIENT_VERSION_UNSUPPORTED}, which names the version of the hook and the major version of the server; a hook of the
 * same major version and any minor or patch version is accepted. The versions are relative to the version of the build, so
 * the cases hold for every release.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ClientVersionGateTest {

    private static final String TOOL = "ledger_issue_save";
    private static final String KEY = "op-key-1";
    private static final ToolCall CALL = new ToolCall.Digested(TOOL, TestKeyRing.DIRECT_DIGEST);
    private static final ProductVersion SERVER = ProductVersion.current();
    private static final String SERVER_MAJOR = Integer.toString(SERVER.major());

    private static TestKeyRing host(LedgerAppContext ctx) {
        ctx.bean(SigningAttestationVerifier.class).enroll();
        return ctx.keys();
    }

    private static Instant now(LedgerAppContext ctx) {
        return ctx.clock().instant();
    }

    private static LedgerException refused(LedgerAppContext ctx, String token) {
        SignedAttestationVerifier verifier = ctx.bean(SignedAttestationVerifier.class);
        LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(token, CALL, KEY),
                TrustCode.CLIENT_VERSION_UNSUPPORTED);
        // the read and diagnostic path (ledger_whoami) refuses the same way: a version is no malformed author
        LedgerException proving = Expect.failure(() -> verifier.prove(token, CALL, KEY), TrustCode.CLIENT_VERSION_UNSUPPORTED);
        assertThat(proving.args()).isEqualTo(failure.args());
        return failure;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8135")
    @Test
    @DisplayName("CMP-05 a validly signed token of a hook of the major version before or after the server's is CLIENT_VERSION_UNSUPPORTED naming the hook version and the server major; the message tells to update the hook")
    void anotherMajorVersionIsRefused(LedgerAppContext ctx) {
        TestKeyRing keys = host(ctx);
        List<String> others = List.of(new ProductVersion(SERVER.major() + 1, 0, 0).text(),
                new ProductVersion(SERVER.major() + 1, SERVER.minor(), SERVER.patch()).text());
        List<String> all = new java.util.ArrayList<>(others);
        if (SERVER.major() > 0) {
            all.add(new ProductVersion(SERVER.major() - 1, 99, 99).text());
            all.add(new ProductVersion(SERVER.major() - 1, SERVER.minor(), SERVER.patch()).text());
        }
        for (String client : all) {
            LedgerException failure = refused(ctx, keys.tokenOfVersion(client, "claude:s-1", TOOL, KEY, now(ctx)));
            assertThat(failure.args()).containsExactly(client, SERVER_MAJOR);
            assertThat(failure.details()).containsEntry("client_version", List.of(client))
                    .containsEntry("server_major", List.of(SERVER_MAJOR));
            assertThat(Expect.message(failure)).contains(client, SERVER_MAJOR + ".x");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8136")
    @Test
    @DisplayName("CMP-05 the major version is checked before the signature: a token of another major version that no registered key signed is still CLIENT_VERSION_UNSUPPORTED, and an older format (ala4) names a hook before 15.0.0")
    void theVersionIsCheckedFirst(LedgerAppContext ctx) {
        String unsigned = TestKeyRing.token(TestKeyRing.newPair(), "0".repeat(64), "claude:s-1", TOOL, KEY, now(ctx));
        String[] parts = unsigned.split("\\.", -1);
        parts[1] = encode(new ProductVersion(SERVER.major() + 1, 0, 0).text());
        assertThat(refused(ctx, String.join(".", parts)).args())
                .containsExactly(new ProductVersion(SERVER.major() + 1, 0, 0).text(), SERVER_MAJOR);
        String olderFormat = String.join(".", "ala4", parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], parts[8]);
        assertThat(refused(ctx, olderFormat).args()).containsExactly("<15.0.0", SERVER_MAJOR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8137")
    @Test
    @DisplayName("CMP-06 a later token format names its hook version in its second part: CLIENT_VERSION_UNSUPPORTED with that version")
    void aLaterFormatNamesItsVersion(LedgerAppContext ctx) {
        String later = new ProductVersion(SERVER.major() + 1, 2, 0).text();
        assertThat(refused(ctx, "ala6." + encode(later) + ".YQ.YQ").args()).containsExactly(later, SERVER_MAJOR);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8138")
    @Test
    @DisplayName("CMP-07 a hook of the same major version and any minor or patch version, older or newer than the server, is accepted on writes and on whoami")
    void theSameMajorVersionIsAccepted(LedgerAppContext ctx) {
        TestKeyRing keys = host(ctx);
        SignedAttestationVerifier verifier = ctx.bean(SignedAttestationVerifier.class);
        for (ProductVersion client : List.of(new ProductVersion(SERVER.major(), 0, 0),
                new ProductVersion(SERVER.major(), SERVER.minor() + 1, 0),
                new ProductVersion(SERVER.major(), SERVER.minor(), SERVER.patch() + 7),
                new ProductVersion(SERVER.major(), 999, 999), SERVER)) {
            String token = keys.tokenOfVersion(client.text(), "claude:s-1", TOOL, KEY, now(ctx));
            assertThat(verifier.verifyForWrite(token, CALL, KEY)).as(client.text()).isEqualTo(AuthorId.of("claude:s-1"));
            assertThat(verifier.prove(token, CALL, KEY))
                    .isEqualTo(new McpCallerResolver.Proof.Proven(AuthorId.of("claude:s-1")));
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
