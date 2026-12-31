// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Properties;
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
 * The installation that an upgrade from release 18.3.0 finds, and a clock that the tests move. The files under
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

    @Bean
    @Primary
    MutableTestClock contractClock() {
        // within the two minutes of the authorization code that release 18.3.0 left unused
        return new MutableTestClock(ISSUED_AT.plusSeconds(10));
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
            try (InputStream rows = resource("rows.sql")) {
                for (String statement : new String(rows.readAllBytes(), StandardCharsets.UTF_8).split(";\r?\n")) {
                    jdbc.execute(statement);
                }
            }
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
