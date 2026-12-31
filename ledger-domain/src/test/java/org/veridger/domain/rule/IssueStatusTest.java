// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.veridger.domain.rule.IssueStatus.ACTIVE;
import static org.veridger.domain.rule.IssueStatus.DISPUTED;
import static org.veridger.domain.rule.IssueStatus.MERGED;
import static org.veridger.domain.rule.IssueStatus.NOT_AN_ISSUE;
import static org.veridger.domain.rule.IssueStatus.OPEN;
import static org.veridger.domain.rule.IssueStatus.RESOLVED;
import static org.veridger.domain.rule.IssueStatus.VERIFIED;


import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Spec;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;

/** DOM-009–DOM-015, VRF-001, VRF-011: the transitions of an issue. */
@VeridgerKind("UNIT")
class IssueStatusTest {

    private static final Evidence EVIDENCE = Evidence.of("https://ci.example/run/1", null);

    private static final AuthorId ME = AuthorId.of("claude:me");

    private static final AuthorId OTHER = AuthorId.of("codex:other");

    private static final IssueId SELF = IssueId.of("E2E-I-0001");

    private static final IssueId LIVE = IssueId.of("E2E-I-0002");

    private static final DeliverableHistory OTHER_DELIV = new DeliverableHistory(List.of(OTHER.sessionKey()), List.of());

    private static final DeliverableHistory OWN_DELIV = new DeliverableHistory(List.of(ME.sessionKey()), List.of());

    private static void issue(IssueStatus from, IssueStatus to, Evidence evidence, DeliverableHistory deliverables,
            @Nullable MergeTarget target) {
        from.requireTransitionTo(to, evidence, deliverables, ME.sessionKey(), SELF, target);
    }

