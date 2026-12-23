// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.PreparedKeys;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.mcp.oauth.ConditionalOnOAuth;

/**
 * Prepares the owner-only OAuth Ed25519 signing key directory outside any transaction ({@code ARC-PRN-05}) at server
 * startup, then reconciles {@code oauth_signing_key} metadata in one serialized database transaction.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnOAuth
@NullMarked
public class OAuthKeyStartConfiguration implements ApplicationRunner {

    private final OAuthKeyStore keyStore;
    private final OAuthKeyBootstrapService bootstrap;
    private final Path keyDirectory;

    public OAuthKeyStartConfiguration(OAuthKeyStore keyStore, OAuthKeyBootstrapService bootstrap,
            LedgerMcpProperties properties) {
        this.keyStore = keyStore;
        this.bootstrap = bootstrap;
        // the validation of the settings refuses OAuth without a key directory
        this.keyDirectory = Objects.requireNonNull(properties.oauth().keyDirectory(), "ledger.mcp.oauth.key-directory");
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean rotateRequested = bootstrap.hasPendingRotationRequest();
        PreparedKeys prepared = keyStore.prepareOnDisk(keyDirectory, bootstrap.retiredKeyIds(), rotateRequested);
        OAuthSigningKey active = bootstrap.reconcileDatabase(prepared.keys(), prepared.newlyGeneratedKeyId());
        keyStore.selectActiveKey(active.keyId());
    }
}
