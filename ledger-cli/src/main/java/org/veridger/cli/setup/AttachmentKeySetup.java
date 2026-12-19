// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.setup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.secret.SecretsProperties;
import org.veridger.files.PathGuards;
import org.veridger.files.PrivateTemp;

/**
 * The first key of the attachments, made by {@code setup} (common design 4.3): when the attachments are configured
 * ({@code ledger.attachments.directory}) and no key is active yet ({@code ledger.attachments.active-key-id} is not set anywhere),
 * it creates a 256-bit key file ({@link AttachmentKeys#create()}) and writes its id as {@code ledger.attachments.active-key-id} into
 * {@code local.yaml} of the installation (the settings file of the owner: every process of the product reads it, no run of the
 * installer replaces it, and a rotation of the key changes the setting there, in the one place). The order of an installation
 * follows from that: {@code prepare-host} makes the folders and renders {@code directory} and {@code key-directory} (it cannot
 * know a key id, and a render that is repeated must not lose the setting), {@code setup} makes the key and the setting.
 *
 * <p>It is idempotent: when the setting exists, the key file of it is checked and nothing is made; the next run of {@code setup}
 * therefore changes nothing. A run that stopped after the key file and before the setting leaves a key that no setting names; the
 * next run makes another one (an unused key is harmless and is deleted by the owner). Without the settings of the attachments
 * nothing is done. The id is printed, never the key.
 */
@Component
public class AttachmentKeySetup {

    static final String LOCAL_FILE = "local.yaml";
    static final String SETTING = "ledger.attachments.active-key-id";
    static final long MAX_SETTINGS_BYTES = 1024L * 1024L;

    private final ObjectProvider<AttachmentKeys> keys;
    private final ObjectProvider<AttachmentProperties> properties;
    private final SecretsProperties secrets;
    private final CliOutput output;
    private final CliMessages messages;

    AttachmentKeySetup(ObjectProvider<AttachmentKeys> keys, ObjectProvider<AttachmentProperties> properties,
            SecretsProperties secrets, CliOutput output, CliMessages messages) {
        this.keys = keys;
        this.properties = properties;
        this.secrets = secrets;
        this.output = output;
        this.messages = messages;
    }

    /** Makes the first key and its setting when there is none; the schema is migrated (the door is {@code target}). */
    void ensure(CliLedger target) {
        AttachmentKeys attachmentKeys = keys.getIfAvailable();
        AttachmentProperties settings = properties.getIfAvailable();
        if (attachmentKeys == null || settings == null) {
            return;
        }
        if (settings.activeKeyId() != null) {
            // the key file of the setting has to be there (a restore without the key directory is found here, naming the id only)
            target.call(attachmentKeys::active);
            output.info(messages.get("setup.attachment-key.present", settings.activeKeyId()));
            return;
        }
        String keyId = target.call(attachmentKeys::create);
        Path file = secrets.home().resolve(LOCAL_FILE);
        try {
            write(file, keyId);
        } catch (IOException failure) {
            throw new FailureException(ErrorCode.ATTACHMENT_SETTING_FAILED, failure, file.toString(),
                    failure.getClass().getSimpleName(), keyId);
        }
        output.info(messages.get("setup.attachment-key.created", keyId, file.toString()));
    }

    /**
     * Formats {@code local.yaml} content with {@code ledger.attachments.active-key-id} appended as its own YAML
     * document whenever {@code existingContent} is non-blank, so existing blank/null keys, flow mappings, or
     * document-end markers ({@code ...}) remain valid for Spring Boot's {@code YamlPropertySourceLoader}.
     */
    public static String formatLocalYamlWithActiveKey(String existingContent, String keyId) {
        String line = SETTING + ": '" + keyId + "'\n";
        if (existingContent == null) {
            return "# The settings of the owner: setup and the installer never replace this file.\n"
                    + "# Added by setup: the key new uploads of the attachments are written with.\n" + line;
        }
        String separator = existingContent.isEmpty() || existingContent.endsWith("\n") ? "" : "\n";
        String docPrefix = existingContent.isBlank() ? "" : "---\n";
        return existingContent + separator + docPrefix
                + "# Added by setup: the key new uploads of the attachments are written with.\n" + line;
    }

    /**
     * Adds the setting to {@code local.yaml} atomically via a private temporary file and rename, after checking that
     * the settings directory, its ancestors, and any existing target file are plain paths within {@link #MAX_SETTINGS_BYTES}.
     */
    static void write(Path file, String keyId) throws IOException {
        Path normalized = file.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IOException("Refused local settings path without parent directory");
        }
        requirePlainDirectoryWithAncestors(parent);

        String existingContent = null;
        BasicFileAttributes existing = readAttributesIfPresent(normalized);
        if (existing != null) {
            if (existing.isSymbolicLink() || existing.isOther() || !existing.isRegularFile()) {
                throw new IOException("Refused unsafe local settings file");
            }
            if (existing.size() > MAX_SETTINGS_BYTES) {
                throw new IOException("Refused oversized local settings file");
            }
            existingContent = readBoundedUtf8(normalized);
        }
        String content = formatLocalYamlWithActiveKey(existingContent, keyId);

        try (TemporaryFile temp = new TemporaryFile(PrivateTemp.file(parent, ".local-yaml-", ".tmp"))) {
            Path temporary = temp.path();
            byte[] encoded = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                long unwritten = buffer.remaining();
                while (unwritten > 0) {
                    unwritten -= channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp.moved();
        }
    }

    private static void requirePlainDirectoryWithAncestors(Path directory) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(directory);
        if (attributes == null || attributes.isSymbolicLink() || attributes.isOther() || !attributes.isDirectory()) {
            throw new IOException("Refused missing or unsafe local settings directory");
        }
        try {
            PathGuards.requireNoLinkAncestors(directory);
        } catch (IOException refused) {
            throw new IOException("Refused symbolic link ancestor for local settings directory", refused);
        }
    }

    private static BasicFileAttributes readAttributesIfPresent(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private static String readBoundedUtf8(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size < 0 || size > MAX_SETTINGS_BYTES) {
                throw new IOException("Refused oversized local settings file");
            }
            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining()) {
                // Read until EOF or the validated size.
                if (channel.read(buffer) < 0) {
                    break;
                }
            }
            buffer.flip();
            return StandardCharsets.UTF_8.decode(buffer).toString();
        }
    }
}
