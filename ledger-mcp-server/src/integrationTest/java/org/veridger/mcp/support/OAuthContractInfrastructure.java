// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Properties;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testplatform.database.TestSql;

/**
 * The installation that an upgrade from release 18.3.0 finds, and a clock that stands still. The files under
 * {@code oauth-18.3.0} were made once by that release: its signing key file, the rows it stored and the tokens it gave
 * out. The key signs nothing but these test files.
 */
@TestConfiguration(proxyBeanMethods = false)
public class OAuthContractInfrastructure {

    /** The resource lock of the classes that share this server. */
    public static final String SERVER = "oauth-contract-server";

    /** When release 18.3.0 made the files. */
    public static final Instant ISSUED_AT = Instant.parse("2026-12-31T00:00:00Z");

    public static final String KEY_ID = "d9e00c22e1621c6f83c5dad72473a7a4";

    private static final String FILES = "/oauth-18.3.0/";

    /** What release 18.3.0 gave to its clients. */
    public static Properties issued() {
        Properties issued = new Properties();
        try (InputStream in = resource("issued.properties")) {
            issued.load(in);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return issued;
    }

    /**
     * Puts the clients of release 18.3.0 and what belongs to them back as it left them, for a test that spends them.
     * The signing key stays: the server holds it, and no test changes it.
     */
    public static void putClientsBack(TestSql jdbc) {
        Properties issued = issued();
        OAuthRows.forget(jdbc, issued.getProperty("public.client-id"));
        OAuthRows.forget(jdbc, issued.getProperty("confidential.client-id"));
        statements().filter(statement -> !statement.contains("INSERT INTO oauth_signing_key"))
                .forEach(statement -> jdbc.sql(statement).update());
    }

    /** The statements of the rows that release 18.3.0 left. */
    private static Stream<String> statements() {
        try (InputStream rows = resource("rows.sql")) {
            return Stream.of(new String(rows.readAllBytes(), StandardCharsets.UTF_8).split(";\r?\n"));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** A clock that stands still, so no test moves the time that another one reads. */
    @Bean
    @Primary
    Clock contractClock() {
        // within the two minutes of the authorization code that release 18.3.0 left unused
        // what the server keeps of a setting never expires by this clock: a test that changes one calls invalidateCache()
        return Clock.fixed(ISSUED_AT.plusSeconds(10), ZoneOffset.UTC);
    }

    /** Puts the key file and the rows in place before the server reads its keys. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    ApplicationRunner leftByTheEarlierRelease(DataSource dataSource, Environment environment) {
        return _ -> {
            Path keys = Path.of(environment.getRequiredProperty("ledger.mcp.oauth.key-directory"));
            Files.createDirectories(keys);
            OwnerOnlyFiles.restrict(keys);
            try (InputStream key = resource(KEY_ID + ".ed25519")) {
                OwnerOnlyFiles.write(keys.resolve(KEY_ID + ".ed25519"), key.readAllBytes());
            }
            JdbcTemplate jdbc = TestSql.template(dataSource);
            statements().forEach(jdbc::execute);
        };
    }

    private static InputStream resource(String name) {
        InputStream in = OAuthContractInfrastructure.class.getResourceAsStream(FILES + name);
        if (in == null) {
            throw new IllegalStateException("missing test resource " + FILES + name);
        }
        return in;
    }
}
