// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.release.SemVer;

@VeridgerKind("UNIT")
class JarVersionTest {

    @TempDir
    Path folder;

    private Path jar(String manifest) throws IOException {
        Path jar = Files.createTempFile(folder, "program", ".jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write(("Manifest-Version: 1.0\r\n" + manifest).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return jar;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8101")
    @Test
    @DisplayName("the version of a JAR is read as the format of a manifest has it, also from a line that goes on in the next one")
    void aLineOfAManifestCanGoOn() throws IOException {
        assertThat(JarVersion.read(jar("Implementation-Version: 17.2\r\n .10\r\n"))).contains(new SemVer(17, 2, 10));
        assertThat(JarVersion.read(jar("Implementation-Title: program\r\n"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8102")
    @Test
    @DisplayName("a JAR that names a version other than X.Y.Z is refused, not taken for one without a version, which any update could replace")
    void aVersionOfAnotherFormIsRefused() throws IOException {
        for (String version : List.of("17.2.0-SNAPSHOT", "v17.2.0", "17.2", "17.02.0", "dev")) {
            Path jar = jar("Implementation-Version: " + version + "\r\n");
            assertThatThrownBy(() -> JarVersion.read(jar)).as(version).isInstanceOf(IOException.class)
                    .hasMessageContaining("not X.Y.Z");
        }
    }
}
