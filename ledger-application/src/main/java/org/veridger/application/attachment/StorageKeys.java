// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.security.SecureRandom;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.domain.value.StorageKey;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** The one maker of storage keys: 128 random bits from the secure random source, as 32 lower-case hex characters. */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class StorageKeys {

    private static final int BYTES = 16;

    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    /** A new storage key; nothing of the file is in it. */
    public StorageKey next() {
        byte[] bytes = new byte[BYTES];
        random.nextBytes(bytes);
        return StorageKey.of(HexFormat.of().formatHex(bytes));
    }
}
