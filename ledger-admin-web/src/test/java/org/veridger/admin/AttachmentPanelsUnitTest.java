// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.attachment.AttachmentPanels.Panel;
import org.veridger.application.attachment.AttachmentPanels.State;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentReadService;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.files.WindowsServiceAccount;

/**
 * Verifies {@link AttachmentPanels} bundle-level overall state aggregation when files within a multi-file attachment
 * bundle have mixed availability (e.g., first file unavailable, subsequent file text or downloadable).
 */
@VeridgerKind("UNIT")
class AttachmentPanelsUnitTest {

    private static final Instant NOW = Instant.parse("2026-11-27T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0281")
    @Test
    @DisplayName("ATA-PANEL-01: overall bundle state picks first available TEXT/DOWNLOAD file instead of masking with first UNAVAILABLE "
            + "file")
    void mixedBundlePicksAvailableFileState(@TempDir Path work) {
        AttachmentProperties properties = new AttachmentProperties(work.resolve("att"), work.resolve("keys"), "k1",
                DataSize.ofMegabytes(64), DataSize.ofMegabytes(512), DataSize.ofGigabytes(10),
                DataSize.ofMegabytes(64), Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofMinutes(1), List.of());
        PrivateFiles files = new PrivateFiles(new ServiceAccountProperties(WindowsServiceAccount.LOCAL_SERVICE, ""));
        AttachmentKeys keys = new AttachmentKeys(properties, files, new SecureRandom(), List::of);
        String keyId = keys.create();
        AttachmentStore store = AttachmentStore.create(properties, files, keys, new SegmentCipher(new SecureRandom()));
        store.prepare();

        Attachment attachment = new Attachment("att-mixed", AuthorId.OWNER, NOW);
        AttachmentFile unavailableFirst = new AttachmentFile(
                "att-mixed", 0, "missing.txt", "text/plain", 5L, Sha256.ofBytes(new byte[] {1}));
        AttachmentFile emptyTextSecond = new AttachmentFile(
                "att-mixed", 1, "notes.txt", "text/plain", 0L, Sha256.ofBytes(new byte[0]));
        AttachmentFile binarySecond = new AttachmentFile(
                "att-mixed", 1, "archive.bin", "application/octet-stream", 10L, Sha256.ofBytes(new byte[] {2}));
        StorageKey dummyKey = StorageKey.of("00112233445566778899aabbccddeeff");
        AttachmentStorage secondStorage = new AttachmentStorage("att-mixed", 1, 0, dummyKey, keyId, NOW);

        AtomicInteger batchCalls = new AtomicInteger();
        AtomicInteger singleCalls = new AtomicInteger();
        AttachmentPanels textMixed = new AttachmentPanels(
                stubRead(attachment, List.of(unavailableFirst, emptyTextSecond), Map.of(1, secondStorage),
                        batchCalls, singleCalls),
                providerOf(store));
        Panel textPanel = textMixed.panel("att-mixed", true);
        assertThat(textPanel.state()).isEqualTo(State.TEXT);
        assertThat(textPanel.files()).extracting(AttachmentPanels.FilePanel::state)
                .containsExactly(State.UNAVAILABLE, State.TEXT);
        assertThat(batchCalls.get()).isEqualTo(1);
        assertThat(singleCalls.get()).isZero();

        AttachmentPanels downloadMixed = new AttachmentPanels(
                stubRead(attachment, List.of(unavailableFirst, binarySecond), Map.of(1, secondStorage),
                        new AtomicInteger(), new AtomicInteger()),
                providerOf(store));
        Panel downloadPanel = downloadMixed.panel("att-mixed", true);
        assertThat(downloadPanel.state()).isEqualTo(State.DOWNLOAD);
        assertThat(downloadPanel.files()).extracting(AttachmentPanels.FilePanel::state)
                .containsExactly(State.UNAVAILABLE, State.DOWNLOAD);

        AttachmentPanels allUnavailable = new AttachmentPanels(
                stubRead(attachment, List.of(unavailableFirst), Map.of(),
                        new AtomicInteger(), new AtomicInteger()),
                providerOf(store));
        Panel unavailablePanel = allUnavailable.panel("att-mixed", true);
        assertThat(unavailablePanel.state()).isEqualTo(State.UNAVAILABLE);

        AtomicInteger unconfiguredBatchCalls = new AtomicInteger();
        AttachmentPanels notConfigured = new AttachmentPanels(
                stubRead(attachment, List.of(unavailableFirst), Map.of(),
                        unconfiguredBatchCalls, new AtomicInteger()),
                providerOf(null));
        Panel unconfiguredPanel = notConfigured.panel("att-mixed", true);
        assertThat(unconfiguredPanel.state()).isEqualTo(State.NOT_CONFIGURED);
        assertThat(unconfiguredBatchCalls.get()).isZero();
    }

    /** The reads of one attachment, counted; of any other attachment the service knows nothing. */
    private static AttachmentReadService stubRead(
            Attachment attachment, List<AttachmentFile> files, Map<Integer, AttachmentStorage> storages,
            AtomicInteger batchCalls, AtomicInteger singleCalls) {
        AttachmentReadService read = mock(AttachmentReadService.class);
        when(read.find(attachment.id())).thenReturn(Optional.of(attachment));
        when(read.filesOf(attachment.id())).thenReturn(files);
        when(read.currentStorage(eq(attachment.id()), anyInt())).thenAnswer(asked -> {
            singleCalls.incrementAndGet();
            return Optional.ofNullable(storages.get(asked.<Integer>getArgument(1)));
        });
        when(read.currentStoragesOf(attachment.id())).thenAnswer(_ -> {
            batchCalls.incrementAndGet();
            return storages;
        });
        return read;
    }

    /** A provider of {@code value}, or of no store at all when it is {@code null}. */
    private static ObjectProvider<AttachmentStore> providerOf(@Nullable AttachmentStore value) {
        return new ObjectProvider<>() {
            @Override
            public AttachmentStore getObject(@Nullable Object... args) {
                return getObject();
            }

            @Override
            public @Nullable AttachmentStore getIfAvailable() {
                return value;
            }

            @Override
            public @Nullable AttachmentStore getIfUnique() {
                return value;
            }

            @Override
            public AttachmentStore getObject() {
                if (value == null) {
                    throw new NoSuchBeanDefinitionException(AttachmentStore.class);
                }
                return value;
            }

            @Override
            public Stream<AttachmentStore> stream() {
                return Stream.ofNullable(value);
            }
        };
    }
}
