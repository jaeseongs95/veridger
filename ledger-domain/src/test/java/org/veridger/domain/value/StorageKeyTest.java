// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** The key of a stored attachment file. */
class StorageKeyTest {

    private static final String VALID_HEX = "0123456789abcdef0123456789abcdef";

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.value.PageCursorAndStorageKeyTest.storageKeyContractsAndBoundaries()")
    @DisplayName("DOM-SK-01 StorageKey validates 32 lower-case hex, extracts 2-char folder, and hides key in toString")
    void storageKeyContractsAndBoundaries() {
        StorageKey key = StorageKey.of(VALID_HEX);
        assertThat(key.hex()).isEqualTo(VALID_HEX);
        assertThat(key.folder()).isEqualTo("01");
        assertThat(key.toString()).isEqualTo("StorageKey[hidden]");
        assertThat(StorageKey.isFormat(VALID_HEX)).isTrue();
        assertThat(StorageKey.isFormat(null)).isFalse();
        assertThat(StorageKey.isFormat("0123456789abcdef0123456789abcde")).isFalse();
        assertThat(StorageKey.isFormat("0123456789abcdef0123456789abcdef0")).isFalse();
        assertThat(StorageKey.isFormat("0123456789ABCDEF0123456789abcdef")).isFalse();
        assertThat(StorageKey.isFormat("0123456789abcdef0123456789abcdeg")).isFalse();

        assertThatThrownBy(() -> StorageKey.of(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageKey.of("short")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageKey.of("0123456789ABCDEF0123456789ABCDEF")).isInstanceOf(IllegalArgumentException.class);
    }
}
