// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.jar.JarFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The packaged adapter, as Maven and the SDK hand it out on its own. */
@VeridgerKind("CLI")
class AdapterJarLicenseProcessTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1714")
    @Test
    @DisplayName("the packaged adapter carries the license of the repository in META-INF/LICENSE, word for word")
    void theJarCarriesItsLicense() throws IOException {
        Path jar = Path.of(Objects.requireNonNull(System.getProperty("veridger.adapter.jar"), "veridger.adapter.jar"));
        Path license = Path.of(Objects.requireNonNull(System.getProperty("veridger.repo.root"), "veridger.repo.root")).resolve("LICENSE");

        try (JarFile packaged = new JarFile(jar.toFile())) {
            var entry = packaged.getJarEntry("META-INF/LICENSE");
            assertThat(entry).as("META-INF/LICENSE in %s", jar).isNotNull();
            try (var text = packaged.getInputStream(entry)) {
                assertThat(new String(text.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(Files.readString(license, StandardCharsets.UTF_8));
            }
        }
    }
}
