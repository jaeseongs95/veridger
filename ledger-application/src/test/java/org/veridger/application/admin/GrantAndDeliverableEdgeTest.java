// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SessionPage;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.DeliverableService;
import org.veridger.application.read.DeliverableService.DeliverableDetail;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.TestOwners;

/** The edges of the grants and deliverable screens and of the revocation of every grant of a session. */
@VeridgerKind("UNIT")
class GrantAndDeliverableEdgeTest {

    private static final Instant NOW = Instant.parse("2026-12-07T09:00:00Z");
    private static final AuthorId AUTHOR = AuthorId.of("claude:edge");
    private static final OwnerIdentity OWNER = TestOwners.OWNER;

    /** A failure page that keeps the page it is given and never reads it (the operation is refused before). */
    private static final FailurePage<GrantScreens.Access> UNREAD = _ -> { };

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1142")
    @Test
    @DisplayName("FUP-27: a revocation with a blank project and a blank permission revokes every live grant of the session, "
            + "leaves a session that is already closed as it is and writes one audit row for all of them")
    void fup27_blankProjectAndScopeRevokeEverything() {
        GrantStateRepository state = mock(GrantStateRepository.class);
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        ProjectPinner pinner = mock(ProjectPinner.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        GrantService service = new GrantService(state, mock(SessionGrantRepository.class), sessions,
                mock(ProjectRepository.class), pinner, mock(IdAllocator.class), audit, Clock.fixed(NOW, ZoneOffset.UTC));
        when(sessions.lockLatest(AUTHOR)).thenReturn(new LedgerSession(AUTHOR.value(), 3L, null, LedgerSession.Flag.NO,
                LedgerSession.Flag.NO, 0L, NOW));
        when(state.revokeLive(AUTHOR, null, null, NOW)).thenReturn(2);

        assertThat(service.revoke(new RevokeCommand(AUTHOR.value(), " ", " "), OWNER)).isEqualTo(2);

        verify(audit).record(OWNER, OwnerAction.GRANT_REVOKED, AUTHOR.value(), "scope=all revoked=2");
        verify(sessions, never()).end(any(), anyBoolean());
        verifyNoInteractions(pinner);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1141")
    @Test
    @DisplayName("FUP-27: deleting a session is refused on the name to confirm when no name is typed, telling the name, and on "
            + "the author when no session is named, and nothing is deleted")
    void fup27_deleteNeedsANameAndASession() {
        GrantService grants = mock(GrantService.class);
        SessionAliasService aliases = mock(SessionAliasService.class);
        GrantScreens screens = new GrantScreens(grants, aliases, mock(ChoiceLists.class), mock(PageSessions.class),
                mock(GrantPresetService.class));
        when(aliases.sessionsFor(List.of(AUTHOR.value()))).thenReturn(List.of());

        assertThatThrownBy(() -> screens.deleteSession(AUTHOR.value(), 1L, null, GrantScreens.Narrowing.NONE, OWNER, UNREAD))
                .satisfies(refusal("confirmName", ValidationReason.MUST_MATCH, AUTHOR.value()));
        assertThatThrownBy(() -> screens.deleteSession(AUTHOR.value(), 1L, AUTHOR.value() + "\u000B", GrantScreens.Narrowing.NONE,
                OWNER, UNREAD)).as("a control character is not cleaned away")
                .satisfies(refusal("confirmName", ValidationReason.MUST_MATCH, AUTHOR.value()));
        assertThatThrownBy(() -> screens.deleteSession(null, 1L, "anything", GrantScreens.Narrowing.NONE, OWNER, UNREAD))
                .satisfies(refusal("author", ValidationReason.REQUIRED));
        verify(grants, never()).deleteSession(anyString(), anyLong(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7601")
    @Test
    @DisplayName("FUP-27: a narrowing by permissions asks for the grants of these permissions, in the order of the "
            + "choices")
    void fup27_scopeNarrowingNamesThePermissions() {
        GrantService grants = mock(GrantService.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        PageSessions pageSessions = mock(PageSessions.class);
        GrantScreens screens = new GrantScreens(grants, mock(SessionAliasService.class), choices, pageSessions,
                mock(GrantPresetService.class));
        when(choices.orderedProjects()).thenReturn(List.of());
        when(pageSessions.of(any())).thenReturn(List.of());
        when(grants.liveOf(any())).thenReturn(List.of());
        when(grants.sessionCountsByHost()).thenReturn(Map.of());
        SessionListFilter wanted = new SessionListFilter(null, null, null, List.of("ISSUE_CREATE", "VERIFY"), null);
        when(grants.sessionPage(wanted, SessionListSort.ALIAS, null, 10)).thenReturn(new SessionPage(List.of(), null));

        GrantScreens.Access access = screens.page(new GrantScreens.Narrowing(null, null, null,
                List.of("verify", "issue_create"), null, null, 10, null, null));

        assertThat(access.page()).isEmpty();
        assertThat(access.matchingCount()).isZero();
        verify(grants).sessionPage(wanted, SessionListSort.ALIAS, null, 10);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1139")
    @Test
    @DisplayName("FUP-28: the page of a deliverable whose target names no project shows no project name and asks for no "
            + "project; without an attachment it shows no panel and lists the recorder")
    void fup28_deliverableWithoutAProject() {
        ChoiceLists choices = mock(ChoiceLists.class);
        DeliverableService deliverables = mock(DeliverableService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        AttachmentPanels panels = mock(AttachmentPanels.class);
        DeliverableScreens screens = new DeliverableScreens(choices, deliverables, pageSessions, panels);
        DeliverableView view = new DeliverableView(5L, "TEST", "ref-1", null, "ran", null, null, null, null, "claude:a", NOW);
        when(deliverables.deliverable("5")).thenReturn(new DeliverableDetail("task", "PRJ-T-0001", null, "t", view, List.of()));
        when(pageSessions.of(any())).thenReturn(List.of());

        PageModel page = screens.deliverable("5");

        assertThat(page.attributes()).containsEntry("projectName", null).containsEntry("deliverables", List.of(view))
                .doesNotContainKey("attachment");
        verify(choices, never()).projectName(any());
        verify(panels).downloadableFilesByAttachment(List.of());
    }
}
