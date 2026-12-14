// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds the limits of the bulk upload of test results. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TestIngestProperties.class)
public class TestIngestConfiguration {
}
