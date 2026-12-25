// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.nio.file.Files;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.client.attachment.CiUploadClient;
import org.veridger.testformat.IngestLimits;
import tools.jackson.databind.json.JsonMapper;

/** The scan of the sources with the limits of the product. */
@Configuration(proxyBeanMethods = false)
class ScanConfiguration {

    @Bean
    SourceFiles sourceFiles() {
        return new SourceFiles(TestFileSet.MAX_FILES, Files::list);
    }

    @Bean
    LanguageDiscovery languageDiscovery() {
        return new LanguageDiscovery(LanguageDiscovery.RUN_TIME, LanguageDiscovery.Tool::commands);
    }

    @Bean
    TestsScanCommand testsScanCommand(CiUploadClient ciClient, JsonMapper json, LanguageDiscovery discovery, SourceFiles sources) {
        return new TestsScanCommand(ciClient, json, IngestLimits.MAX_CASES, discovery, sources);
    }
}
