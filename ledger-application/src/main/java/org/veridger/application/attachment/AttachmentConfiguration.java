// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The settings records of the attachments and the store of the installation directory. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAttachments
@EnableConfigurationProperties({AttachmentProperties.class, AttachmentTransferProperties.class})
public class AttachmentConfiguration {

    @Bean
    AttachmentStore attachmentStore(AttachmentProperties properties, PrivateFiles files, AttachmentKeys keys, SegmentCipher cipher) {
        return AttachmentStore.create(properties, files, keys, cipher);
    }
}
