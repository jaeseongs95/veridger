// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.support.TestClock;
import org.veridger.apptest.LedgerTestInfrastructure.SchemaPrepared;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.testplatform.database.SchemaServices;
import org.veridger.testplatform.database.TestSql;

/**
 * Builds the schema of the context up to V34 with the shipped files and gives it the admin session families of that time,
 * before the application migrates the rest as it starts ({@link LedgerTestInfrastructure} runs the migration after this
 * bean).
 *
 * <p>It lives outside {@code org.veridger.application} on purpose: the application scans its own package for components, and
 * a test configuration there would be picked up by every context of the module and leave each schema at V34.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(LedgerTestInfrastructure.class)
public class SignInChangeV34Families {

    /** The sign-in the installation is configured with when it starts after the upgrade. */
    public static final SignInBinding CONFIGURED = new SignInBinding(AdminSignInMethod.TOKEN,
            "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "c0".repeat(32));

    /** The credential binding of an earlier admin token. */
    static final String EARLIER = "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "e1".repeat(32);

    @Bean
    SchemaPrepared v34Families(DataSource dataSource, Environment environment) {
        String schema = environment.getRequiredProperty(ClonedDatabaseInitializer.SCHEMA_PROPERTY);
        Path files = filesUpTo34();
        try {
            SchemaServices.migrator(dataSource, new SchemaProperties(files.toUri().toString(), true, schema),
                    Clock.fixed(TestClock.START, ZoneOffset.UTC)).migrate();
        } finally {
            delete(files);
        }
        Timestamp created = Timestamp.from(TestClock.START.minus(Duration.ofHours(1)));
        Timestamp expires = Timestamp.from(TestClock.START.plus(Duration.ofHours(12)));
        TestSql.client(dataSource).sql("""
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
        return new SchemaPrepared();
    }

    /** A directory of its own with the shipped schema files up to V34, written as they are shipped. */
    private static Path filesUpTo34() {
        try {
            Path dir = Files.createTempDirectory("ledger-schema-v34-");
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

    private static void delete(Path dir) {
        try (var files = Files.list(dir)) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
            Files.delete(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
