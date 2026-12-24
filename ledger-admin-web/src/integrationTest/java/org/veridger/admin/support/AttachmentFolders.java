// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.PrivateFiles;

/**
 * The attachment folders of the tests of the attachments page, with a second folder that the owner may choose for new uploads
 * and a key that {@link AttachmentKeys#create()} made. The test classes that extend it share one context, so each test puts
 * the folder of new uploads and the upload limit back as they were.
 */
public abstract class AttachmentFolders {

    protected static final Path BASE = base();
    protected static final Path DIRECTORY = BASE.resolve("attachments");
    protected static final Path ALTERNATE = BASE.resolve("alternate");
    protected static final Path KEY_DIRECTORY = BASE.resolve("keys");
    protected static final String KEY_ID = newKey();

    @DynamicPropertySource
    static void attachments(DynamicPropertyRegistry registry) {
        registry.add("ledger.attachments.directory", DIRECTORY::toString);
        registry.add("ledger.attachments.allowed-directories[0]", ALTERNATE::toString);
        registry.add("ledger.attachments.key-directory", KEY_DIRECTORY::toString);
        registry.add("ledger.attachments.active-key-id", () -> KEY_ID);
    }

    private static Path base() {
        try {
            return Files.createTempDirectory("ledger-admin-attachment-folders");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static String newKey() {
        AttachmentProperties properties = new AttachmentProperties(DIRECTORY, KEY_DIRECTORY, "placeholder",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), 4, DataSize.ofMegabytes(64),
                Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1));
        return new AttachmentKeys(properties, new PrivateFiles(), new SecureRandom()).create();
    }
}