    @DisplayName("DOM-009: every pair follows the rules")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2165")
    void dom009_everyPairFollowsTheRules() {
        // all 49 pairs: what each status moves to when the evidence, a deliverable of another session and a target are there
        Map<IssueStatus, Set<IssueStatus>> allowed = Map.of(
                OPEN, EnumSet.of(ACTIVE, RESOLVED, NOT_AN_ISSUE, DISPUTED, MERGED),
                ACTIVE, EnumSet.of(OPEN, RESOLVED, NOT_AN_ISSUE, DISPUTED, MERGED),
                RESOLVED, EnumSet.of(OPEN, VERIFIED, NOT_AN_ISSUE, DISPUTED, MERGED),
                VERIFIED, EnumSet.of(OPEN, RESOLVED, NOT_AN_ISSUE, DISPUTED, MERGED),
                NOT_AN_ISSUE, EnumSet.of(OPEN, RESOLVED, DISPUTED, MERGED),
                DISPUTED, EnumSet.of(OPEN, RESOLVED, NOT_AN_ISSUE, MERGED),
                MERGED, EnumSet.of(OPEN, RESOLVED, NOT_AN_ISSUE, DISPUTED));
        assertThat(allowed).containsOnlyKeys(IssueStatus.values());
        MergeTarget live = new MergeTarget(LIVE, OPEN);
        for (IssueStatus from : IssueStatus.values()) {
            for (IssueStatus to : IssueStatus.values()) {
                if (allowed.get(from).contains(to)) {
                    assertThatCode(() -> issue(from, to, EVIDENCE, OTHER_DELIV, live)).as("%s -> %s", from, to)
                            .doesNotThrowAnyException();
                } else {
                    Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                            () -> issue(from, to, EVIDENCE, OTHER_DELIV, live));
                }
            }
        }
    }

    @DisplayName("DOM-010: resolved needs a deliverable")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2169")
    void dom010_resolvedNeedsADeliverable() {
        Expect.assertFailsWith(TransitionCode.DELIVERABLE_REQUIRED,
                () -> issue(IssueStatus.OPEN, IssueStatus.RESOLVED, Evidence.NONE, DeliverableHistory.NONE, null));
        assertThatCode(() -> issue(IssueStatus.OPEN, IssueStatus.RESOLVED, Evidence.NONE, OWN_DELIV, null))
                .doesNotThrowAnyException();
    }

    @DisplayName("DOM-011: verified only from resolved")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2174")
    void dom011_verifiedOnlyFromResolved() {
        for (IssueStatus from : List.of(IssueStatus.OPEN, IssueStatus.ACTIVE, IssueStatus.NOT_AN_ISSUE, IssueStatus.DISPUTED,
                IssueStatus.MERGED)) {
            Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                    () -> issue(from, IssueStatus.VERIFIED, Evidence.NONE, DeliverableHistory.NONE, null));
        }
    }

    @DisplayName("DOM-012 / VRF-010: verified checks evidence then deliverable then session")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2163")
    void dom012_verifiedChecksEvidenceThenDeliverableThenSession() {
        IssueStatus resolved = IssueStatus.RESOLVED;
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                () -> issue(resolved, IssueStatus.VERIFIED, Evidence.NONE, DeliverableHistory.NONE, null));
        Expect.assertFailsWith(TransitionCode.DELIVERABLE_REQUIRED,
                () -> issue(resolved, IssueStatus.VERIFIED, EVIDENCE, DeliverableHistory.NONE, null));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION,
                () -> issue(resolved, IssueStatus.VERIFIED, EVIDENCE, OWN_DELIV, null));
        assertThatCode(() -> issue(resolved, IssueStatus.VERIFIED, EVIDENCE, OTHER_DELIV, null))
                .doesNotThrowAnyException();
        DeliverableHistory mixed = new DeliverableHistory(List.of(ME.sessionKey(), OTHER.sessionKey()), List.of());
        Expect.assertFailsWith(TransitionCode.SAME_SESSION,
                () -> issue(resolved, IssueStatus.VERIFIED, EVIDENCE, mixed, null));
        DeliverableHistory mixedReversed = new DeliverableHistory(List.of(OTHER.sessionKey(), ME.sessionKey()), List.of());
        Expect.assertFailsWith(TransitionCode.SAME_SESSION,
                () -> issue(resolved, IssueStatus.VERIFIED, EVIDENCE, mixedReversed, null));
    }

    @DisplayName("VRF-011: the verifier is no reporter either")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2170")
    void vrf011_theVerifierIsNoReporterEither() {
        IssueStatus resolved = IssueStatus.RESOLVED;
        AuthorId registrar = AuthorId.of("claude:registrar");
        AuthorId observer = AuthorId.of("codex:observer");
        AuthorId contributor = AuthorId.of("codex:contributor");
        AuthorId independent = AuthorId.of("claude:independent");
        DeliverableHistory facts = new DeliverableHistory(List.of(contributor.sessionKey()),
                List.of(registrar.sessionKey(), observer.sessionKey()));
        for (AuthorId participant : List.of(registrar, observer, contributor)) {
            Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> resolved.requireTransitionTo(IssueStatus.VERIFIED,
                    EVIDENCE, facts, participant.sessionKey(), SELF, null));
        }
        assertThatCode(() -> resolved.requireTransitionTo(IssueStatus.VERIFIED, EVIDENCE, facts,
                independent.sessionKey(), SELF, null)).doesNotThrowAnyException();
        DeliverableHistory noReporter = new DeliverableHistory(List.of(contributor.sessionKey()), List.of());
        assertThatCode(() -> resolved.requireTransitionTo(IssueStatus.VERIFIED, EVIDENCE, noReporter,
                registrar.sessionKey(), SELF, null)).doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> resolved.requireTransitionTo(IssueStatus.VERIFIED,
                Evidence.NONE, facts, registrar.sessionKey(), SELF, null));
        Expect.assertFailsWith(TransitionCode.DELIVERABLE_REQUIRED, () -> resolved.requireTransitionTo(IssueStatus.VERIFIED,
                EVIDENCE, new DeliverableHistory(List.of(), List.of(registrar.sessionKey())),
                registrar.sessionKey(), SELF, null));
        assertThat(DeliverableHistory.NONE.hasDeliverable()).isFalse();
        assertThat(DeliverableHistory.NONE.involves(registrar.sessionKey())).isFalse();
        assertThat(facts.involves(observer.sessionKey())).isTrue();
    }

    @DisplayName("VRF-001: only a verified issue or spec refuses a content change")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2158")
    void vrf001_onlyAVerifiedIssueOrSpecRefusesAContentChange() {
        for (IssueStatus status : IssueStatus.values()) {
            Issue issue = DomainFixtures.issue(status, status == IssueStatus.MERGED ? LIVE : null);
            if (status == IssueStatus.VERIFIED) {
                assertThat(Expect.failsWith(TransitionCode.VERIFIED_ENTITY, issue::requireNotVerified).args())
                        .containsExactly(issue.id().value());
            } else {
                assertThatCode(issue::requireNotVerified).as(status.name()).doesNotThrowAnyException();
            }
        }
        for (SpecStatus status : SpecStatus.values()) {
            Spec spec = DomainFixtures.spec(status);
            if (status == SpecStatus.VERIFIED) {
                assertThat(Expect.failsWith(TransitionCode.VERIFIED_ENTITY, spec::requireNotVerified).args())
                        .containsExactly(spec.id().value());
            } else {
                assertThatCode(spec::requireNotVerified).as(status.name()).doesNotThrowAnyException();
            }
        }
    }

    @DisplayName("DOM-013: leaving verified needs evidence after the deliverable check")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2166")
    void dom013_leavingVerifiedNeedsEvidenceAfterTheDeliverableCheck() {
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                () -> issue(IssueStatus.VERIFIED, IssueStatus.OPEN, Evidence.NONE, OTHER_DELIV, null));
        assertThatCode(() -> issue(IssueStatus.VERIFIED, IssueStatus.OPEN, EVIDENCE, OTHER_DELIV, null))
                .doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.DELIVERABLE_REQUIRED,
                () -> issue(IssueStatus.VERIFIED, IssueStatus.RESOLVED, Evidence.NONE, DeliverableHistory.NONE, null));
    }

    @DisplayName("DOM-014: not an issue and disputed need evidence")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2171")
    void dom014_notAnIssueAndDisputedNeedEvidence() {
        for (IssueStatus to : List.of(IssueStatus.NOT_AN_ISSUE, IssueStatus.DISPUTED)) {
            Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                    () -> issue(IssueStatus.OPEN, to, Evidence.NONE, DeliverableHistory.NONE, null));
        }
    }

    @DisplayName("DOM-015: merge needs a live target and merged into follows the status")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2173")
    void dom015_mergeNeedsALiveTargetAndMergedIntoFollowsTheStatus() {
        for (MergeTarget bad : new @Nullable MergeTarget[] {null, new MergeTarget(SELF, IssueStatus.OPEN),
                new MergeTarget(LIVE, IssueStatus.MERGED)}) {
            Expect.assertFailsWith(TransitionCode.MERGE_TARGET_INVALID,
                    () -> issue(IssueStatus.OPEN, IssueStatus.MERGED, Evidence.NONE, DeliverableHistory.NONE, bad));
        }
        assertThatCode(() -> issue(IssueStatus.OPEN, IssueStatus.MERGED, Evidence.NONE, DeliverableHistory.NONE,
                new MergeTarget(LIVE, IssueStatus.RESOLVED))).doesNotThrowAnyException();

        Instant now = Instant.parse("2026-11-05T10:00:00Z");
        Issue open = DomainFixtures.issue(IssueStatus.OPEN, null);
        Issue merged = open.transitioned(IssueStatus.MERGED, LIVE, now);
        assertThat(merged.mergedInto()).isEqualTo(LIVE);
        assertThat(merged.transitioned(IssueStatus.OPEN, null, now).mergedInto()).isNull();
        Expect.assertNotStorable(open.transitioned(IssueStatus.MERGED, null, now),
                "merged_into", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS);
        Expect.assertNotStorable(open.transitioned(IssueStatus.MERGED, open.id(), now),
                "merged_into", ValidationReason.MUST_NOT_BE_THE_ISSUE_ITSELF);
        Expect.assertNotStorable(merged.transitioned(IssueStatus.OPEN, LIVE, now),
                "merged_into", ValidationReason.SET_EXACTLY_WHEN_STATUS_IS);
    }
}
