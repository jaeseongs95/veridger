// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.hook.resident.ResidentAccountProperties;

/** The key store of the application: the folder and the account that the settings name. */
@Configuration(proxyBeanMethods = false)
class KeyStoreConfiguration {

    @Bean
    HostKeyStore hostKeyStore(KeyStoreProperties properties, ResidentAccountProperties account, KeyFileReader reader) {
        return new HostKeyStore(properties.folder(), account.userName(), reader);
    }

    /** The one reader of the key files; a {@code @Bean} method beside the store, which is its only user. */
    @Bean
    KeyFileReader keyFileReader() {
        return new KeyFileReader();
    }
}
