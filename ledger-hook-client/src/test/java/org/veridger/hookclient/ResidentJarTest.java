// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The build of the program file of the resident program. */
@VeridgerKind("UNIT")
class ResidentJarTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7918")
    @Test
    @DisplayName("the same program file has the same build wherever it lies and whenever it was written, also inside another jar; a file of the same size with another end is another build")
    void theBuildIsTheContent(@TempDir Path directory) throws Exception {
        byte[] content = new byte[ResidentJar.END_BYTES + 100];
        new Random(1).nextBytes(content);
        Path file = Files.write(directory.resolve(ResidentJar.FILE_NAME), content);
        String build = ResidentJar.of(file).build();

        Files.setLastModifiedTime(file, FileTime.fromMillis(0));
        assertThat(ResidentJar.of(file).build()).isEqualTo(build);
        try (FileSystem jar = FileSystems.newFileSystem(directory.resolve("outer.jar"), Map.of("create", "true"))) {
            assertThat(ResidentJar.of(Files.copy(file, jar.getPath(ResidentJar.FILE_NAME))).build()).isEqualTo(build);
        }
        content[content.length - 1]++;
        assertThat(ResidentJar.of(Files.write(file, content)).build()).isNotEqualTo(build);
    }
}
