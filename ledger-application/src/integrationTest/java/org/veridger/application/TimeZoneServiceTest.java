// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.history.Snapshot;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.apptest.LedgerTestRunners;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.testing.TestOwners;

/** SVC-TZ-02 to SVC-TZ-05: UTC instant handling across time zones. */
@VeridgerKind("INT")
@LedgerServiceTest
class TimeZoneServiceTest {

    private static final Instant NOON = Instant.parse("2026-11-05T10:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8748")
    @ResourceLock(Resources.TIME_ZONE)
    @Test
    @DisplayName("SVC-TZ-02: with JVM and DB session in Asia/Seoul stored and returned instants are UTC")
    void tz02_otherZones() {
        TimeZone saved = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        try {
            LedgerTestRunners.inZone("Asia/Seoul", seoul -> {
                Scenario s = new Scenario(seoul);
                SaveResult i = s.newIssue("i");
                s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                        s.withEvidence(Scenario.AUTHOR, RecordDeliverableCommand.of(Scenario.uuid(), "issue", i.id(), "code_change", Scenario.ref('a'),
                                Scenario.REASON, "repo/e2e", "Deliverable summary", "chk", "passed",
                                "2026-11-05T19:00:00+09:00", null)));
                assertThat(s.issue(i.id()).createdAt()).isEqualTo(NOON);
                assertThat(s.bean(DeliverableRepository.class)
                        .findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(DeliverableTarget.ISSUE,
                                i.id(), CodeValue.of("code_change"), Scenario.ref('a'),
                                org.veridger.domain.model.Deliverable.locationKeyOf("repo/e2e"))
                        .orElseThrow().checkedAt()).isEqualTo(NOON);
                LocalDateTime wall = seoul.jdbc().sql("SELECT created_at FROM issue WHERE id = ?").param(i.id())
                        .query((rs, _) -> rs.getObject(1, LocalDateTime.class)).single();
                assertThat(wall).isEqualTo(LocalDateTime.of(2026, 11, 5, 10, 0, 0));
            });
        } finally {
            TimeZone.setDefault(saved);
        }
    }

    static Stream<String> clockReadings() {
        return Stream.of("2026-11-05T14:59:59Z", "2026-11-05T15:00:00Z", "2026-11-05T23:59:59Z",
                "2026-11-06T00:00:00Z");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8749")
    @ParameterizedTest
    @MethodSource("clockReadings")
    @DisplayName("SVC-TZ-03: rows are stamped with UTC clock")
    void tz03_stamping(String reading, Scenario s) {
        Instant now = Instant.parse(reading);
        s.ctx().clock().set(now);
        SaveResult i = s.newIssue("i");
        assertThat(s.issue(i.id()).createdAt()).isEqualTo(now);
        assertThat(s.issue(i.id()).updatedAt()).isEqualTo(now);
        assertThat(s.historyRow(i.historyId()).at()).isEqualTo(now);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8750")
    @ParameterizedTest
    @MethodSource("clockReadings")
    @DisplayName("SVC-TZ-03: grant expiry at exact clock reading")
    void tz03_grantExpiry(String reading, Scenario s) {
        String actor = s.actorWithoutGrants();
        s.ctx().clock().set(Instant.parse(reading).minusSeconds(1));
        s.bean(GrantService.class).grant(new GrantCommand(actor, s.projectId(), List.of("issue_create"), reading, null),
                TestOwners.OWNER);
        assertThat(Expect.outcome(() -> s.bean(SaveService.class).save(actor, s.create("issue", null,
                s.issueFields("before"))))).isEmpty();
        s.ctx().clock().set(Instant.parse(reading));
        assertThat(Expect.outcome(() -> s.bean(SaveService.class).save(actor, s.create("issue", null,
                s.issueFields("at"))))).contains(TrustCode.SESSION_NOT_GRANTED);
    }

    record TimedField(String name, String path, BiFunction<Scenario, String, @Nullable Instant> write) {
        @Override
        public String toString() {
            return name;
        }
    }

    static List<TimedField> timedFields() {
        return List.of(
                new TimedField("observed_at", "observed_at", (s, text) -> {
                    SaveResult i = s.newIssue("i");
                    s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, RecordCaseCommand.of(Scenario.uuid(),
                            i.id(), "seen", Scenario.REASON, null, null, text));
                    return s.bean(IssueCaseRepository.class).findByIssueIdOrderById(IssueId.of(i.id())).getFirst()
                            .observedAt();
                }),
                new TimedField("checked_at", "checked_at", (s, text) -> {
                    SaveResult i = s.newIssue("i");
                    s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                            s.withEvidence(Scenario.AUTHOR, RecordDeliverableCommand.of(Scenario.uuid(), "issue", i.id(), "code_change",
                                    Scenario.ref('a'), Scenario.REASON, "repo/e2e", "Deliverable summary", "chk",
                                    "passed", text, null)));
                    return s.bean(DeliverableRepository.class)
                            .findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(
                                    DeliverableTarget.ISSUE, i.id(), CodeValue.of("code_change"), Scenario.ref('a'),
                                    org.veridger.domain.model.Deliverable.locationKeyOf("repo/e2e"))
                            .orElseThrow().checkedAt();
                }),
                new TimedField("grant expires_at", "expires_at", (s, text) -> {
                    String actor = s.actorWithoutGrants();
                    s.bean(GrantService.class).grant(new GrantCommand(actor, s.projectId(), List.of("issue_create"), text,
                            null), TestOwners.OWNER);
                    return s.bean(GrantStateRepository.class).findLive(AuthorId.of(actor), NOON.minusSeconds(60))
                            .getFirst().expiresAt();
                }));
    }

    static Stream<TimedField> everyTimedField() {
        return timedFields().stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8751")
    @ParameterizedTest
    @MethodSource("everyTimedField")
    @DisplayName("SVC-TZ-04: Z and offset normalize to identical Instant")
    void tz04_sameInstant(TimedField field, Scenario s) {
        s.ctx().clock().set(NOON.minusSeconds(3600));
        Instant utc = field.write().apply(s, "2026-11-05T10:00:00Z");
        Instant offset = field.write().apply(s, "2026-11-05T19:00:00+09:00");
        assertThat(utc).isEqualTo(NOON);
        assertThat(offset).isEqualTo(NOON);
    }

    static Stream<Arguments> refusedTimes() {
        return timedFields().stream().flatMap(f -> Stream.of("2026-11-05T10:00:00", "2026-11-05")
                .map(text -> Arguments.of(f, text)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8752")
    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("refusedTimes")
    @DisplayName("SVC-TZ-04: time without zone and bare date are refused")
    void tz04_refused(TimedField field, String text, Scenario s) {
        s.ctx().clock().set(NOON.minusSeconds(3600));
        Expect.refused(() -> field.write().apply(s, text), field.path(), ValidationReason.MUST_BE_ISO_8601_INSTANT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8753")
    @Test
    @DisplayName("SVC-TZ-05: instants inside before_data end in Z")
    void tz05_beforeDataInstants(Scenario s) {
        SaveResult i = s.newIssue("i");
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", i.id(), 1,
                Map.of("title", "x")));
        String json = Objects.requireNonNull(s.historyRow(edited.historyId()).beforeData()).text();
        assertThat(json).contains("\"created_at\":\"2026-11-05T10:00:00Z\"")
                .contains("\"updated_at\":\"2026-11-05T10:00:00Z\"");
        assertThat(s.before(edited.historyId(), Snapshot.IssueRow.class).createdAt()).isEqualTo(NOON);
    }
}
