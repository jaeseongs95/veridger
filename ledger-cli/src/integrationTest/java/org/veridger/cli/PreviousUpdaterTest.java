// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.testing.ChildJvm;

/**
 * What the updater of an installed release asks of the {@code ledger-cli.jar} of the next one. That updater cannot be changed
 * any more, so its command line is written here word for word and is not taken from the product code of today.
 */
@VeridgerKind("CLI")
class PreviousUpdaterTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1627")
    @Test
    @DisplayName("the command line with which the updater of 18.0.0 migrates the schema starts this release: its settings are read and migrate runs, up to the database, which nobody answers here")
    void theUpdaterOf1800StartsThisRelease() throws Exception {
        Path driver = PostgresDriverJar.path();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(driver)));
        Path secret = Files.writeString(tmp.resolve("secret"), "the-password-of-the-owner\n");
        Path log = tmp.resolve("migration.log");

        Process process = ChildJvm.of(tmp, LedgerCliApplication.class, List.of("-Duser.language=en", "-Duser.country="),
                "--spring.config.location=classpath:/application.properties",
                "--ledger.secrets.home=" + tmp.toString().replace('\\', '/'), "--ledger.jdbc.url=jdbc:postgresql://127.0.0.1:1/none",
                "--ledger.jdbc.username=app", "--ledger.jdbc.pool-size=2", "--ledger.jdbc.driver.jar=" + driver,
                "--ledger.jdbc.driver.class-name=org.postgresql.Driver", "--ledger.jdbc.driver.sha256=" + hash, "migrate",
                "--owner-account=owner", "--app-account=app", "--ledger.schema.name=ledger", "--stdin")
                .redirectInput(secret.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();

        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
        assertThat(log).content().doesNotContain("APPLICATION FAILED TO START", "the-password-of-the-owner").contains("127.0.0.1:1");
        assertThat(process.exitValue()).isEqualTo(ExitStatus.FAILURE.code());
    }
}
