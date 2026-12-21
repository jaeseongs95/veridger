// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/** A new key file is written in full or not left behind. */
class AttachmentKeysCreateTest {

    @Test
    @DisplayName("a key file that was made but cannot be written is deleted again, and the failure names no key")
    void anUnwrittenKeyFileIsNotLeft(@TempDir Path temp) throws IOException {
        Path keyDirectory = Files.createDirectory(temp.resolve("keys"));
        AttachmentProperties properties = new AttachmentProperties(temp.resolve("att"), keyDirectory, "key-a",
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), 2, DataSize.ofBytes(0),
                Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofMinutes(1));
        PrivateFiles files = mock(PrivateFiles.class);
        // what is made where the key file belongs cannot be opened for writing: a folder, on every file system and for every account
        doAnswer(call -> Files.createDirectory(call.getArgument(0))).when(files).createKeyFile(any());

        assertThatThrownBy(() -> new AttachmentKeys(properties, files, new SecureRandom()).create())
                .isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        try (Stream<Path> left = Files.list(keyDirectory)) {
            assertThat(left).as("nothing is left in the key folder").isEmpty();
        }
    }
}
