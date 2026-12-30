// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.commandline.ProcessUser;

/** How the stores of the secret folders are made. */
@Configuration(proxyBeanMethods = false)
class SecretStoreConfiguration {

    /** A {@code @Bean} method because a store is made for a folder, which only the name of a secret says. */
    @Bean
    Function<SecretFolder, SecretStore> secretStores(SecretsProperties properties, ProcessUser processUser) {
        return folder -> new SecretStore(properties.directory().resolve(folder.directory()),
                properties.directory().getParent(), processUser, folder.readers());
    }
}
