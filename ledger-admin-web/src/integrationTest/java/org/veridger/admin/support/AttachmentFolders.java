// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.veridger.admin.AdminTestBeans;
import org.veridger.application.attachment.AttachmentKeys;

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
    protected static final String KEY_ID = newKey(DIRECTORY, KEY_DIRECTORY);

    private static Path base() {
        try {
            return Files.createTempDirectory("ledger-admin-attachment-folders");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Makes a key in the key folder as the CLI makes it; returns its id. */
    static String newKey(Path directory, Path keyDirectory) {
        try (AdminTestBeans beans = new AdminTestBeans()) {
            return beans.open(AdminTestBeans.attachmentsIn(directory, keyDirectory, "placeholder"),
                    AdminTestBeans.Attachments.class).getBean(AttachmentKeys.class).create();
        }
    }
}
