// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.unit.DataSize;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.PrivateFiles;

/** Gives the admin web of a test folders of its own for attachments and their keys, with one key made as the CLI makes it. */
public final class AttachmentStorageInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Path base = base();
        Path directory = base.resolve("attachments");
        Path keyDirectory = base.resolve("keys");
        AttachmentProperties properties = new AttachmentProperties(directory, keyDirectory, "placeholder",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), 4, DataSize.ofMegabytes(64),
                Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1));
        String key = new AttachmentKeys(properties, new PrivateFiles(), new SecureRandom()).create();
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
