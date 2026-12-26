// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;

/**
 * Unit boundary tests for {@link WriteGate}, {@link ReadGate}, {@link GateSession}, {@link SignedAttestationVerifier},
 * and {@link AttachmentStore#folder(String)}.
 */
@VeridgerKind("UNIT")
class GatesAndStoreBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1492")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1491")
    @Test
    @DisplayName("ReadGate enforces live READ grants on openProjectRead and openAnyRead, rejects blank projects, and returns allowedProjectsOf")
    void readGateCoversProjectValuesAndBlankGuards() {
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);
        ReadGate readGate = new ReadGate(resolver, grants, FIXED_CLOCK);

        AuthorId author = AuthorId.of("claude:read-1");
        ProjectId p1 = ProjectId.of("P1");
        ProjectId p2 = ProjectId.of("P2");
        when(resolver.verify(eq("tok"), any(), eq(""))).thenReturn(author);
        when(grants.liveReadProjectIds(author, T0)).thenReturn(Set.of(p1));
        when(grants.hasLive(author, p1, Scope.READ, T0)).thenReturn(true);
        when(grants.hasLive(author, p2, Scope.READ, T0)).thenReturn(false);

        assertThatThrownBy(() -> readGate.openProjectRead("tok", null))
                .satisfies(refusal("project", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> readGate.openProjectRead("tok", "   "))
                .satisfies(refusal("project", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> readGate.openProjectRead("tok", Character.toString(0x3164)))
                .satisfies(refusal("project", ValidationReason.REQUIRED));
        // a control character is not a blank: it is refused and never read as "every project"
        assertThatThrownBy(() -> readGate.openProjectRead("tok", "\t"))
                .satisfies(refusal("project", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> readGate.openProjectsRead("tok", "\t"))
                .satisfies(refusal("project", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));

        // openProjectRead refuses ungranted project with SESSION_NOT_GRANTED and grants permitted project
        assertThatThrownBy(() -> readGate.openProjectRead("tok", "P2"))
                .isInstanceOfSatisfying(TrustException.class,
                        ex -> assertThat(ex.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));
        ReadGate.ReadSession granted = readGate.openProjectRead("tok", " P1 ");
        assertThat(granted.author()).isEqualTo(author);
        assertThat(granted.allowedProjects()).containsExactly(p1);

        // openProjectsRead falls back to openAnyRead when blank and enforces openProjectRead when provided
        ReadGate.ReadSession session = readGate.openProjectsRead("tok", "   ");
        assertThat(session.allowedProjectValues()).containsExactly("P1");
        assertThat(readGate.openProjectsRead("tok", "P1").allowedProjects()).containsExactly(p1);
        assertThatThrownBy(() -> readGate.openProjectsRead("tok", "P2"))
                .isInstanceOfSatisfying(TrustException.class,
                        ex -> assertThat(ex.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

        // openAnyRead refuses caller with no live READ grants
        AuthorId ungranted = AuthorId.of("claude:no-read");
        when(resolver.verify(eq("no-tok"), any(), eq(""))).thenReturn(ungranted);
        when(grants.liveReadProjectIds(ungranted, T0)).thenReturn(Set.of());
        assertThatThrownBy(() -> readGate.openAnyRead("no-tok"))
                .isInstanceOfSatisfying(TrustException.class,
                        ex -> assertThat(ex.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

        assertThat(readGate.allowedProjectsOf(author)).containsExactly(p1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7644")
    @Test
    @DisplayName("WriteGate looks up nothing for a caller that cannot prove its author, even for a verification")
    void nothingIsLookedUpForAnUnprovenCaller() {
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);
        WriteGate gate = new WriteGate(resolver, grants, mock(CiAuthService.class), mock(WorkRuleAckGate.class), FIXED_CLOCK);
        TrustException unproven = new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
        when(resolver.verifyForWrite(eq("bad-actor"), any(), eq("op-v"))).thenThrow(unproven);
        AtomicInteger lookups = new AtomicInteger();

        assertThatThrownBy(() -> gate.open("bad-actor", "op-v", Channel.AUTHOR, () -> {
            lookups.incrementAndGet();
            return Resolution.found(ProjectId.of("P1"), "issue", "P1-I-0001", Scope.VERIFY);
        }, (_, _) -> Optional.empty(), null)).isSameAs(unproven);

        assertThat(lookups).hasValue(0);
        verifyNoInteractions(grants);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7645")
    @Test
    @DisplayName("WriteGate reads all the grants of an author only when it refuses a record found by its id")
    void aWriteThatGoesOnCostsNoLookupOfTheGrants() {
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);
        WriteGate gate = new WriteGate(resolver, grants, mock(CiAuthService.class), mock(WorkRuleAckGate.class), FIXED_CLOCK);
        AuthorId author = AuthorId.of("claude:s1");
        ProjectId project = ProjectId.of("P1");
        when(resolver.verifyForWrite(any(), any(), any())).thenReturn(author);
        when(grants.hasLive(eq(author), eq(project), eq(Scope.ISSUE_UPDATE), any())).thenReturn(true);
        Resolution issue = Resolution.found(project, "issue", "P1-I-0001", Scope.ISSUE_UPDATE);

        gate.open("actor", "op", Channel.AUTHOR, () -> issue, (_, _) -> Optional.empty(), null);

        verify(grants, never()).findLive(any(), any());
        assertThatThrownBy(() -> gate.open("actor", "op", Channel.AUTHOR,
                () -> issue.and(Resolution.found(ProjectId.of("P2"), "task", "P2-T-0001", Scope.ISSUE_UPDATE)),
                (_, _) -> Optional.empty(), null)).isInstanceOfSatisfying(LookupException.class,
                        hidden -> assertThat(hidden.args()).containsExactly("issue", "P1-I-0001"));
        verify(grants, times(1)).findLive(any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1489")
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
        SignedAttestationVerifier verifier = new SignedAttestationVerifier(keys, props, FIXED_CLOCK,
                SignedAttestationVerifier.newDummyKey());

        McpCallerResolver.Proof proof = verifier.prove(signed, new ToolCall.Outside(), "op-1");
        assertThat(proof).isInstanceOfSatisfying(McpCallerResolver.Proof.MalformedAuthor.class,
                malformed -> assertThat(malformed.text()).isEqualTo("ci:tok-123"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1490")
    @Test
    @DisplayName("AttachmentStore.folder rejects null, invalid names, and reserved orphans folder")
    void attachmentStoreFolderValidatesNames() {
        AttachmentProperties props = mock(AttachmentProperties.class);
        when(props.directory()).thenReturn(Path.of("attachments"));
        AttachmentStore store = AttachmentStore.create(props, mock(PrivateFiles.class), mock(AttachmentKeys.class),
                mock(SegmentCipher.class));

        assertThatThrownBy(() -> store.folder(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a folder of the product: null");
        assertThatThrownBy(() -> store.folder("BadName")).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a folder of the product: BadName");
        assertThatThrownBy(() -> store.folder("orphans")).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a folder of the product: orphans");
        assertThat(store.folder("test-ingest")).isNotNull();
    }
}
