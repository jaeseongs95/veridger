// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.apptest.ClonedLedgerInfrastructure;
import org.veridger.apptest.LedgerTestCategories;
import org.veridger.apptest.LedgerTestSettings;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * A service test class that counts all attachments there are: what {@link AttachmentContext} is, with small limits, and without
 * any attachment, open upload or file before each test ({@link EmptiedAttachments}). The classes share one context, so they are
 * written for the same limits: a file of 2 KiB, open uploads of 3 KiB and 2 for each author, and 4 KiB for what is kept and open
 * together.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(classes = TestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG, LedgerTestSettings.NO_JMX,
                "ledger.attachments.max-file-bytes=2KB", "ledger.attachments.staging-budget-bytes=3KB",
                "ledger.attachments.max-open-per-owner=2", "ledger.attachments.attachment-budget-bytes=4KB"})
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, AttachmentDirectories.class})
@Import({ClonedLedgerInfrastructure.class, LedgerTestCategories.class})
@ExtendWith({ScenarioExtension.class, EmptiedAttachments.class})
public @interface EmptiedAttachmentContext {
}
