// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Direct unit tests for {@link DriverLoader} covering configuration validation, path safety checks, archive validation,
 * digest verification, isolated class-loader failure branches, and private-copy cleanup.
 */
@VeridgerKind("UNIT")
class DriverLoaderUnitTest {

    private final DriverLoader loader = new DriverLoader();

    private static Path writeZip(Path path, boolean addEntry) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            if (addEntry) {
                zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return path;
    }

    private void describe(Path jar, String className) {
        loader.describe(jar, className, "jdbc:x:y", Instant.now());
    }

    /** Refused as DRIVER_INVALID for this reason and no other. */
    private static void assertInvalid(ThrowingCallable call, String reason) {
        assertThatThrownBy(call).as(reason).isInstanceOfSatisfying(InfrastructureException.class, refused -> {
            assertThat(refused.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
            assertThat(refused.args()).singleElement().asString().contains(reason);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6519")
    @Test
    @DisplayName("DRV-LD-01 load and describe reject unconfigured, incomplete, unsafe-path, bad-archive, and bad-class jars, "
            + "each for its own reason")
    void rejectsInvalidDriverRegistrationsAndArchives(@TempDir Path dir) throws Exception {
        // Unconfigured
        assertThatThrownBy(() -> loader.load(new DriverRegistration(null, null, null, null)).close())
                .isInstanceOf(InfrastructureException.class)
                .extracting(e -> ((InfrastructureException) e).code())
                .isEqualTo(InfrastructureCode.DRIVER_NOT_CONFIGURED);

        // Partially configured
        assertInvalid(() -> loader.load(new DriverRegistration(dir.resolve("a.jar"), "", null, null)).close(),
                "ledger.jdbc.driver.class-name is missing");
        assertInvalid(() -> loader.load(new DriverRegistration(null, "com.example.Driver", null, null)).close(),
                "ledger.jdbc.driver.jar is missing");
        assertInvalid(() -> loader.load(new DriverRegistration(dir.resolve("a.jar"), "com.example.Driver", null, null)).close(),
                "ledger.jdbc.driver.sha256 is missing");

        // Path checks: relative, non-normalized, placeholder, directory, missing file
        assertInvalid(() -> describe(Path.of("relative.jar"), "com.example.Driver"), "must be absolute");
        assertInvalid(() -> describe(dir.resolve("sub/../a.jar"), "com.example.Driver"), "must not contain '..'");
        assertInvalid(() -> describe(dir.resolve("${env.JAR}.jar"), "com.example.Driver"), "must not contain '${'");
        assertInvalid(() -> describe(dir, "com.example.Driver"), "is a directory");
        assertInvalid(() -> describe(dir.resolve("missing.jar"), "com.example.Driver"), "does not exist");

        // Digest mismatch
        Path nonZip = Files.writeString(dir.resolve("not-zip.jar"), "plain text", StandardCharsets.UTF_8);
        assertInvalid(() -> loader.load(new DriverRegistration(nonZip, "com.example.Driver",
                "0000000000000000000000000000000000000000000000000000000000000000", Instant.now())).close(), "digest mismatch");

        // Not a zip archive
        String nonZipSha = Sha256.ofBytes(Files.readAllBytes(nonZip)).hex();
        assertInvalid(() -> loader.load(new DriverRegistration(nonZip, "com.example.Driver", nonZipSha, Instant.now())).close(),
                "is not a jar archive");

        // Empty zip archive
        Path emptyZip = writeZip(dir.resolve("empty.jar"), false);
        assertInvalid(() -> describe(emptyZip, "com.example.Driver"), "is an empty archive");

        // Valid zip, missing class -> ClassNotFoundException
        Path validZip = writeZip(dir.resolve("valid.jar"), true);
        assertInvalid(() -> describe(validZip, "com.example.NoSuchDriver"), "class com.example.NoSuchDriver is not in");

        // Platform class that does not implement java.sql.Driver
        assertInvalid(() -> describe(validZip, "java.lang.String"), "does not implement java.sql.Driver");

        // deleteCopy on missing path is a clean no-op
        Path temp = Files.writeString(dir.resolve("copy.jar"), "x", StandardCharsets.UTF_8);
        DriverLoader.deleteCopy(temp);
        assertThat(temp).doesNotExist();
        DriverLoader.deleteCopy(temp);
    }
}
