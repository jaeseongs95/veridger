// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCose;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.PasskeyService;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Verifies {@link LedgerUserCredentialRepository} credential mapping, delete refusal, attestation and counter
 * validation, transport serialization, and security-context actor resolution.
 */
@VeridgerKind("UNIT")
class LedgerUserCredentialRepositoryTest {

    private static final Instant REGISTERED_AT = Instant.parse("2026-11-30T08:00:00Z");

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static CredentialRecord credential(Bytes credentialId, Bytes userId, boolean flags,
            Set<AuthenticatorTransport> transports, @Nullable Bytes attestationObject) {
        return ImmutableCredentialRecord.builder()
                .credentialType(PublicKeyCredentialType.PUBLIC_KEY)
                .credentialId(credentialId)
                .userEntityUserId(userId)
                .publicKey(ImmutablePublicKeyCose.fromBase64("BAUG"))
                .signatureCount(7L)
                .uvInitialized(flags)
                .backupEligible(flags)
                .backupState(flags)
                .transports(transports)
                .attestationObject(attestationObject)
                .label("Owner key")
                .created(REGISTERED_AT)
                .lastUsed(REGISTERED_AT)
                .build();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5996")
    @Test
    @DisplayName("Credential repository refuses delete and requires attestation object on save")
    void deleteIsRefusedAndNullAttestationIsRejected() {
        PasskeyService unused = mock(PasskeyService.class);
        LedgerUserCredentialRepository repository = repository(unused);

        assertThatThrownBy(() -> repository.delete(Bytes.fromBase64("AQID")))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("revocation row");

        CredentialRecord withoutAttestation = credential(Bytes.fromBase64("AQID"), Bytes.fromBase64("BwgJ"),
                true, Set.of(), null);
        assertThatThrownBy(() -> repository.save(withoutAttestation))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("attestation object");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5997")
    @Test
    @DisplayName("Credential repository saves flags, sorted transports, and actors, and translates counter rejection")
    void saveMapsFlagsTransportsActorAndTranslatesCounterRejection() {
        AtomicReference<PasskeyService.@Nullable NewPasskey> capturedPasskey = new AtomicReference<>();
        AtomicReference<@Nullable OwnerIdentity> capturedActor = new AtomicReference<>();
        AtomicReference<@Nullable RuntimeException> failure = new AtomicReference<>();

        LedgerUserCredentialRepository repository = savingInto(capturedPasskey, capturedActor, failure);

        // Authenticated save with true flags and unsorted transports -> sorted comma-separated text and resolved actor
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "owner", null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));
        CredentialRecord authenticatedRecord = credential(Bytes.fromBase64("AQID"), Bytes.fromBase64("BwgJ"), true,
                Set.of(AuthenticatorTransport.valueOf("usb"), AuthenticatorTransport.valueOf("internal")),
                Bytes.fromBase64("CgsM"));
        repository.save(authenticatedRecord);

        assertThat(capturedActor.get()).isEqualTo(OwnerIdentity.of("token:owner"));
        PasskeyService.NewPasskey authenticated = Objects.requireNonNull(capturedPasskey.get());
        assertThat(authenticated.uvInitialized()).isEqualTo(1);
        assertThat(authenticated.backupEligible()).isEqualTo(1);
        assertThat(authenticated.backupState()).isEqualTo(1);
        assertThat(authenticated.transports()).isEqualTo("internal,usb");
        assertThat(authenticated.signatureCount()).isEqualTo(7L);

        // Unauthenticated save with false flags and empty transports -> passkey:unauthenticated actor and 0 flags
        SecurityContextHolder.clearContext();
        CredentialRecord unauthenticatedRecord = credential(Bytes.fromBase64("AQID"), Bytes.fromBase64("BwgJ"), false,
                Set.of(), Bytes.fromBase64("CgsM"));
        repository.save(unauthenticatedRecord);

        assertThat(capturedActor.get()).isEqualTo(OwnerIdentity.of("passkey:unauthenticated"));
        PasskeyService.NewPasskey unauthenticated = Objects.requireNonNull(capturedPasskey.get());
        assertThat(unauthenticated.uvInitialized()).isZero();
        assertThat(unauthenticated.backupEligible()).isZero();
        assertThat(unauthenticated.backupState()).isZero();
        assertThat(unauthenticated.transports()).isEmpty();

        // Counter rollback IllegalArgumentException from PasskeyService becomes BadCredentialsException
        failure.set(new IllegalArgumentException("passkey signature count did not advance"));
        assertThatThrownBy(() -> repository.save(unauthenticatedRecord))
                .isInstanceOf(BadCredentialsException.class)
                .hasMessageContaining("signature counter rejected")
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    private static final OwnerPasskey WITH_FLAGS_AND_TRANSPORTS = new OwnerPasskey("AQID", "BwgJ", "BAUG", 11L, 1, 1, 1,
            "internal,usb", "CgsM", "Primary key", "AAAA-BBBB-CCCC-DDDD", "code:enroll", REGISTERED_AT);
    private static final OwnerPasskey WITHOUT_FLAGS_OR_TRANSPORTS = new OwnerPasskey("DQ4P", "BwgJ", "BAUG", 0L, 0, 0, 0,
            null, "CgsM", "Backup key", "1111-2222-3333-4444", "code:enroll", REGISTERED_AT);
    private static final OwnerPasskey BLANK_TRANSPORTS_OTHER_USER = new OwnerPasskey("ERIT", "FRYX", "BAUG", 3L, 0, 0, 0,
            "   ", "CgsM", "Other user", "5555-6666-7777-8888", "code:enroll", REGISTERED_AT);
    /** The live passkeys of the stub by credential id: flags and transports, neither, and blank transports of another user. */
    private static final Map<String, OwnerPasskey> STORED = Map.of("AQID", WITH_FLAGS_AND_TRANSPORTS,
            "DQ4P", WITHOUT_FLAGS_OR_TRANSPORTS, "ERIT", BLANK_TRANSPORTS_OTHER_USER);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5998")
    @Test
    @DisplayName("Credential repository loads live credentials by id and user id across flag and transport variants")
    void findByCredentialIdAndFindByUserIdMapStoredPasskeys() {
        LedgerUserCredentialRepository repository = storedRepository();

        assertThat(repository.findByCredentialId(Bytes.fromBase64("AAAA"))).isNull();

        CredentialRecord loadedFull = repository.findByCredentialId(Bytes.fromBase64("AQID"));
        assertThat(loadedFull).isNotNull();
        assertThat(loadedFull.getSignatureCount()).isEqualTo(11L);
        assertThat(loadedFull.isUvInitialized()).isTrue();
        assertThat(loadedFull.isBackupEligible()).isTrue();
        assertThat(loadedFull.isBackupState()).isTrue();
        assertThat(loadedFull.getTransports()).containsExactlyInAnyOrder(
                AuthenticatorTransport.valueOf("internal"), AuthenticatorTransport.valueOf("usb"));
        assertThat(loadedFull.getLabel()).isEqualTo("Primary key");

        CredentialRecord loadedMinimal = repository.findByCredentialId(Bytes.fromBase64("DQ4P"));
        assertThat(loadedMinimal).isNotNull();
        assertThat(loadedMinimal.isUvInitialized()).isFalse();
        assertThat(loadedMinimal.isBackupEligible()).isFalse();
        assertThat(loadedMinimal.isBackupState()).isFalse();
        assertThat(loadedMinimal.getTransports()).isEmpty();

        CredentialRecord loadedBlankTransports = repository.findByCredentialId(Bytes.fromBase64("ERIT"));
        assertThat(loadedBlankTransports).isNotNull();
        assertThat(loadedBlankTransports.getTransports()).isEmpty();

        List<CredentialRecord> forOwner = repository.findByUserId(Bytes.fromBase64("BwgJ"));
        assertThat(forOwner).hasSize(2)
                .extracting(CredentialRecord::getLabel)
                .containsExactly("Primary key", "Backup key");
    }

    /** A repository over a passkey service that records what it saves, or throws {@code failure} once it is set. */
    private LedgerUserCredentialRepository savingInto(AtomicReference<PasskeyService.@Nullable NewPasskey> capturedPasskey,
            AtomicReference<@Nullable OwnerIdentity> capturedActor, AtomicReference<@Nullable RuntimeException> failure) {
        PasskeyService stub = mock(PasskeyService.class);
        doAnswer(saved -> {
            RuntimeException toThrow = failure.get();
            if (toThrow != null) {
                throw toThrow;
            }
            capturedPasskey.set(saved.getArgument(0));
            capturedActor.set(saved.getArgument(1));
            return null;
        }).when(stub).save(any(), any());
        return repository(stub);
    }

    /** A repository over a passkey service whose live passkeys are {@link #STORED}. */
    private LedgerUserCredentialRepository storedRepository() {
        PasskeyService stub = mock(PasskeyService.class);
        when(stub.findLive(anyString())).thenAnswer(asked -> Optional.ofNullable(STORED.get(asked.<String>getArgument(0))));
        when(stub.live()).thenReturn(
                List.of(WITH_FLAGS_AND_TRANSPORTS, WITHOUT_FLAGS_OR_TRANSPORTS, BLANK_TRANSPORTS_OTHER_USER));
        return repository(stub);
    }

    private LedgerUserCredentialRepository repository(PasskeyService passkeys) {
        return beans.open(givens -> givens.registerBean(PasskeyService.class, () -> passkeys),
                OwnerActorResolver.class, LedgerUserCredentialRepository.class)
                .getBean(LedgerUserCredentialRepository.class);
    }
}
