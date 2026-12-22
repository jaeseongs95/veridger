// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SessionPage;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.MilestoneService.Change;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.MilestoneService.ItemRef;
import org.veridger.application.admin.MilestoneService.MilestoneItems;
import org.veridger.application.admin.MilestoneService.Outcome;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.application.write.ReopenedMilestones;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.LedgerSessionRepository.SessionKey;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionSort;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;

/**
 * Branch and boundary unit tests for {@link GrantService} and the other console services.
 */
class AdminServicesBranchTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("claude:admin-test");
    private static final ProjectId PROJECT = ProjectId.of("p1");
    private static final OwnerIdentity OWNER = TestOwners.OWNER;

    @Test
    @DisplayName("GrantService handles session creation races, grant duplicate races, bundle splits, and outlives comparisons")
    void grantServiceWriteAndSplitBranches() {
        GrantStateRepository state = mock(GrantStateRepository.class);
        SessionGrantRepository grants = mock(SessionGrantRepository.class);
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ProjectPinner pinner = mock(ProjectPinner.class);
        IdAllocator ids = mock(IdAllocator.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        GrantService service = new GrantService(state, grants, sessions, projects, pinner, ids, audit, CLOCK);

        when(projects.existsById(PROJECT)).thenReturn(true);
        when(ids.next(Counter.SESSION_GRANT)).thenReturn(10L, 11L, 12L, 13L, 14L, 15L);

        // Null scopes rejected
        assertThatThrownBy(() -> service.grant(new GrantCommand(AUTHOR.value(), PROJECT.value(), null, null, null), OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));

        // DuplicateKeyException on sessions.insert when latest session is disabled -> DUPLICATE_KEY
        LedgerSession disabled = new LedgerSession(AUTHOR.value(), 2L, "old-alias", LedgerSession.Flag.NO,
                LedgerSession.Flag.NO, 0L, NOW);
        when(sessions.lockLatest(AUTHOR)).thenReturn(disabled);
        doThrow(new DuplicateKeyException("session race")).when(sessions)
                .insert(AUTHOR, 3L, "old-alias", true, NOW);
        assertThatThrownBy(() -> service.grant(new GrantCommand(AUTHOR.value(), PROJECT.value(),
                List.of("issue_create"), "   ", null), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // DuplicateKeyException on grants.insert -> DUPLICATE_KEY
        LedgerSession enabled = new LedgerSession(AUTHOR.value(), 3L, "alias", LedgerSession.Flag.YES,
                LedgerSession.Flag.NO, 0L, NOW);
        when(sessions.lockLatest(AUTHOR)).thenReturn(enabled);
        when(grants.findByActiveKey(anyString())).thenReturn(Optional.empty());
        doThrow(new DuplicateKeyException("grant race")).when(grants).insert(any(SessionGrant.class));
        assertThatThrownBy(() -> service.grant(new GrantCommand(AUTHOR.value(), PROJECT.value(),
                List.of("issue_create"), null, null), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // Reset grants.insert mock for syncProjectScopes bundle split + outlives branches
        GrantService fresh = new GrantService(state, mock(SessionGrantRepository.class), sessions, projects, pinner,
                ids, audit, CLOCK);
        Instant tShort = NOW.plusSeconds(60);
        Instant tLong = NOW.plusSeconds(3600);

        // Bundle ISSUE (never expires) + individual ISSUE_CREATE (expires tShort) + individual ISSUE_UPDATE (never expires)
        // Desired: ISSUE_CREATE, ISSUE_UPDATE -> bundle revoked; ISSUE_CREATE outlives (bundle null > tShort) -> split;
        // ISSUE_UPDATE does NOT outlive (individual null) -> kept!
        SessionGrant bundleNever = SessionGrant.issue(1L, AUTHOR, PROJECT, Scope.ISSUE, AuthorId.OWNER, NOW, null, "b", 3L);
        SessionGrant indShort = SessionGrant.issue(2L, AUTHOR, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, tShort, "i", 3L);
        SessionGrant indNever = SessionGrant.issue(3L, AUTHOR, PROJECT, Scope.ISSUE_UPDATE, AuthorId.OWNER, NOW, null, "i2", 3L);
        when(state.findLive(AUTHOR, PROJECT, NOW)).thenReturn(List.of(bundleNever, indShort, indNever));
        when(state.revoke(1L, NOW)).thenReturn(true);

        SyncResult splitNever = fresh.syncProjectScopes(
                new SyncCommand(AUTHOR.value(), PROJECT.value(), List.of("issue_create", "issue_update"), null, null), OWNER);
        assertThat(splitNever.added()).isEqualTo(1);
        assertThat(splitNever.revoked()).isEqualTo(2);

        // Bundle ISSUE (expires tLong) + individual ISSUE_CREATE (expires tShort) -> bundle outlives -> split!
        // Plus individual ISSUE_UPDATE (expires tLong) -> bundle does NOT outlive (equal) -> kept!
        SessionGrant bundleLong = SessionGrant.issue(4L, AUTHOR, PROJECT, Scope.ISSUE, AuthorId.OWNER, NOW, tLong, "b", 3L);
        SessionGrant indLong = SessionGrant.issue(5L, AUTHOR, PROJECT, Scope.ISSUE_UPDATE, AuthorId.OWNER, NOW, tLong, "u", 3L);
        when(state.findLive(AUTHOR, PROJECT, NOW)).thenReturn(List.of(bundleLong, indShort, indLong));
        when(state.revoke(4L, NOW)).thenReturn(true);
        SyncResult splitLong = fresh.syncProjectScopes(
                new SyncCommand(AUTHOR.value(), PROJECT.value(), List.of("issue_create", "issue_update"), null, null), OWNER);
        assertThat(splitLong.added()).isEqualTo(1);

        // Revoke failure during syncProjectScopes throws CONCURRENT_MODIFICATION
        when(state.findLive(AUTHOR, PROJECT, NOW)).thenReturn(List.of(indNever));
        when(state.revoke(3L, NOW)).thenReturn(false);
        assertThatThrownBy(() -> fresh.syncProjectScopes(
                new SyncCommand(AUTHOR.value(), PROJECT.value(), List.of(), null, null), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // Revoking a sub-scope when a live bundle exists splits the bundle via syncProjectScopes
        when(state.findLive(AUTHOR, PROJECT, NOW)).thenReturn(List.of(bundleNever));
        when(state.revoke(1L, NOW)).thenReturn(true);
        int splitRevoked = fresh.revoke(new RevokeCommand(AUTHOR.value(), PROJECT.value(), "issue_create"), OWNER);
        assertThat(splitRevoked).isEqualTo(1);

        // Revoking a sub-scope when no live bundle exists revokes directly and closes session if no grants left
        when(state.findLive(AUTHOR, PROJECT, NOW)).thenReturn(List.of());
        when(state.revokeLive(AUTHOR, PROJECT, Scope.ISSUE_CREATE, NOW)).thenReturn(1);
        when(state.findLive(AUTHOR, NOW)).thenReturn(List.of());
        assertThat(fresh.revoke(new RevokeCommand(AUTHOR.value(), PROJECT.value(), "issue_create"), OWNER)).isEqualTo(1);
        verify(sessions).end(enabled, false);
    }

    @Test
    @DisplayName("GrantService covers deleteSession validation, session paging, host counts, liveOf, and activeScopeCount overlaps")
    void grantServiceDeleteSessionAndReadBranches() {
        GrantStateRepository state = mock(GrantStateRepository.class);
        SessionGrantRepository grants = mock(SessionGrantRepository.class);
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ProjectPinner pinner = mock(ProjectPinner.class);
        IdAllocator ids = mock(IdAllocator.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        GrantService service = new GrantService(state, grants, sessions, projects, pinner, ids, audit, CLOCK);

        // deleteSession rejects null session, wrong generation number, or already-deleted session
        when(sessions.lockLatest(AUTHOR)).thenReturn(null);
        assertThatThrownBy(() -> service.deleteSession(AUTHOR.value(), 1L, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        LedgerSession active = new LedgerSession(AUTHOR.value(), 2L, "a", LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0L, NOW);
        when(sessions.lockLatest(AUTHOR)).thenReturn(active);
        assertThatThrownBy(() -> service.deleteSession(AUTHOR.value(), 1L, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        LedgerSession deleted = new LedgerSession(AUTHOR.value(), 2L, "a", LedgerSession.Flag.NO, LedgerSession.Flag.YES, 0L, NOW);
        when(sessions.lockLatest(AUTHOR)).thenReturn(deleted);
        assertThatThrownBy(() -> service.deleteSession(AUTHOR.value(), 2L, OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // deleteSession succeeds on matching live generation
        when(sessions.lockLatest(AUTHOR)).thenReturn(active);
        when(state.revokeLive(AUTHOR, null, null, NOW)).thenReturn(2);
        service.deleteSession(AUTHOR.value(), 2L, OWNER);
        verify(sessions).end(active, true);

        // sessionPage: truncated vs last page; the next place is the key of the last session of the page in the order
        LedgerSession s1 = new LedgerSession("claude:a", 1L, null, LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0L, NOW);
        LedgerSession s2 = new LedgerSession("claude:b", 1L, null, LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0L, NOW);
        LedgerSessionRepository.ListedSession r1 = new LedgerSessionRepository.ListedSession(s1, NOW, null, "claude:a");
        LedgerSessionRepository.ListedSession r2 = new LedgerSessionRepository.ListedSession(s2, null, null, "claude:b");
        ListedSession l1 = new ListedSession(s1, NOW, null, "claude:a");
        ListedSession l2 = new ListedSession(s2, null, null, "claude:b");
        when(sessions.listedPage(SessionFilter.ALL, NOW, SessionSort.RECENT, null, 2)).thenReturn(List.of(r1, r2));
        SessionPage truncated = service.sessionPage(SessionListFilter.ALL, SessionListSort.RECENT, null, 1);
        assertThat(truncated.sessions()).containsExactly(l1);
        assertThat(truncated.next()).isEqualTo(new SessionListKey(null, NOW, "claude:a"));

        SessionListKey after = new SessionListKey(null, NOW, "claude:a");
        when(sessions.listedPage(SessionFilter.ALL, NOW, SessionSort.RECENT, new SessionKey(null, NOW, "claude:a"), 2))
                .thenReturn(List.of(r2));
        SessionPage last = service.sessionPage(SessionListFilter.ALL, SessionListSort.RECENT, after, 1);
        assertThat(last.sessions()).containsExactly(l2);
        assertThat(last.next()).isNull();

        // listedSession: the one session of the author when the narrowing lets it through
        when(sessions.listedPage(SessionFilter.ALL.forAuthor("claude:a"), NOW, SessionSort.ALIAS, null, 1))
                .thenReturn(List.of(r1));
        assertThat(service.listedSession(SessionListFilter.ALL, "claude:a")).contains(l1);
        assertThat(service.listedSession(SessionListFilter.ALL, "claude:zz")).isEmpty();

        when(sessions.countListed(SessionFilter.ALL, NOW)).thenReturn(2);
        when(sessions.countListedByHost()).thenReturn(Map.of("claude", 2));
        when(state.findLiveOf(List.of("claude:a"), NOW)).thenReturn(List.of());
        assertThat(service.countSessions(SessionListFilter.ALL)).isEqualTo(2);
        assertThat(service.sessionCountsByHost()).containsEntry("claude", 2);
        assertThat(service.liveOf(List.of("claude:a"))).isEmpty();
    }

    @Test
    @DisplayName("GrantScreens short-circuits countSessions on non-truncated page 1 and counts on truncated or cursor pages; a cursor of another order or of an earlier edition starts at the first page")
    void grantScreensMatchingCountShortCircuit() {
        GrantService grants = mock(GrantService.class);
        SessionAliasService aliases = mock(SessionAliasService.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        PageSessions pageSessions = mock(PageSessions.class);
        GrantScreens screens = new GrantScreens(grants, aliases, choices, pageSessions, mock(GrantPresetService.class));

        LedgerSession s1 = new LedgerSession("claude:a", 1L, "A", LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0L, NOW);
        ListedSession l1 = new ListedSession(s1, null, null, "a");
        List<ProjectView> mixedProjects = List.of(
                new ProjectView("p1", "P1", "Active", "Active", true, 1L),
                new ProjectView("p2", "P2", "Inactive", "Inactive", false, 1L));
        when(choices.orderedProjects()).thenReturn(mixedProjects);
        when(pageSessions.of(any())).thenReturn(List.of(s1));
        when(grants.liveOf(any())).thenReturn(List.of());
        when(grants.sessionCountsByHost()).thenReturn(Map.of("claude", 1));
        SessionListFilter granted = SessionListFilter.ALL.withStatus(SessionListStatus.GRANTED);
        when(grants.countSessions(granted)).thenReturn(1);

        // Page 1 non-truncated (no cursor, or one that is not a cursor of this order) -> skips countSessions
        when(grants.sessionPage(SessionListFilter.ALL, SessionListSort.ALIAS, null, 10)).thenReturn(new SessionPage(List.of(l1), null));
        GrantScreens.Access firstAccess = screens.page(narrowing(10, null));
        assertThat(firstAccess.matchingCount()).isEqualTo(1);
        assertThat(firstAccess.grantedCount()).isEqualTo(1);
        assertThat(firstAccess.nextCursor()).isNull();
        assertThat(firstAccess.selected()).isEmpty();
        assertThat(firstAccess.choice().projects()).extracting(ProjectView::id).containsExactly("p1");
        assertThat(firstAccess.allProjects()).extracting(ProjectView::id).containsExactly("p1", "p2");
        assertThat(firstAccess.projectNames()).containsEntry("p1", "Active").containsEntry("p2", "Inactive");
        assertThat(screens.page(narrowing(10, "claude:a")).matchingCount()).as("the cursor of an earlier edition")
                .isEqualTo(1);
        assertThat(screens.page(narrowing(10, SessionCursor.encode(SessionListSort.RECENT, new SessionListKey(null, NOW,
                "claude:a")))).matchingCount()).as("the cursor of another order").isEqualTo(1);
        verify(grants, never()).countSessions(SessionListFilter.ALL);

        // Truncated page 1 -> calls countSessions and answers the cursor of the next page
        SessionListKey next = new SessionListKey("a", null, "claude:a");
        when(grants.sessionPage(SessionListFilter.ALL, SessionListSort.ALIAS, null, 1)).thenReturn(new SessionPage(List.of(l1), next));
        when(grants.countSessions(SessionListFilter.ALL)).thenReturn(3);
        GrantScreens.Access truncated = screens.page(narrowing(1, null));
        assertThat(truncated.matchingCount()).isEqualTo(3);
        assertThat(SessionCursor.decode(truncated.nextCursor(), SessionListSort.ALIAS)).contains(next);

        // Page 2 (a cursor of this order, nextCursor == null) -> calls countSessions
        when(grants.sessionPage(SessionListFilter.ALL, SessionListSort.ALIAS, next, 10)).thenReturn(new SessionPage(List.of(l1), null));
        assertThat(screens.page(narrowing(10, truncated.nextCursor())).matchingCount()).isEqualTo(3);
        verify(grants, org.mockito.Mockito.times(2)).countSessions(SessionListFilter.ALL);
    }

    private static GrantScreens.Narrowing narrowing(int limit, @Nullable String cursor) {
        return new GrantScreens.Narrowing(null, null, null, null, null, null, limit, cursor, null);
    }

    @Test
    @DisplayName("MilestoneService covers CRUD, bulk lifecycle guards, paging, pin conflicts, item links, and authorized changes")
    void milestoneServiceBranches() {
        ProjectPinner projectPinner = mock(ProjectPinner.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        SaveService saves = mock(SaveService.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        org.veridger.database.repository.TestRunRepository testRuns = mock(
                org.veridger.database.repository.TestRunRepository.class);
        MilestoneService service = new MilestoneService(projectPinner, milestones, lookup, saves, audit,
                mock(ConsoleMilestoneHistory.class), testRuns, mock(ReopenedMilestones.class));

        MilestoneRepository.Stored m1 = new MilestoneRepository.Stored("mid-1", "1.0.0", "First", MilestoneStatus.ACTIVE, 1L);

        // Read queries: list, readiness, items (truncated, non-truncated, missing)
        when(milestones.list(List.of("p1"), false))
                .thenReturn(List.of(new MilestoneRepository.Entry("p1", "mid-1", "1.0.0", "First", MilestoneStatus.ACTIVE, 1L)));
        when(milestones.readiness("p1", false)).thenReturn(List.of(new MilestoneRepository.Readiness(
                "mid-1", "1.0.0", "First", MilestoneStatus.ACTIVE, 1, 2, 0, 0, 0, 0, 1, 0, 0, 0, 1L)));
        assertThat(service.list("p1")).singleElement().satisfies(v -> assertThat(v.name()).isEqualTo("1.0.0"));
        assertThat(service.readiness("p1", false)).hasSize(1);

        when(milestones.findById("p1", "mid-1")).thenReturn(Optional.of(m1));
        when(milestones.findById("p1", "missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.items("p1", "missing", HistoryEntity.ISSUE, null, 10))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        MilestoneRepository.Item itemA = new MilestoneRepository.Item("PRJ-I-0001", "a", "OPEN");
        MilestoneRepository.Item itemB = new MilestoneRepository.Item("PRJ-I-0002", "b", "OPEN");
        when(milestones.items("p1", "mid-1", HistoryEntity.ISSUE, null, 2)).thenReturn(List.of(itemA, itemB));
        MilestoneItems page1 = service.items("p1", "mid-1", HistoryEntity.ISSUE, null, 1);
        assertThat(page1.items()).containsExactly(new MilestoneService.Item("PRJ-I-0001", "a", "OPEN"));
        assertThat(page1.next()).isEqualTo("PRJ-I-0001");

        when(milestones.items("p1", "mid-1", HistoryEntity.ISSUE, "PRJ-I-0001", 2)).thenReturn(List.of(itemB));
        MilestoneItems page2 = service.items("p1", "mid-1", HistoryEntity.ISSUE, "PRJ-I-0001", 1);
        assertThat(page2.next()).isNull();

        // projectPinner failures propagate NOT_FOUND and CONCURRENT_MODIFICATION
        doThrow(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p1")))
                .doThrow(new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", "p1")))
                .doNothing()
                .when(projectPinner).pin(PROJECT);
        assertThatThrownBy(() -> service.add("p1", "1.0.0", null))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> service.add("p1", "1.0.0", null))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // add, update (same name vs rename conflict vs rename ok)
        when(milestones.find("p1", "1.0.0")).thenReturn(Optional.empty());
        service.add("p1", "1.0.0", "First");
        verify(milestones).insert(eq("p1"), anyString(), eq("1.0.0"), eq("First"));

        when(milestones.find("p1", "1.0.0")).thenReturn(Optional.of(m1));
        assertThatThrownBy(() -> service.add("p1", "1.0.0", null))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        when(milestones.findById("p1", "mid-1")).thenReturn(Optional.of(m1));
        service.update("p1", "mid-1", "1.0.0", "Updated");
        verify(milestones).update("p1", "mid-1", "1.0.0", "Updated");
        // no change is no write and no history row
        service.update("p1", "mid-1", "1.0.0", "First");
        verify(milestones, never()).update("p1", "mid-1", "1.0.0", "First");

        when(milestones.find("p1", "2.0.0"))
                .thenReturn(Optional.of(new MilestoneRepository.Stored("mid-2", "2.0.0", null, MilestoneStatus.ACTIVE, 1L)));
        assertThatThrownBy(() -> service.update("p1", "mid-1", "2.0.0", null))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        when(milestones.find("p1", "1.1.0")).thenReturn(Optional.empty());
        service.update("p1", "mid-1", "1.1.0", "Renamed");
        verify(milestones).update("p1", "mid-1", "1.1.0", "Renamed");

        // Lifecycle transitions: changeStatus & changeStatuses validation, readiness guard, and bulk audit
        assertThatThrownBy(() -> service.changeStatuses("p1", null, MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.changeStatuses("p1", List.of(), MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        List<String> overCap = java.util.stream.IntStream.rangeClosed(1, MilestoneService.MAX_BULK_STATUS + 1)
                .mapToObj(i -> "mid-" + i).toList();
        assertThatThrownBy(() -> service.changeStatuses("p1", overCap, MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.changeStatus("p1", null, MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.changeStatus("p1", "x".repeat(201), MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.changeStatus("p1", "bad\u0007id", MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.changeStatus("p1", "   ", MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));

        // Blocked readiness rejects when force=false; summarizes when > 5 blocked
        List<String> sixIds = List.of("b-1", "b-2", "b-3", "b-4", "b-5", "b-6");
        for (String id : sixIds) {
            when(milestones.findById("p1", id))
                    .thenReturn(Optional.of(new MilestoneRepository.Stored(id, "M-" + id, null, MilestoneStatus.ACTIVE, 1L)));
        }
        when(milestones.readiness("p1", true)).thenReturn(List.of());
        assertThatThrownBy(() -> service.changeStatuses("p1", sixIds, MilestoneStatus.CLOSED, false, OWNER))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_READY);
                    assertThat(e.args().get(2)).contains("+1 more");
                });

        // Ready milestone transitions without force and records batched owner audit
        when(milestones.readiness("p1", true)).thenReturn(List.of(new MilestoneRepository.Readiness(
                "mid-1", "1.0.0", "First", MilestoneStatus.ACTIVE, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1L)));
        when(milestones.updateStatus("p1", "mid-1", MilestoneStatus.CLOSED)).thenReturn(true);
        assertThat(service.changeStatus("p1", "mid-1", MilestoneStatus.CLOSED, false, OWNER)).isTrue();
        verify(audit).recordAll(OWNER, OwnerAction.MILESTONE_CLOSED, "p1", List.of("1.0.0"));

        // Conditional update returning false writes no audit row
        when(milestones.updateStatus("p1", "mid-1", MilestoneStatus.ARCHIVED)).thenReturn(false);
        assertThat(service.changeStatus("p1", "mid-1", MilestoneStatus.ARCHIVED, false, OWNER)).isFalse();
        verify(audit, never()).recordAll(OWNER, OwnerAction.MILESTONE_ARCHIVED, "p1", List.of("1.0.0"));

        // Already ACTIVE -> no-op without calling updateStatus or audit
        assertThat(service.changeStatus("p1", "mid-1", MilestoneStatus.ACTIVE, false, OWNER)).isFalse();
        verify(audit, never()).recordAll(OWNER, OwnerAction.MILESTONE_RESTORED, "p1", List.of("1.0.0"));

        // OwnerAuditWriter.recordAll boundary behavior (null/empty skip, null detail, >1000 char truncation)
        var auditRepo = mock(org.veridger.database.repository.OwnerAuditRepository.class);
        var auditIds = mock(IdAllocator.class);
        OwnerAuditWriter writer = new OwnerAuditWriter(auditRepo, auditIds, CLOCK);
        writer.recordAll(OWNER, OwnerAction.MILESTONE_CLOSED, "p1", null);
        writer.recordAll(OWNER, OwnerAction.MILESTONE_CLOSED, "p1", List.of());
        verify(auditIds, never()).reserveRange(any(), org.mockito.ArgumentMatchers.anyInt());
        when(auditIds.reserveRange(Counter.OWNER_AUDIT, 2)).thenReturn(100L);
        String longName = "m".repeat(1050);
        writer.recordAll(OWNER, OwnerAction.MILESTONE_CLOSED, "p1", java.util.Arrays.asList(null, longName));
        verify(auditRepo).insert(new org.veridger.domain.model.OwnerAuditEntry(
                100L, NOW, OWNER.value(), OwnerAction.MILESTONE_CLOSED, "p1", null));
        verify(auditRepo).insert(new org.veridger.domain.model.OwnerAuditEntry(
                101L, NOW, OWNER.value(), OwnerAction.MILESTONE_CLOSED, "p1", "m".repeat(1000)));

        // MilestoneScreens.changeStatus recovery tab normalization (null, blank, ALL, CLOSED, invalid) & no-op result
        ChoiceLists choiceLists = mock(ChoiceLists.class);
        when(choiceLists.project("p1")).thenReturn(new ChoiceLists.ProjectChoice(List.of(), "p1"));
        MilestoneScreens msScreens = new MilestoneScreens(choiceLists, service,
                mock(ProjectAttributeService.class),
                mock(org.veridger.application.tests.TestStandings.class),
                mock(org.veridger.application.workrule.WorkRuleReadService.class));
        java.util.List<@Nullable String> recoveredTabs = new java.util.ArrayList<>();
        FailurePage<PageModel> captureTab = supplier -> recoveredTabs.add((String) supplier.get().attributes().get("statusTab"));
        assertThat(msScreens.changeStatus("p1", "mid-1", "ACTIVE", false, null, OWNER, captureTab).unchangedCount())
                .isEqualTo(1);
        msScreens.changeStatus("p1", "mid-1", "ACTIVE", false, "   ", OWNER, captureTab);
        msScreens.changeStatus("p1", "mid-1", "ACTIVE", false, "all", OWNER, captureTab);
        msScreens.changeStatus("p1", "mid-1", "ACTIVE", false, "closed", OWNER, captureTab);
        msScreens.changeStatus("p1", "mid-1", "ACTIVE", false, "NOT_A_TAB", OWNER, captureTab);
        assertThat(recoveredTabs).containsExactly("ACTIVE", "ACTIVE", "ALL", "CLOSED", "ACTIVE");

        // changeItemLink validation, missing target, attach and detach
        assertThatThrownBy(() -> service.changeItemLink("p1", "mid-1", HistoryEntity.ISSUE, "  ", true))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));
        when(lookup.findAny(Set.of("PRJ-I-0001"))).thenReturn(List.of(new EntityLookupRepository.TypedFound(
                HistoryEntity.ISSUE, new EntityLookupRepository.Found("PRJ-I-0001", "other-proj", "OPEN", 1L, null))));
        assertThatThrownBy(() -> service.changeItemLink("p1", "mid-1", HistoryEntity.ISSUE, "PRJ-I-0001", true))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        when(lookup.findAny(Set.of("PRJ-I-0001"))).thenReturn(List.of(new EntityLookupRepository.TypedFound(
                HistoryEntity.ISSUE, new EntityLookupRepository.Found("PRJ-I-0001", "p1", "OPEN", 1L, null))));
        service.changeItemLink("p1", "mid-1", HistoryEntity.ISSUE, "PRJ-I-0001", true);
        service.changeItemLink("p1", "mid-1", HistoryEntity.ISSUE, "PRJ-I-0001", false);
        verify(milestones).linkItem("p1", HistoryEntity.ISSUE, "PRJ-I-0001", "mid-1");
        verify(milestones).unlinkItem("p1", HistoryEntity.ISSUE, "PRJ-I-0001", "mid-1");

        // createItem delegates with ItemForm fields
        service.createItem(OWNER, "p1", "mid-1", HistoryEntity.ISSUE, new ItemForm("op-1", null, "Title", "ARC", "P2",
                "sym", "cause", null, null, null, null, null, null, null, "reason long enough"));
        verify(saves).createForMilestone(eq(OWNER), any(), eq("1.0.0"));

        // changeItemMilestone: missing item, attach, detach
        when(lookup.findAny(Set.of("PRJ-I-9999"))).thenReturn(List.of());
        assertThatThrownBy(() -> service.changeItemMilestone(HistoryEntity.ISSUE, "PRJ-I-9999", "1.0.0", true))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        service.changeItemMilestone(HistoryEntity.ISSUE, "PRJ-I-0001", "1.0.0", true);
        service.changeItemMilestone(HistoryEntity.ISSUE, "PRJ-I-0001", "1.0.0", false);
        verify(milestones, org.mockito.Mockito.times(2)).linkItem("p1", HistoryEntity.ISSUE, "PRJ-I-0001", "mid-1");
        verify(milestones, org.mockito.Mockito.times(2)).unlinkItem("p1", HistoryEntity.ISSUE, "PRJ-I-0001", "mid-1");

        // applyAuthorizedChange: create with a milestone id rejected; edit with no change skips update; edit rename preserves description
        ItemRef ref = new ItemRef(HistoryEntity.ISSUE, "PRJ-I-0001");
        when(lookup.findAny(List.of())).thenReturn(List.of());
        when(lookup.findAny(List.of("PRJ-I-0001"))).thenReturn(List.of(new EntityLookupRepository.TypedFound(
                HistoryEntity.ISSUE, new EntityLookupRepository.Found("PRJ-I-0001", "p1", "OPEN", 1L, null))));
        assertThatThrownBy(() -> service.applyAuthorizedChange(
                new Change("p1", "mid-1", "3.0.0", true, null, null, Set.of(), Set.of())))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED));

        when(milestones.linkItem("p1", HistoryEntity.ISSUE, "PRJ-I-0001", "mid-1")).thenReturn(true);
        Outcome unchangedEdit = service.applyAuthorizedChange(
                new Change("p1", null, "1.0.0", false, null, null, Set.of(ref), Set.of()));
        assertThat(unchangedEdit.linked()).containsExactly(ref);
        verify(milestones, never()).update("p1", "mid-1", "1.0.0", "First");

        when(milestones.find("p1", "1.2.0")).thenReturn(Optional.empty());
        Outcome renamedEdit = service.applyAuthorizedChange(
                new Change("p1", "mid-1", "1.2.0", false, null, null, Set.of(), Set.of()));
        assertThat(renamedEdit.name()).isEqualTo("1.2.0");
        verify(milestones).update("p1", "mid-1", "1.2.0", "First");

        // validateSelection rejects unknown item
        when(lookup.findAny(List.of("PRJ-I-9999"))).thenReturn(List.of());
        assertThatThrownBy(() -> service.applyAuthorizedChange(
                new Change("p1", null, "1.0.0", false, null, null, Set.of(new ItemRef(HistoryEntity.ISSUE, "PRJ-I-9999")),
                        Set.of())))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    @Test
    @DisplayName("AWM-12: the length of a milestone identifier is counted in characters as the database counts them: 200 four-byte characters (400 UTF-16 units) reach the lookup, 201 are refused as too long")
    void awm12_milestoneIdLengthCountsCharacters() {
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        MilestoneService service = new MilestoneService(mock(ProjectPinner.class), milestones,
                mock(EntityLookupRepository.class), mock(SaveService.class), mock(OwnerAuditWriter.class),
                mock(ConsoleMilestoneHistory.class), mock(org.veridger.database.repository.TestRunRepository.class),
                mock(ReopenedMilestones.class));
        String grinning = Character.toString(0x1F600);
        String widest = grinning.repeat(200);
        when(milestones.findById("p1", widest)).thenReturn(Optional.empty());

        assertThat(widest).hasSize(400);
        assertThatThrownBy(() -> service.changeStatuses("p1", List.of(widest), MilestoneStatus.CLOSED, true, OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> service.changeStatuses("p1", List.of(widest + grinning), MilestoneStatus.CLOSED,
                true, OWNER)).isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        verify(milestones).findById("p1", widest);
    }

    @Test
    @DisplayName("ProjectService and Project model cover duplicate add races, active toggles, no-op edits, concurrent conflicts, and listing")
    void projectServiceAndProjectModelBranches() {
        // Project 9-arg constructor defaults active=1; out-of-range active values are rejected
        Project defaultActive = new Project(PROJECT, ProjectCode.of("PRJ"), "Title", "Display",
                0L, 0L, 0L, 1L, AuthorId.OWNER);
        assertThat(defaultActive.active()).isEqualTo(1);
        assertThat(defaultActive.isActive()).isTrue();

        Project inactiveProject = new Project(PROJECT, ProjectCode.of("PRJ"), "Title", "Display",
                0L, 0L, 0L, 0, 2L, AuthorId.OWNER);
        assertThat(inactiveProject.isActive()).isFalse();

        for (int badActive : new int[] {-1, 2}) {
            assertThatThrownBy(() -> new Project(PROJECT, ProjectCode.of("PRJ"), "Title", "Display",
                    0L, 0L, 0L, badActive, 1L, AuthorId.OWNER))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                        assertThat(e.issues().getFirst().path()).isEqualTo("active");
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
                    });
        }

        ProjectRepository projects = mock(ProjectRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
        ProjectAttributeService attributeService = mock(ProjectAttributeService.class);
        when(attributeService.plan(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ProjectAttributeService.ValuesPlan("p1", java.util.Map.of(), java.util.List.of()));
        org.veridger.database.repository.DefaultProjectRepository defaultProject =
                mock(org.veridger.database.repository.DefaultProjectRepository.class);
        ProjectService service = new ProjectService(projects,
                mock(org.veridger.application.gate.ProjectPinner.class), audit,
                mock(org.veridger.database.repository.VerificationRepository.class), attributeService,
                mock(org.veridger.application.workrule.WorkRuleEnforcementPolicy.class),
                mock(org.veridger.application.workrule.WorkRuleSetService.class), defaultProject);

        // add translates DuplicateKeyException from concurrent insert into ConflictCode.DUPLICATE_KEY
        when(projects.existsById(PROJECT)).thenReturn(false);
        when(projects.findByCode(ProjectCode.of("PRJ"))).thenReturn(Optional.empty());
        doThrow(new DuplicateKeyException("race")).when(projects).insert(any(Project.class));
        assertThatThrownBy(() -> service.add(new ProjectCommand("p1", "PRJ", "Title", "Display"), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // setActive: missing project -> NOT_FOUND; unchanged state -> no-op; failed update -> CONCURRENT_MODIFICATION; success -> audited
        when(projects.findById(PROJECT)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setActive(new ActiveCommand("p1", false, 1L), OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        when(projects.findById(PROJECT)).thenReturn(Optional.of(defaultActive));
        service.setActive(new ActiveCommand("p1", true, 1L), OWNER);
        verify(projects, never()).setActive(eq(PROJECT), eq(1), eq(1L));

        when(projects.setActive(PROJECT, 0, 1L)).thenReturn(false);
        assertThatThrownBy(() -> service.setActive(new ActiveCommand("p1", false, 1L), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        when(projects.setActive(PROJECT, 0, 1L)).thenReturn(true);
        service.setActive(new ActiveCommand("p1", false, 1L), OWNER);
        verify(audit).record(OWNER, OwnerAction.PROJECT_EDITED, "p1", "active=false");
        // a project that is turned off stops being the default project
        verify(defaultProject).clearIfMatches("p1");

        when(projects.findById(PROJECT)).thenReturn(Optional.of(inactiveProject));
        service.setActive(new ActiveCommand("p1", false, 2L), OWNER);
        when(projects.setActive(PROJECT, 1, 2L)).thenReturn(true);
        service.setActive(new ActiveCommand("p1", true, 2L), OWNER);
        verify(audit).record(OWNER, OwnerAction.PROJECT_EDITED, "p1", "active=true");

        // edit & rename: identical fields -> no-op; null active keeps current; active-only change updates; failed edit -> CONCURRENT_MODIFICATION
        when(projects.findById(PROJECT)).thenReturn(Optional.of(defaultActive));
        service.edit(new EditCommand("p1", "Display", "Title", 1L), OWNER);
        verify(projects, never()).edit(eq(PROJECT), eq("Display"), eq("Title"), eq(1), eq(1L));

        when(projects.edit(PROJECT, "Display", "Title", 0, 1L)).thenReturn(false);
        assertThatThrownBy(() -> service.edit(new EditCommand("p1", "Display", "Title", false, 1L), OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        when(projects.edit(PROJECT, "Display", "Title", 0, 1L)).thenReturn(true);
        service.edit(new EditCommand("p1", "Display", "Title", false, 1L), OWNER);
        verify(audit).record(OWNER, OwnerAction.PROJECT_EDITED, "p1", "name=Display, description=Title, active=false");

        when(projects.edit(PROJECT, "Renamed", "Title", 1, 1L)).thenReturn(true);
        service.rename(new RenameCommand("p1", "Renamed", 1L), OWNER);
        verify(audit).record(OWNER, OwnerAction.PROJECT_RENAMED, "p1", "Renamed");

        // list returns repository projects ordered by code
        when(projects.findAllByOrderByCode()).thenReturn(List.of(defaultActive));
        assertThat(service.list()).containsExactly(defaultActive);
    }
}
