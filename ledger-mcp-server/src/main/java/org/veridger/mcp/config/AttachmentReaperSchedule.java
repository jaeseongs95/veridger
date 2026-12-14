// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentReaper;
import org.veridger.application.write.TestIngestReaper;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Runs the reaper of the attachments (the uploads that expired, the rows of the uploads that were finished) at
 * {@code ledger.attachments.reaper-interval}, with a fixed delay: the next run starts that long after the previous one ended, so two
 * runs never overlap. The uploaded test files that are due are purged on the same interval ({@code TestIngestReaper}). A failure
 * of one run is logged by the scheduler error handler ({@code SchedulingErrorConfiguration}) and the next run goes on as usual.
 *
 * <p>A {@code @Configuration} class and not a component for the reason given at {@code CodeRevisionPoller}: the interval is a duration
 * from a setting, which {@link SchedulingConfigurer} takes and a {@code @Scheduled} annotation does not.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAttachments
public class AttachmentReaperSchedule implements SchedulingConfigurer {

    private final AttachmentReaper reaper;
    private final TestIngestReaper testFiles;
    private final AttachmentProperties properties;

    public AttachmentReaperSchedule(AttachmentReaper reaper, TestIngestReaper testFiles, AttachmentProperties properties) {
        this.reaper = reaper;
        this.testFiles = testFiles;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(reaper::reap, properties.reaperInterval());
        registrar.addFixedDelayTask(testFiles::reap, properties.reaperInterval());
    }
}
