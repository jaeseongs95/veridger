// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.files.WindowsServiceAccount;

/**
 * Gives a test context of the server what every installation has: an attachment directory and a key directory (two folders of a
 * temporary folder of their own, never inside each other), one key file made by {@link AttachmentKeys#create()} (a random 256-bit
 * key, private to the account of the test), and the settings {@code ledger.attachments.directory}, {@code key-directory} and
 * {@code active-key-id} that name them. It also turns on {@code ledger.attachments.transfer.mcp-chunks} with the lowest priority of all
 * (the tests move bytes through {@code artifact_chunk}; a test class can still say otherwise). Without the directory setting the
 * attachments (and their five tools) do not exist; with it
 * the server runs the start check of the attachments like a deployed one, which is why the key is made before the context starts.
 * It names a folder for the signing keys of OAuth too ({@link #OAUTH_KEY_DIRECTORY}), which a context with OAuth on points its setting at.
 * The temporary folder is removed when the context closes. Used as {@code initializers} of the test annotations of the server, next to
 * the {@link org.veridger.testplatform.database.ClonedDatabaseInitializer}, so the contexts that share a configuration share the folders.
 */
@Slf4j
public final class AttachmentTestInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** The property with a folder of the context for the OAuth signing keys, which the server makes when it first needs one. */
    static final String OAUTH_KEY_DIRECTORY = "ledger.test.oauth-key-directory";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Path root = temporaryFolder();
        Path directory = root.resolve("attachments");
        Path keyDirectory = root.resolve("keys");
        // the record is only the carrier of the two folders for the key maker; the settings of the context are the property source below
        AttachmentProperties folders = new AttachmentProperties(directory, keyDirectory, "to-be-created",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10), DataSize.ofMegabytes(64),
                        Duration.ofMinutes(10),
                Duration.ofHours(24), Duration.ofMinutes(1), List.of());
        String keyId = createKey(folders);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ledger-test-attachments",
                Map.of(McpTestSettings.ATTACHMENTS_DIRECTORY, directory.toString(),
                        McpTestSettings.ATTACHMENTS_KEY_DIRECTORY, keyDirectory.toString(),
                        McpTestSettings.ATTACHMENTS_ACTIVE_KEY_ID, keyId,
                        OAUTH_KEY_DIRECTORY, root.resolve("oauth-keys").toString())));
        context.getEnvironment().getPropertySources().addLast(new MapPropertySource("ledger-test-attachments-transfer",
                Map.of(McpTestSettings.ATTACHMENTS_MCP_CHUNKS, "true")));
        context.addApplicationListener(event -> {
            if (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == context) {
                remove(root);
            }
        });
    }

    /** Makes the key with the key maker of the server, which a container of its own puts together before the server starts. */
    private static String createKey(AttachmentProperties folders) {
        try (AnnotationConfigApplicationContext keys = new AnnotationConfigApplicationContext()) {
            keys.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ledger-test-attachment-key",
                    Map.of(McpTestSettings.ATTACHMENTS_DIRECTORY, folders.directory().toString())));
            keys.registerBean(AttachmentProperties.class, () -> folders);
            keys.registerBean(ServiceAccountProperties.class,
                    () -> new ServiceAccountProperties(WindowsServiceAccount.LOCAL_SERVICE, ""));
            keys.registerBean(LedgerIdConfiguration.RANDOM, SecureRandom.class, () -> new SecureRandom());
            keys.registerBean(AttachmentKeys.UploadPlaces.class, () -> List::of);
            keys.register(PrivateFiles.class, AttachmentKeys.class);
            keys.refresh();
            return keys.getBean(AttachmentKeys.class).create();
        }
    }

    private static Path temporaryFolder() {
        try {
            return Files.createTempDirectory("ledger-attachments-test-");
        } catch (IOException failure) {
            throw new IllegalStateException("the temporary folder of the attachments could not be made", failure);
        }
    }

    /**
     * Removes the folder with the files in it (a finished file is read-only, which a file system without POSIX modes keeps from
     * deleting it).
     */
    private static void remove(Path root) {
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                        Files.getFileAttributeView(file, DosFileAttributeView.class).setReadOnly(false);
                    }
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path folder, @Nullable IOException failure) throws IOException {
                    if (failure != null) {
                        throw failure;
                    }
                    Files.delete(folder);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException failure) {
            LOG.warn("the temporary folder {} of the attachments was not removed", root, failure);
        }
    }
}
