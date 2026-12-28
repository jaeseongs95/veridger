// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.nio.file.Files;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.client.ClientProcessConfiguration;
import org.veridger.client.attachment.CiUploadClient;
import tools.jackson.databind.json.JsonMapper;

/** The scan of the sources as the product runs it. */
@Configuration(proxyBeanMethods = false)
@Import({ ClientProcessConfiguration.class, CiUploadClient.class })
class ScanConfiguration {

    @Bean
    SourceFiles sourceFiles() {
        return new SourceFiles(Files::list);
    }

    @Bean
    LanguageDiscovery languageDiscovery() {
        return new LanguageDiscovery(LanguageDiscovery.RUN_TIME, LanguageDiscovery.Tool::commands);
    }

    @Bean
    TestsScanCommand testsScanCommand(CiUploadClient ciClient, JsonMapper json, LanguageDiscovery discovery, SourceFiles sources) {
        return new TestsScanCommand(ciClient, json, discovery, sources);
    }
}
