// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyStore;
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

    private static CallAttestations attestations(Path keys, Clock clock) {
        HostKeyStore store = TestStores.open(keys);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JsonCodec.class, () -> HookContext.bean(JsonCodec.class));
            context.registerBean(Clock.class, () -> clock);
            context.registerBean(HostKeyStore.class, () -> store);
            context.registerBean(CallAttestations.class);
            context.refresh();
            return context.getBean(CallAttestations.class);
        }
    }

    /** The signature for artifact_begin of {@code begin}, made ten minutes after the program took the call. */
    private static ObjectNode signedTenMinutesLater(HookFixture fixture, JsonNode call, AtomicReference<Instant> now,
            ObjectNode begin) {
        InstantSource time = now::get;
        CallAttestations attestations = attestations(fixture.keyDirectory(), time.withZone(ZoneOffset.UTC));
        CallAttestations.Session session = attestations.verified(WriteTool.ARTIFACT_UPLOAD, call);
        now.set(now.get().plusSeconds(600));
        return session.signed(WriteTool.ARTIFACT_BEGIN, begin);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10165")
    @ParameterizedTest
    @ValueSource(longs = {-30, 0, 60, 3600})
    @DisplayName("what the program signs for a call has the author and the key of the hook's signature, the tool and the arguments of its own call, and the age that the hook's signature had when the call came, however old that is, also when the clock was set back since, and however long the work has taken since: the server decides on it")
    void theCallsThatFollowAreSignedForTheSameSession(long age, HookFixture fixture) {
        JsonNode call = signedByTheHook(fixture);
        AtomicReference<Instant> now = new AtomicReference<>(HookFixture.NOW.plusSeconds(age));
        ObjectNode begin = (ObjectNode) Json.of("{\"operationKey\":\"k-1\",\"files\":[{\"size\":3}]}");

        ObjectNode signed = signedTenMinutesLater(fixture, call, now, begin);

        Attestations.verify(fixture.keyDirectory(), Attestations.Window.at(now.get().minusSeconds(age)), HOST.server(),
                HOST.author(HookFixture.HOST_ID), "artifact_begin", begin, signed);
        signed.remove(Json.RESERVED_KEY);
        assertThat(signed).isEqualTo(begin);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10438")
    @Test
    @DisplayName("a signature dated at the start of the epoch, as a hook whose clock was reset writes it, is taken and passed on "
            + "with the age it has: how old is too old is decided by the server")
    void aSignatureOfTheEpochIsPassedOnAsOldAsItIs(HookFixture fixture) {
        ObjectNode call = signedByTheHook(fixture);
        AttestationClaims claims = AttestationToken.parse(call.path(Json.RESERVED_KEY).asString()).claims();
        HostKey key = TestStores.load(TestStores.open(fixture.keyDirectory()), HOST.server());
        call.put(Json.RESERVED_KEY,
                key.sign(claims.author(), claims.tool(), claims.operationKey(), claims.argumentsDigest(), 0).text());
        AtomicReference<Instant> now = new AtomicReference<>(HookFixture.NOW);
        ObjectNode begin = (ObjectNode) Json.of("{\"operationKey\":\"k-1\",\"files\":[{\"size\":3}]}");

        ObjectNode signed = signedTenMinutesLater(fixture, call, now, begin);

        Attestations.verify(fixture.keyDirectory(), Attestations.Window.at(Instant.ofEpochSecond(600)), HOST.server(),
                HOST.author(HookFixture.HOST_ID), "artifact_begin", begin, signed);
    }

    private static Arguments refused(String what, String code, WriteTool tool, UnaryOperator<ObjectNode> changed) {
        return Arguments.argumentSet(what, code, tool, changed);
    }

    /** The same claims with a signature of another key. */
    private static ObjectNode forged(ObjectNode call) {
        AttestationClaims claims = AttestationToken.parse(call.path(Json.RESERVED_KEY).asString()).claims();
        return call.put(Json.RESERVED_KEY, AttestationToken.sign(claims, Ed25519Jws.generateKeyPair().getPrivate()).text());
    }

    static Stream<Arguments> refusedCalls() {
        WriteTool upload = WriteTool.ARTIFACT_UPLOAD;
        return Stream.of(
                refused("no attestation", "HOST_ATTESTATION_REQUIRED", upload, call -> {
                    call.remove(Json.RESERVED_KEY);
                    return call;
                }),
                refused("no token", "ATTESTATION_MALFORMED", upload,
                        call -> call.put(Json.RESERVED_KEY, "claude:session")),
                refused("another signature", "ATTESTATION_SIGNATURE_INVALID", upload, CallAttestationsTest::forged),
                refused("another tool", "ATTESTATION_BINDING_MISMATCH", WriteTool.ARTIFACT_DOWNLOAD,
                        UnaryOperator.identity()),
                refused("other arguments", "ATTESTATION_BINDING_MISMATCH", upload,
                        call -> call.put("operationKey", "k-2")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10166")
    @ParameterizedTest
    @MethodSource("refusedCalls")
    @DisplayName("a call without a signature, or with one that is not for exactly this call, is refused with the code that the server has for it")
    void aCallThatTheHookHasNotSignedIsRefused(String code, WriteTool tool, UnaryOperator<ObjectNode> changed, HookFixture fixture) {
        ObjectNode call = changed.apply(signedByTheHook(fixture));
        CallAttestations attestations = attestations(fixture.keyDirectory(), Clock.fixed(HookFixture.NOW, ZoneOffset.UTC));

        assertThatExceptionOfType(CallRefusedException.class).isThrownBy(() -> attestations.verified(tool, call))
                .returns(code, CallRefusedException::code);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10167")
    @Test
    @DisplayName("a call that another PC has signed is refused like a wrong signature")
    void aKeyOfAnotherPcIsRefused(HookFixture fixture, @TempDir Path other) {
        ObjectNode call = signedByTheHook(fixture);
        CallAttestations attestations = attestations(other.resolve("keys"), Clock.fixed(HookFixture.NOW, ZoneOffset.UTC));

        assertThatExceptionOfType(CallRefusedException.class)
                .isThrownBy(() -> attestations.verified(WriteTool.ARTIFACT_UPLOAD, call))
                .returns("ATTESTATION_SIGNATURE_INVALID", CallRefusedException::code);
    }
}
