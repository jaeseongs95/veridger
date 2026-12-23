// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.value.ActorId;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.TestDatabases;

/**
 * A migrated database of its own with the repositories of the ledger in a Spring context. The database is a copy of the template
 * of the test platform, which the real {@code db/V*.sql} files built in the schema the product setting {@code ledger.schema.name}
 * names. {@link LedgerDatabaseExtension} shares one per test JVM and resets its clock and its statement recorder before every test
 * (tests use their own project codes and ids, so they do not collide); the factories build separate ones, whose database is dropped
 * when the context is closed. The schema of the caller of {@link #onMigrated} stays the caller's.
 */
public final class LedgerTestContext implements AutoCloseable {

    /** The injected UTC clock starts here, again before every test of the shared context. */
    public static final Instant START = Instant.parse("2026-11-05T10:00:00Z");

    /** The schema of the tables in a database that a context migrates itself. */
    private static final String SCHEMA = TestDatabases.SCHEMA;

    private final DataSource pool;
    private final String schema;
    private final @Nullable HikariDataSource owned;
    /** The database this context made and drops at its end; null for a database of the caller. */
    private final @Nullable ClonedDatabase database;
    private final RecordingDataSource spy;
    private final TestClock clock = new TestClock(START);
    private final ConfigurableApplicationContext context;
    private final TransactionTemplate transactions;

    private LedgerTestContext(DataSource pool, @Nullable HikariDataSource owned, @Nullable ClonedDatabase database,
            String schema, boolean migrate) {
        this.database = database;
        this.pool = pool;
        this.schema = schema;
        this.owned = owned;
        this.spy = new RecordingDataSource(pool);
        if (migrate) {
            TestSchemaServices.migrator(spy, new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema), clock).migrate();
        }
        this.context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN", "spring.jmx.enabled=false",
                        "ledger.schema.name=" + schema)
                .initializers(ctx -> {
                    ctx.getBeanFactory().registerSingleton("dataSource", spy);
                    ctx.getBeanFactory().registerSingleton("clock", clock);
                })
                .run();
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(spy));
    }

    /** A context on a database of its own whose sessions run in UTC. */
    public static LedgerTestContext create() {
        return create("UTC");
    }

    /**
     * A context on a database of its own whose sessions run in {@code zone}. In UTC the database is a copy of the template; in another
     * zone it is an empty database that the migrator of the product fills through a pool of its own in that zone, with the clock of
     * the context: so the migration history, too, is written by a session of that zone.
     */
    public static LedgerTestContext create(String zone) {
        if ("UTC".equals(zone)) {
            ClonedDatabase copy = TestDatabases.shared().newDatabase();
            try {
                String copySchema = Objects.requireNonNull(copy.schema(), "copy schema");
                return new LedgerTestContext(new SchemaDataSource(copy.owner(), copySchema), null, copy, copySchema, false);
            } catch (RuntimeException e) {
                copy.close();
                throw e;
            }
        }
        ClonedDatabase empty = TestDatabases.shared().newEmptyDatabase();
        HikariDataSource own = null;
        try {
            own = empty.newOwnerPool(zone);
            return new LedgerTestContext(new SchemaDataSource(own, SCHEMA), own, empty, SCHEMA, true);
        } catch (RuntimeException e) {
            if (own != null) {
                own.close();
            }
            empty.close();
            throw e;
        }
    }

    /**
     * A context on an already migrated schema, reached through {@code pool} (for example the restricted application
     * account); {@code schema} is the name that {@code ledger.schema.name} gets.
     */
    public static LedgerTestContext onMigrated(DataSource pool, String schema) {
        return new LedgerTestContext(pool, null, null, schema, false);
    }

    /**
     * A context on a database of its own whose sessions are those of the application account, with the rights that the grant
     * template gives it and no others: the account the servers run as.
     */
    public static LedgerTestContext createForApplicationAccount() {
        ClonedDatabase copy = TestDatabases.shared().newDatabase();
        try {
            String copySchema = Objects.requireNonNull(copy.schema(), "copy schema");
            TestSchemaServices.grants(new SchemaDataSource(copy.owner(), copySchema))
                    .apply(TestDatabases.shared().settings().appUser());
            return new LedgerTestContext(new SchemaDataSource(copy.app(), copySchema), null, copy, copySchema, false);
        } catch (RuntimeException e) {
            copy.close();
            throw e;
        }
    }

    /** Sets the clock back to {@link #START} and forgets the recorded statements: the shared context does so before every test. */
    void reset() {
        clock.set(START);
        spy.clear();
    }

    public DataSource pool() {
        return pool;
    }

    /** The schema name configured for this context ({@code ledger.schema.name}). */
    public String schemaName() {
        return schema;
    }

    public RecordingDataSource spy() {
        return spy;
    }

    public TestClock clock() {
        return clock;
    }

    /** The names of all beans: for a test about every bean of the context. */
    public List<String> beanNames() {
        return List.of(context.getBeanDefinitionNames());
    }

    public Object bean(String name) {
        return context.getBean(name);
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    /** Runs {@code work} inside a transaction managed here (the repositories join it). */
    public <T> T tx(Supplier<T> work) {
        return transactions.execute(_ -> work.get());
    }

    /** Runs {@code work} inside a transaction managed here (the repositories join it) without returning a value. */
    public void txVoid(Runnable work) {
        transactions.executeWithoutResult(_ -> work.run());
    }

    /** Runs {@code work} with {@code actor} bound for auditing. */
    public static <T> T as(ActorId actor, Supplier<T> work) {
        return ScopedValue.where(ActorScope.CURRENT, actor).call(work::get);
    }

    /** Runs {@code work} with {@code actor} bound for auditing without returning a value. */
    public static void asVoid(ActorId actor, Runnable work) {
        ScopedValue.where(ActorScope.CURRENT, actor).run(work);
    }

    @Override
    public void close() {
        context.close();
        if (owned != null) {
            owned.close();
        }
        if (database != null) {
            database.close();
        }
    }
}
