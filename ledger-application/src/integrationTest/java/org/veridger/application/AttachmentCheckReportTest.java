// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.application.attachment.AttachmentCheck;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentMaintenanceService;
import org.veridger.application.attachment.AttachmentLocations;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.EmptiedAttachmentContext;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.application.support.TestBeans;
import org.veridger.application.support.TestTrees;
import org.veridger.application.support.Uploads;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.testing.TestOwners;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The check of the attachments next to a quarantine that holds the file of a live row, and without its keys. */
@VeridgerKind("INT")
@EmptiedAttachmentContext
class AttachmentCheckReportTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8013")
    @Test
    @DisplayName("the purge never deletes a quarantined file whose row exists again: it is moved back, and only the files no row names are deleted")
    void thePurgeKeepsTheFileOfALiveRow(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        AttachmentCheck check = s.bean(AttachmentCheck.class);
        AttachmentStore store = s.bean(AttachmentStore.class);
        byte[] body = Uploads.body(300, 7301);
        String live = Uploads.upload(flow, actor, body, 100).attachmentId();
        StorageKey liveKey = Uploads.currentStorage(ctx, live).storageKey();
        // the state after a restore of an older backup and then of the database that has the attachment: the file of a row is in orphans/
        store.quarantine(liveKey);
        StorageKey stray = ctx.bean(StorageKeys.class).next();
        byte[] chunk = Uploads.body(40, 7302);
        store.append(stray, ctx.bean(AttachmentKeys.class).active().id(), 0, 0, chunk, Sha256.ofBytes(chunk));
        store.quarantine(stray);
        assertThat(Uploads.quarantinedFileOf(ctx, liveKey)).exists();

        int deleted = check.purgeQuarantine(TestOwners.OWNER);

        assertThat(deleted).as("only the file that no row names is deleted").isEqualTo(1);
        assertThat(Uploads.quarantinedFileOf(ctx, stray)).doesNotExist();
        check.run(true);
        assertThat(Uploads.readAll(flow, actor, live, 1000)).as("the live attachment still reads after the purge and the check")
                .isEqualTo(body);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8014")
    @Test
    @DisplayName("a key that is missing is ARTIFACT_KEY_MISSING and stops the check; it is never reported as a damaged file")
    void aMissingKeyIsNotADamagedFile(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String id = Uploads.upload(flow, actor, Uploads.body(300, 7601), 100).attachmentId();
        AttachmentProperties real = s.bean(AttachmentProperties.class);
        Path noKeys = TestTrees.create("ledger-no-keys-");
        try {
            AttachmentProperties lost = AttachmentSettings.properties(real.directory(), noKeys, real.activeKeyId());
            AttachmentKeys.UploadPlaces noUploads = List::of;
            AttachmentStore withoutKeys;
            try (AnnotationConfigApplicationContext parts = TestBeans.context(List.of(lost, ServiceAccounts.DEFAULT,
                    new SecureRandom(), noUploads), TestBeans.ATTACHMENT_FILES)) {
                withoutKeys = AttachmentStore.create(lost, parts.getBean(PrivateFiles.class), parts.getBean(AttachmentKeys.class),
                        parts.getBean(SegmentCipher.class));
            }
            AttachmentCheck check = TestBeans.assemble(AttachmentCheck.class, List.of(
                    s.bean(AttachmentMaintenanceService.class), withoutKeys, lost, ctx.bean(Clock.class),
                    s.bean(AttachmentLocations.class)));

            assertThatThrownBy(() -> check.run(false)).isInstanceOfSatisfying(InfrastructureException.class,
                    failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING));
        } finally {
            TestTrees.delete(noKeys);
        }
        assertThat(s.bean(AttachmentCheck.class).run(false).damaged()).as("with its keys the same attachment is not damaged")
                .doesNotContain(id);
    }
}
