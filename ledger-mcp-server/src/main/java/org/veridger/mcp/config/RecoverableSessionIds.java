// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerStdioDisabledCondition;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.domain.value.Sha256;

/**
 * The session IDs that a server can recognise again after it lost the session: the ID of the SDK session with an HMAC tag over it,
 * over the principal it was issued to and over the OAuth token family of that request, so only that family recovers it. The key comes from the static agent token, so it survives a restart; a server without
 * the token has a key of its own run only.
 */
@Component
@Conditional({McpServerStdioDisabledCondition.class, McpServerAutoConfiguration.EnabledStreamableServerCondition.class})
public final class RecoverableSessionIds {

    private static final String SESSION_MAC_ALGORITHM = "HmacSHA256";
    private static final String SESSION_MAC_DOMAIN = "veridger:mcp-session-recovery:v1:";
    private static final int SESSION_MAC_TAG_BYTES = 16;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final SecretKeySpec sessionMacKey;

    public RecoverableSessionIds(LedgerMcpProperties mcpProperties,
            @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.sessionMacKey = deriveSessionMacKey(mcpProperties.token(), random);
    }

    /** The session ID to issue to the principal of this token family for the session of this ID. */
    String sign(String rawSessionId, String principalSessionKey, String familyId) {
        byte[] tag = computeSessionTag(rawSessionId, principalSessionKey, familyId);
        return rawSessionId + "." + URL_ENCODER.encodeToString(tag);
    }

    /** Whether this server, or one with the same token, issued the session ID to the principal of this token family. */
    boolean verify(String sessionId, String principalSessionKey, String familyId) {
        if (!isValidRecoverableSessionId(sessionId)) {
            return false;
        }
        int dot = sessionId.lastIndexOf('.');
        if (dot <= 0 || dot >= sessionId.length() - 1) {
            return false;
        }
        String rawId = sessionId.substring(0, dot);
        String encodedTag = sessionId.substring(dot + 1);
        String expectedEncodedTag = URL_ENCODER.encodeToString(computeSessionTag(rawId, principalSessionKey, familyId));
        return MessageDigest.isEqual(
                expectedEncodedTag.getBytes(StandardCharsets.UTF_8),
                encodedTag.getBytes(StandardCharsets.UTF_8));
    }

    private static SecretKeySpec deriveSessionMacKey(@Nullable String secret, SecureRandom random) {
        if (secret == null || secret.isBlank()) {
            byte[] ephemeralKey = new byte[32];
            random.nextBytes(ephemeralKey);
            return new SecretKeySpec(ephemeralKey, SESSION_MAC_ALGORITHM);
        }
        byte[] keyBytes = HexFormat.of().parseHex(Sha256.ofText(SESSION_MAC_DOMAIN + secret).hex());
        return new SecretKeySpec(keyBytes, SESSION_MAC_ALGORITHM);
    }

    private byte[] computeSessionTag(String rawSessionId, String principalSessionKey, String familyId) {
        try {
            Mac mac = Mac.getInstance(SESSION_MAC_ALGORITHM);
            mac.init(sessionMacKey);
            byte[] full = mac.doFinal((rawSessionId + "\0" + principalSessionKey + "\0" + familyId)
                    .getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(full, SESSION_MAC_TAG_BYTES);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 unavailable", unavailable);
        }
    }

    private static boolean isValidRecoverableSessionId(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isEmpty() || sessionId.length() > 128) {
            return false;
        }
        for (int i = 0; i < sessionId.length(); i++) {
            char ch = sessionId.charAt(i);
            if (ch < 0x21 || ch > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
