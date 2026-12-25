// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Gives the admin web of a test folders of its own for attachments and their keys, with one key made as the CLI makes it. */
public final class AttachmentStorageInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Path base = base();
        Path directory = base.resolve("attachments");
        Path keyDirectory = base.resolve("keys");
        String key = AttachmentFolders.newKey(directory, keyDirectory);
        TestPropertyValues.of("ledger.attachments.directory=" + directory, "ledger.attachments.key-directory=" + keyDirectory,
                "ledger.attachments.active-key-id=" + key).applyTo(context);
    }

    private static Path base() {
        try {
            return Files.createTempDirectory("ledger-admin-attachments").toRealPath();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
