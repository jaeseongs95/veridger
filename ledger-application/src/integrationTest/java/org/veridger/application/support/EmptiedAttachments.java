// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;

/** Takes every attachment and upload out of the context before a test: the rows, the counters of the quota and the files. */
@NullMarked
final class EmptiedAttachments implements BeforeEachCallback {

    @Override
    public void beforeEach(ExtensionContext context) {
        LedgerAppContext ctx = new LedgerAppContext(SpringExtension.getApplicationContext(context));
        ctx.tx(() -> {
            for (String table : List.of("attachment_storage", "attachment_file", "upload_staging", "attachment")) {
                ctx.jdbc().sql("DELETE FROM " + table).update();
            }
            return ctx.jdbc().sql("UPDATE upload_quota_gate SET staging_bytes = 0, kept_bytes = 0 WHERE id = 1").update();
        });
        TestTrees.delete(ctx.bean(AttachmentProperties.class).directory());
        ctx.bean(AttachmentStore.class).prepare();
    }
}
