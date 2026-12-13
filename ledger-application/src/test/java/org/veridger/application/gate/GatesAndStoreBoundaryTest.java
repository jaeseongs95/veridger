// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.ProductVersion;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;

/**
 * Unit boundary tests for {@link WriteGate}, {@link ReadGate}, {@link GateSession}, {@link SignedAttestationVerifier},
 * and {@link AttachmentStore#folder(String)}.
 */
class GatesAndStoreBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    @Test
    @DisplayName("WriteGate enforces authorizeAnyOnProject refusal and requireWorkRulesAcknowledged short-circuit branches")
    void writeGateAuthorizeAnyAndWorkRuleAckGuards() {
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);
        WriteGate gate = new WriteGate(resolver, grants, ciAuth, ackGate, FIXED_CLOCK);

        AuthorId author = AuthorId.of("claude:sess-1");
        ProjectId project = ProjectId.of("P1");
        when(grants.findLive(author, project, T0)).thenReturn(List.of());

        assertThatThrownBy(() -> gate.authorizeAnyOnProject(author, project))
                .isInstanceOf(TrustException.class)
                .extracting(ex -> ((TrustException) ex).code())
                .isEqualTo(TrustCode.SESSION_NOT_GRANTED);

        WorkRuleHeadCache cache = new WorkRuleHeadCache();
        List<Target> targets = List.of(new Target(project, Scope.ISSUE_UPDATE));
        // Short-circuit: console=true, channel=ADMIN, targets=null, targets=empty
        gate.requireWorkRulesAcknowledged(author, Channel.AUTHOR, true, targets, cache);
        gate.requireWorkRulesAcknowledged(author, Channel.ADMIN, false, targets, cache);
        gate.requireWorkRulesAcknowledged(author, Channel.AUTHOR, false, null, cache);
        gate.requireWorkRulesAcknowledged(author, Channel.AUTHOR, false, List.of(), cache);
        verify(ackGate, never()).requireAcknowledged(any(), any(), eq(false), any(), any());

        // Non-bypassing call forwards distinct project IDs
        gate.requireWorkRulesAcknowledged(author, Channel.AUTHOR, false, targets, cache);
        verify(ackGate).requireAcknowledged(author, Channel.AUTHOR, false, List.of(project), cache);

        // GateSession 3-arg constructor
        GateSession consoleSession = new GateSession(author, Channel.REVIEWER, true);
        assertThat(consoleSession.console()).isTrue();
        assertThat(consoleSession.ci()).isNull();
    }

    @Test
    @DisplayName("ReadGate covers allowedProjectValues, blank/null openProjectRead refusal, and blank openProjectsRead fallback")
    void readGateCoversProjectValuesAndBlankGuards() {
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);
        ReadGate readGate = new ReadGate(resolver, grants, FIXED_CLOCK);

        AuthorId author = AuthorId.of("claude:read-1");
        ProjectId p1 = ProjectId.of("P1");
        when(resolver.verify(eq("tok"), any(), eq(""))).thenReturn(author);
        when(grants.liveReadProjectIds(author, T0)).thenReturn(Set.of(p1));

        assertThatThrownBy(() -> readGate.openProjectRead("tok", null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> readGate.openProjectRead("tok", "   "))
                .isInstanceOf(ValidationException.class);

        ReadGate.ReadSession session = readGate.openProjectsRead("tok", "   ");
        assertThat(session.allowedProjectValues()).containsExactly("P1");
    }

    @Test
    @DisplayName("SignedAttestationVerifier treats host-attested tokens claiming ci/ci-oidc namespaces as malformed authors")
    void signedAttestationVerifierRejectsCiNamespaceInHostAttestation() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String keyId = PublicKeys.fingerprint(kp.getPublic());
        AttestationClaims claims = new AttestationClaims(
                "ci:tok-123", "ledger_issue_save", "op-1", "a".repeat(64),
                T0.getEpochSecond(), keyId, ProductVersion.current().text());
        String signed = AttestationToken.sign(claims, kp.getPrivate()).text();

        HostKeyStateRepository keys = mock(HostKeyStateRepository.class);
        AttestationProperties props = new AttestationProperties(Duration.ofMinutes(5));
        SignedAttestationVerifier verifier = new SignedAttestationVerifier(keys, props, FIXED_CLOCK);

        McpCallerResolver.Proof proof = verifier.prove(signed, new ToolCall.Outside(), "op-1");
        assertThat(proof).isInstanceOfSatisfying(McpCallerResolver.Proof.MalformedAuthor.class,
                malformed -> assertThat(malformed.text()).isEqualTo("ci:tok-123"));
    }

    @Test
    @DisplayName("AttachmentStore.folder rejects null, invalid names, and reserved orphans folder")
    void attachmentStoreFolderValidatesNames() {
        AttachmentProperties props = mock(AttachmentProperties.class);
        when(props.directory()).thenReturn(Path.of("attachments"));
        AttachmentStore store = new AttachmentStore(props, mock(PrivateFiles.class), mock(AttachmentKeys.class),
                mock(SegmentCipher.class));

        assertThatThrownBy(() -> store.folder(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.folder("BadName")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.folder("orphans")).isInstanceOf(IllegalArgumentException.class);
        assertThat(store.folder("test-ingest")).isNotNull();
    }
}
