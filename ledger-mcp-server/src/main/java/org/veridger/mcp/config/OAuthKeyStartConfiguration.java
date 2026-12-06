// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.mcp.oauth.ConditionalOnOAuth;

/**
 * Prepares the owner-only OAuth Ed25519 signing key directory outside any transaction ({@code ARC-PRN-05}) at server
 * startup, then reconciles {@code oauth_signing_key} metadata in one serialized database transaction.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnOAuth
public class OAuthKeyStartConfiguration implements ApplicationRunner {

    private final OAuthKeyStore keyStore;
    private final OAuthKeyBootstrapService bootstrap;
    private final LedgerMcpProperties properties;

    public OAuthKeyStartConfiguration(OAuthKeyStore keyStore, OAuthKeyBootstrapService bootstrap,
            LedgerMcpProperties properties) {
        this.keyStore = keyStore;
        this.bootstrap = bootstrap;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<LoadedKey> diskKeys = keyStore.prepareOnDisk(properties.oauth().keyDirectory(),
                bootstrap.retiredKeyIds());
        OAuthSigningKey active = bootstrap.reconcileDatabase(diskKeys);
        keyStore.selectActiveKey(active.keyId());
    }
}
