// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.ActiveSessionView;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.TestApplication;
import org.veridger.application.support.TestClock;
import org.veridger.apptest.LedgerTestInfrastructure;
import org.veridger.apptest.LedgerTestInfrastructure.SchemaMigrated;
import org.veridger.apptest.LedgerTestSettings;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchemaInitializer;
import org.veridger.testing.database.TestSchemaServices;

/**
 * FUP-09: an installation upgraded from V34 whose live admin session families were signed in under an earlier sign-in. The
 * schema is built up to V34 by the shipped files and given the families of that time; the application then migrates it to
 * the latest version as it starts, and the revocation that the admin web runs when it starts revokes the families that the
 * configured sign-in no longer admits.
 */
class SignInChangeUpgradeTest {

    private static final SignInBinding CONFIGURED = new SignInBinding(AdminSignInMethod.TOKEN,
            "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "c0".repeat(32));
    private static final String EARLIER = "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "e1".repeat(32);

    @TempDir
    Path temp;

    @Test
    @DisplayName("FUP-09: a V34 database with live families of an earlier admin token, of OpenID Connect and of a passkey and one of the configured token migrates to the latest version; the revocation of the start then revokes the three as SIGN_IN_CHANGED with exactly one audit row, keeps the family of the configured token and the revoked one as they were, and a second start revokes nothing and writes no row")
    void fup09_aV34DatabaseWithFamiliesOfAnEarlierSignInIsSweptOnceAfterTheUpgrade() {
        new ApplicationContextRunner().withUserConfiguration(TestApplication.class, LedgerTestInfrastructure.class)
                .withPropertyValues(LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG, LedgerTestSettings.NO_JMX)
                .withInitializer(new V34Families(temp))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LedgerAppContext ctx = new LedgerAppContext(context);
                    assertThat(context.getBean(SchemaMigrated.class).versions()).as("the versions the start applied")
                            .isNotEmpty().allSatisfy(version -> assertThat(version).isGreaterThan(34));
                    JdbcClient jdbc = ctx.jdbc();
                    AdminSessionService sessions = ctx.bean(AdminSessionService.class);
                    assertThat(sessions.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                            .containsExactlyInAnyOrder("f-current", "f-earlier", "f-oidc", "f-passkey");

                    long auditRows = jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();

                    assertThat(sessions.revokeFamiliesOfOtherSignIns(CONFIGURED)).isEqualTo(3);

                    assertThat(jdbc.sql("SELECT family_id || ':' || COALESCE(revocation_reason, '-') || ':' "
                            + "|| COALESCE(revoked_by, '-') FROM admin_session_family ORDER BY family_id")
                            .query(String.class).list()).containsExactly("f-current:-:-",
                                    "f-earlier:SIGN_IN_CHANGED:system", "f-oidc:SIGN_IN_CHANGED:system",
                                    "f-passkey:SIGN_IN_CHANGED:system", "f-revoked:LOGOUT:self");
                    assertThat(sessions.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                            .containsExactly("f-current");
                    assertThat(jdbc.sql("SELECT actor || '|' || operation || '|' || subject || '|' || detail "
                            + "FROM owner_audit WHERE operation = 'SIGN_IN_CHANGED' ORDER BY id").query(String.class).list())
                            .containsExactly("system|SIGN_IN_CHANGED|admin-session|revoked=3");
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                            .as("exactly one audit row").isEqualTo(auditRows + 1);

                    assertThat(sessions.revokeFamiliesOfOtherSignIns(CONFIGURED)).as("a second start").isZero();
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                            .isEqualTo(auditRows + 1);
                });
    }

    /**
     * Gives the context a schema of its own that the shipped files built up to V34 and that holds the families of that
     * time; the application migrates the rest as it starts (as {@link TestSchemaInitializer} does for an empty schema).
     */
    private record V34Families(Path temp) implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            TestDatabase database = TestDatabase.shared();
            String name = database.reserveSchemaName();
            database.execute("CREATE SCHEMA " + name);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ledger-test-schema",
                    Map.of(TestSchemaInitializer.SCHEMA_PROPERTY, name)));
            context.addApplicationListener(event -> {
                if (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == context
                        && database.isOpen()) {
                    database.drop(name);
                }
            });
            DataSource dataSource = TestDatabase.scoped(database.pool(), name);
            TestSchemaServices.migrator(dataSource, new SchemaProperties(filesUpTo34().toUri().toString(), true, name),
                    Clock.systemUTC()).migrate();
            Timestamp created = Timestamp.from(TestClock.START.minus(Duration.ofHours(1)));
            Timestamp expires = Timestamp.from(TestClock.START.plus(Duration.ofHours(12)));
            JdbcClient.create(dataSource).sql("""
                    INSERT INTO admin_session_family (family_id, owner_identity, principal_name, sign_in_method,
                                                      credential_binding, client_family, client_hash, created_at,
                                                      last_seen_at, expires_at, revoked_at, revoked_by, revocation_reason)
                    VALUES ('f-current', 'token:owner', 'owner', 'TOKEN', :current, 'Chrome / Windows', :hash, :at, :at,
                            :until, NULL, NULL, NULL),
                           ('f-earlier', 'token:owner', 'owner', 'TOKEN', :earlier, 'Chrome / Windows', :hash, :at, :at,
                            :until, NULL, NULL, NULL),
                           ('f-oidc', 'oidc:https://idp#s', 'owner', 'OIDC', 'sha256$00', 'Chrome / Windows', :hash, :at,
                            :at, :until, NULL, NULL, NULL),
                           ('f-passkey', 'passkey:owner', 'owner', 'PASSKEY', NULL, 'Chrome / Windows', :hash, :at, :at,
                            :until, NULL, NULL, NULL),
                           ('f-revoked', 'token:owner', 'owner', 'TOKEN', :earlier, 'Chrome / Windows', :hash, :at, :at,
                            :until, :at, 'self', 'LOGOUT')
                    """).param("current", CONFIGURED.credential()).param("earlier", EARLIER)
                    .param("hash", "0".repeat(64)).param("at", created).param("until", expires).update();
        }

        /** A directory with the shipped schema files up to V34, written as they are shipped. */
        private Path filesUpTo34() {
            try {
                Path dir = Files.createDirectories(temp.resolve("v34"));
                List<MigrationFile> shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(),
                        SchemaProperties.DEFAULT_LOCATION);
                for (MigrationFile file : shipped) {
                    if (file.version() <= 34) {
                        Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                    }
                }
                return dir;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
