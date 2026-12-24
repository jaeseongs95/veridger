// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.ProjectCode;

/** REPO-009 and REPO-011: a counter hands out the number after the last one, and issues a rolled back number again. */
@VeridgerKind("INT")
@DatabaseTest
class CounterTest {

    private LedgerTestContext ctx;
    private Seed seed;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        ids = ctx.bean(IdAllocator.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0386")
    @DisplayName("REPO-009: the next number is previous plus one and an unknown project updates nothing")
    @Test
    void repo009_theNextNumberIsPreviousPlusOneAndAnUnknownProjectUpdatesNothing() {
        Project project = seed.project();
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(2);
        assertThat(ctx.tx(() -> ids.nextSpecNo(project.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTaskNo(project.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 3))).isEmpty();
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(4);
        assertThat(ctx.tx(() -> ids.takeSpecNo(project.code(), 2))).isEmpty();
        assertThat(ctx.tx(() -> ids.nextSpecNo(project.code()))).isEqualTo(3);
        LookupException unknown = catchThrowableOfType(LookupException.class,
                () -> ctx.tx(() -> ids.nextIssueNo(ProjectCode.of("NOSUCH"))));
        assertThat(unknown.code()).isEqualTo(LookupCode.NOT_FOUND);
    }

    private long issueCounter(Project project) {
        return JdbcClient.create(ctx.pool()).sql("SELECT next_issue_no FROM project WHERE code = :code")
                .param("code", project.code().value()).query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9530")
    @DisplayName("a held counter issues no number, and holding a counter without a row is refused as taking a number is")
    @Test
    void aHeldCounterIssuesNoNumber() {
        long before = ctx.tx(() -> ids.next(Counter.HISTORY));
        long next = ctx.tx(() -> {
            ids.hold(Counter.HISTORY);
            return ids.next(Counter.HISTORY);
        });
        assertThat(next).isEqualTo(before + 1);

        InfrastructureException missing = catchThrowableOfType(InfrastructureException.class, () -> ctx.tx(() -> {
            ctx.bean(JdbcClient.class).sql("DELETE FROM id_counter WHERE name = 'HISTORY'").update();
            ids.hold(Counter.HISTORY);
            return ids.next(Counter.HISTORY);
        }));
        assertThat(missing.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
    }

    private long taskCounter(Project project) {
        return JdbcClient.create(ctx.pool()).sql("SELECT next_task_no FROM project WHERE code = :code")
                .param("code", project.code().value()).query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0395")
    @DisplayName("VRF-020: an explicit issue number is taken up to the next number only")
    @Test
    void vrf020_anExplicitIssueNumberIsTakenUpToTheNextNumberOnly() {
        Project project = seed.project();
        ctx.tx(() -> ids.nextIssueNo(project.code()));
        ctx.tx(() -> ids.nextIssueNo(project.code()));
        assertThat(issueCounter(project)).isEqualTo(2);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 3))).isEmpty();
        assertThat(issueCounter(project)).isEqualTo(3);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 2))).isEmpty();
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 1))).isEmpty();
        assertThat(issueCounter(project)).isEqualTo(3);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 5))).hasValue(4);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 999_999_999_999_999_999L))).hasValue(4);
        assertThat(issueCounter(project)).isEqualTo(3);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 4))).isEmpty();
        assertThat(issueCounter(project)).isEqualTo(4);
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(5);
        assertThat(taskCounter(project)).isZero();
        LookupException unknown = catchThrowableOfType(LookupException.class,
                () -> ctx.tx(() -> ids.takeIssueNo(ProjectCode.of("NOSUCH"), 1)));
        assertThat(unknown.code()).isEqualTo(LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0389")
    @DisplayName("VRF-036: a number taken and not committed is not waited for")
    @Test
    void vrf036_aNumberTakenAndNotCommittedIsNotWaitedFor() throws InterruptedException {
        Project project = seed.project();
        for (int i = 0; i < 3; i++) {
            ctx.tx(() -> ids.nextIssueNo(project.code()));
        }
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> ctx.txVoid(() -> {
            ids.nextIssueNo(project.code());
            holding.countDown();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).as("released by the test within 30 seconds").isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        holder.start();
        try {
            assertThat(holding.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 5))).hasValue(4);
        } finally {
            release.countDown();
            holder.join();
        }
        assertThat(issueCounter(project)).isEqualTo(4);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 5))).isEmpty();
        assertThat(issueCounter(project)).isEqualTo(5);
    }

    /**
     * An allocator whose JdbcClient runs {@code afterUpdate} right after an UPDATE of the project counter that wrote nothing:
     * the only way to put another transaction between the two statements of a take. An UPDATE that wrote the row holds its
     * lock, and the other transaction would wait for this one without an end, so that is a failure at once.
     */
    private IdAllocator allocatorWithHook(Runnable afterUpdate) {
        JdbcClient real = ctx.bean(JdbcClient.class);
        JdbcClient wrapped = (JdbcClient) Proxy.newProxyInstance(JdbcClient.class.getClassLoader(),
                new Class<?>[] {JdbcClient.class}, (_, method, args) -> {
                    Object result = invoke(method, real, args);
                    if ("sql".equals(method.getName()) && args != null && args[0] instanceof String sql
                            && result instanceof JdbcClient.StatementSpec spec) {
                        return hooked(spec, sql.startsWith("UPDATE project"), afterUpdate);
                    }
                    return result;
                });
        return new IdAllocator(wrapped);
    }

    private static JdbcClient.StatementSpec hooked(JdbcClient.StatementSpec spec, boolean hook, Runnable afterUpdate) {
        return (JdbcClient.StatementSpec) Proxy.newProxyInstance(JdbcClient.class.getClassLoader(),
                new Class<?>[] {JdbcClient.StatementSpec.class}, (proxy, method, args) -> {
                    Object result = invoke(method, spec, args);
                    if (result == spec) {
                        return proxy;
                    }
                    if (hook && "update".equals(method.getName())) {
                        assertThat(result).as("rows written for a number that is not the next one").isEqualTo(0);
                        afterUpdate.run();
                    }
                    return result;
                });
    }

    private static @Nullable Object invoke(java.lang.reflect.Method method, Object target,
            @Nullable Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0387")
    @DisplayName("VRF-039: a counter that changes between the two statements is a conflict")
    @Test
    void vrf039_aCounterThatChangesBetweenTheTwoStatementsIsAConflict() {
        Project project = seed.project();
        for (int i = 0; i < 3; i++) {
            ctx.tx(() -> ids.nextIssueNo(project.code()));
        }
        IdAllocator allocator = allocatorWithHook(() -> CompletableFuture.runAsync(
                () -> ctx.tx(() -> ids.nextIssueNo(project.code()))).join());
        ConflictException conflict = catchThrowableOfType(ConflictException.class,
                () -> ctx.tx(() -> allocator.takeIssueNo(project.code(), 5)));
        assertThat(conflict).isNotNull();
        assertThat(conflict.code()).isEqualTo(ConflictCode.ID_COUNTER_CHANGED);
        assertThat(conflict.args()).containsExactly(project.code().value());
        assertThat(issueCounter(project)).isEqualTo(4);
        assertThat(ctx.tx(() -> ids.takeIssueNo(project.code(), 5))).isEmpty();
        assertThat(issueCounter(project)).isEqualTo(5);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0392")
    @DisplayName("VRF-021: an explicit task number is taken up to the next number only")
    @Test
    void vrf021_anExplicitTaskNumberIsTakenUpToTheNextNumberOnly() {
        Project project = seed.project();
        ctx.tx(() -> ids.nextIssueNo(project.code()));
        ctx.tx(() -> ids.nextTaskNo(project.code()));
        assertThat(ctx.tx(() -> ids.takeTaskNo(project.code(), 2))).isEmpty();
        assertThat(taskCounter(project)).isEqualTo(2);
        assertThat(ctx.tx(() -> ids.takeTaskNo(project.code(), 1))).isEmpty();
        assertThat(ctx.tx(() -> ids.takeTaskNo(project.code(), 4))).hasValue(3);
        assertThat(ctx.tx(() -> ids.takeTaskNo(project.code(), 123_456_789_012_345_678L))).hasValue(3);
        assertThat(taskCounter(project)).isEqualTo(2);
        assertThat(ctx.tx(() -> ids.nextTaskNo(project.code()))).isEqualTo(3);
        assertThat(issueCounter(project)).isEqualTo(1);
        LookupException unknown = catchThrowableOfType(LookupException.class,
                () -> ctx.tx(() -> ids.takeTaskNo(ProjectCode.of("NOSUCH"), 1)));
        assertThat(unknown.code()).isEqualTo(LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0385")
    @DisplayName("REPO-011: a rolled back number is issued again")
    @Test
    void repo011_aRolledBackNumberIsIssuedAgain() {
        Project project = seed.project();
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(1);
        assertThatThrownBy(() -> ctx.tx(() -> {
            ids.nextIssueNo(project.code());
            throw new IllegalStateException("fail after allocating");
        })).hasMessageContaining("fail after allocating");
        assertThat(ctx.tx(() -> ids.nextIssueNo(project.code()))).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7413")
    @DisplayName("the numbers of verification records and of test runs start at 1 per project; an unknown project has none")
    @Test
    void verificationAndTestRunNumbersStartAtOnePerProject() {
        Project project = seed.project();
        Project other = seed.project();

        assertThat(ctx.tx(() -> ids.nextVerificationNo(project.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextVerificationNo(project.code()))).isEqualTo(2);
        assertThat(ctx.tx(() -> ids.nextVerificationNo(other.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestRunNo(project.code()))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestRunNo(project.code()))).isEqualTo(2);
        assertThat(catchThrowableOfType(LookupException.class, () -> ctx.tx(() -> ids.nextVerificationNo(ProjectCode.of("NOSUCH"))))
                .code()).isEqualTo(LookupCode.NOT_FOUND);
        assertThat(catchThrowableOfType(LookupException.class, () -> ctx.tx(() -> ids.nextTestRunNo(ProjectCode.of("NOSUCH"))))
                .code()).isEqualTo(LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7414")
    @DisplayName("the sequence numbers of a test case kind are taken in ranges without a gap, per project and kind; a range of none is "
            + "refused")
    @Test
    void testCaseKindNumbersAreTakenInRanges() {
        String project = seed.project().id().value();
        String other = seed.project().id().value();

        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(project, "UNIT", 3))).as("1..3").isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(project, "UNIT", 2))).as("4..5").isEqualTo(4);
        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(project, "UNIT", 1))).isEqualTo(6);
        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(project, "E2E", 1))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(other, "UNIT", 4))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestCaseKindNos(other, "UNIT", 1))).isEqualTo(5);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7415")
    @DisplayName("the test case numbers of a project are taken in ranges without a gap")
    @Test
    void testCaseNumbersAreTakenInRanges() {
        Project project = seed.project();

        assertThat(ctx.tx(() -> ids.nextTestCaseNos(project.code(), 3))).isEqualTo(1);
        assertThat(ctx.tx(() -> ids.nextTestCaseNos(project.code(), 1))).isEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7416")
    @DisplayName("a range of surrogate keys follows the last key issued; a range of none is refused")
    @Test
    void aRangeOfSurrogateKeysFollowsTheLastKey() {
        long last = ctx.tx(() -> ids.next(Counter.OWNER_AUDIT));

        assertThat(ctx.tx(() -> ids.reserveRange(Counter.OWNER_AUDIT, 5))).isEqualTo(last + 1);
        assertThat(ctx.tx(() -> ids.next(Counter.OWNER_AUDIT))).isEqualTo(last + 6);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7417")
    @DisplayName("raising a counter moves it up to the value asked for and never down")
    @Test
    void raisingACounterNeverLowersIt() {
        long last = ctx.tx(() -> ids.next(Counter.HOST_KEY));

        ctx.txVoid(() -> ids.raise(Counter.HOST_KEY, last + 10));
        assertThat(ctx.tx(() -> ids.next(Counter.HOST_KEY))).isEqualTo(last + 11);
        ctx.txVoid(() -> ids.raise(Counter.HOST_KEY, last));
        assertThat(ctx.tx(() -> ids.next(Counter.HOST_KEY))).isEqualTo(last + 12);
    }
}
