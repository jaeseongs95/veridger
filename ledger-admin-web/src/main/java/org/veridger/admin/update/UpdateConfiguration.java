// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.release.ChecksumVerifier;

/**
 * Exposes the Spring-free {@link ChecksumVerifier} from {@code ledger-release} as a bean for {@link UpdateService}.
 * {@link ChecksumVerifier} always constructs its own pinned release-signature verifier so no other bean can replace
 * the trusted release signing key.
 */
@Configuration(proxyBeanMethods = false)
public class UpdateConfiguration {

    @Bean
    ChecksumVerifier checksumVerifier() {
        return new ChecksumVerifier();
    }
}
