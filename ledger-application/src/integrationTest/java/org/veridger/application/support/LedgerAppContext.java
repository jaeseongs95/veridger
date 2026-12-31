// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.function.Supplier;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.testing.database.RecordingDataSource;
import org.veridger.testplatform.database.TestSql;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The view a test has of a Spring test context: the services and repositories as beans, the test clock, the SQL
 * recording of the data source, and a transaction of its own to run work in. The context itself comes from
 * Spring Boot's test support ({@link LedgerServiceTest}, or the runners of {@link org.veridger.apptest.LedgerTestRunners}); this
 * class assembles nothing. Every test works in its own project (see {@link Scenario}), so tests that share a
 * context do not collide.
 */
@RequiredArgsConstructor
public final class LedgerAppContext {

    private final ApplicationContext context;

    /** The data source of the context, which records every SQL text that passes through it. */
    public RecordingDataSource spy() {
        return (RecordingDataSource) context.getBean(DataSource.class);
    }

    public TestClock clock() {
        return context.getBean(TestClock.class);
    }

    /** The host key pair of the test PC and the signing of attestations (the hook of the service tests). */
    public TestKeyRing keys() {
        return context.getBean(TestKeyRing.class);
    }

    /** The statements of the test itself (see {@link TestSql}). */
    public JdbcClient jdbc() {
        return context.getBean(TestSql.class).client();
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    /** Runs the work in a transaction of its own that the services join. */
    public <T> T tx(Supplier<T> work) {
        return bean(TransactionTemplate.class).execute(_ -> work.get());
    }

    /**
     * The state that every test starts in: the clock at its start, and the host key that signs the plain authors registered. The
     * key is registered here, outside any service call: registered on the first call instead, the first of several concurrent calls
     * would ask for a second connection (the transaction of its own) while it held the connection of its call, and the others would
     * wait for it holding theirs, so a small pool ran dry.
     */
    void ready() {
        clock().set(TestClock.START);
        bean(SigningAttestationVerifier.class).enroll();
    }

    /** The same for work without a result: a write through a repository, which opens no transaction itself. */
    public void txVoid(Runnable work) {
        bean(TransactionTemplate.class).executeWithoutResult(_ -> work.run());
    }

    /** Builds a fixture the first time it is asked for and returns the same one afterward (for a whole test class). */
    public <T> T once(String key, Class<T> type, Supplier<T> build) {
        return bean(LedgerTestFixtures.class).once(key, type, build);
    }

    /** A number no other scenario of this context has used. */
    int nextProjectNumber() {
        return bean(LedgerTestFixtures.class).nextProjectNumber();
    }
}
