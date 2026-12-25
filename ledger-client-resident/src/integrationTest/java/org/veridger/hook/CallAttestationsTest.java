// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.Ed25519Jws;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** The attestation of the calls that the program carries out itself: which it takes, and how it signs for the session of one. */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class CallAttestationsTest {

    /** The rules of the signature know no host (ArchitectureTest): one host stands for the three. */
    private static final HostScenario HOST = new ClaudeHost();
    private static final String ARGUMENTS = "{\"operationKey\":\"k-1\",\"files\":[\"C:/a.txt\"]}";

    /** The arguments of a call of artifact_upload as the hook signs them, at the time of the fixture. */
    private static ObjectNode signedByTheHook(HookFixture fixture) {
        Run run = fixture.runClean(HOST, HOST.event(HOST.toolName("artifact_upload"), Json.of(ARGUMENTS)));
        return (ObjectNode) HOST.stampedPart(run);
    }

    private static CallAttestations attestations(Path keys, Instant now) {
        return new CallAttestations(HookContext.bean(JsonCodec.class), Clock.fixed(now, ZoneOffset.UTC), TestStores.open(keys));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10165")
    @Test
    @DisplayName("what the program signs for a call has the author and the key of the hook's signature, and the tool, the arguments and the time of its own call")
    void theCallsThatFollowAreSignedForTheSameSession(HookFixture fixture) {
        JsonNode call = signedByTheHook(fixture);
        Instant later = HookFixture.NOW.plusSeconds(60);
        ObjectNode begin = (ObjectNode) Json.of("{\"operationKey\":\"k-1\",\"files\":[{\"size\":3}]}");

        ObjectNode signed = attestations(fixture.keyDirectory(), later).verified(WriteTool.ARTIFACT_UPLOAD, call)
                .signed(WriteTool.ARTIFACT_BEGIN, begin);

        Attestations.verify(fixture.keyDirectory(), Attestations.Window.at(later), HOST.server(), HOST.author(HookFixture.HOST_ID),
                "artifact_begin", begin, signed);
        signed.remove(Json.RESERVED_KEY);
        assertThat(signed).isEqualTo(begin);
    }

    private static Arguments refused(String what, String code, WriteTool tool, Duration later, UnaryOperator<ObjectNode> changed) {
        return Arguments.argumentSet(what, code, tool, later, changed);
    }

    /** The same claims with a signature of another key. */
    private static ObjectNode forged(ObjectNode call) {
        AttestationClaims claims = AttestationToken.parse(call.path(Json.RESERVED_KEY).asString()).claims();
        return call.put(Json.RESERVED_KEY, AttestationToken.sign(claims, Ed25519Jws.generateKeyPair().getPrivate()).text());
    }

    static Stream<Arguments> refusedCalls() {
        WriteTool upload = WriteTool.ARTIFACT_UPLOAD;
        return Stream.of(
                refused("no attestation", "HOST_ATTESTATION_REQUIRED", upload, Duration.ZERO, call -> {
                    call.remove(Json.RESERVED_KEY);
                    return call;
                }),
                refused("no token", "ATTESTATION_MALFORMED", upload, Duration.ZERO,
                        call -> call.put(Json.RESERVED_KEY, "claude:session")),
                refused("another signature", "ATTESTATION_SIGNATURE_INVALID", upload, Duration.ZERO, CallAttestationsTest::forged),
                refused("another tool", "ATTESTATION_BINDING_MISMATCH", WriteTool.ARTIFACT_DOWNLOAD, Duration.ZERO,
                        UnaryOperator.identity()),
                refused("other arguments", "ATTESTATION_BINDING_MISMATCH", upload, Duration.ZERO,
                        call -> call.put("operationKey", "k-2")),
                refused("too old", "ATTESTATION_TIME_WINDOW", upload, Duration.ofMinutes(5).plusSeconds(1),
                        UnaryOperator.identity()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10166")
    @ParameterizedTest
    @MethodSource("refusedCalls")
    @DisplayName("a call without a signature, or with one that is not for exactly this call, is refused with the code that the server has for it")
    void aCallThatTheHookHasNotSignedIsRefused(String code, WriteTool tool, Duration later, UnaryOperator<ObjectNode> changed,
            HookFixture fixture) {
        ObjectNode call = changed.apply(signedByTheHook(fixture));
        CallAttestations attestations = attestations(fixture.keyDirectory(), HookFixture.NOW.plus(later));

        assertThatExceptionOfType(CallRefusedException.class).isThrownBy(() -> attestations.verified(tool, call))
                .returns(code, CallRefusedException::code);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10167")
    @Test
    @DisplayName("a call that another PC has signed is refused like a wrong signature")
    void aKeyOfAnotherPcIsRefused(HookFixture fixture, @TempDir Path other) {
        ObjectNode call = signedByTheHook(fixture);
        CallAttestations attestations = attestations(other.resolve("keys"), HookFixture.NOW);

        assertThatExceptionOfType(CallRefusedException.class)
                .isThrownBy(() -> attestations.verified(WriteTool.ARTIFACT_UPLOAD, call))
                .returns("ATTESTATION_SIGNATURE_INVALID", CallRefusedException::code);
    }
}
