// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** The settings records of the attachments. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAttachments
@EnableConfigurationProperties({AttachmentProperties.class, AttachmentTransferProperties.class})
public class AttachmentConfiguration {
}
