// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.AdminCode;

/** PSK-DOM-01: the passkey codes of {@link AdminCode} and their messages in the two languages. */
class PasskeyCodesTest {

    private static Properties bundle(String resource) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = AdminCode.class.getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @Test
    @DisplayName("PSK-DOM-01: AdminCode has nine PASSKEY_ codes, PASSKEY_ALREADY_REGISTERED among them, and each has an English and a Korean message that differ")
    void nineCodesWithTheirMessagesInBothLanguages() throws IOException {
        List<AdminCode> passkeyCodes = Arrays.stream(AdminCode.values()).filter(code -> code.name().startsWith("PASSKEY_"))
                .toList();
        Properties english = bundle("/messages/ledger-errors.properties");
        Properties korean = bundle("/messages/ledger-errors_ko.properties");

        assertThat(passkeyCodes).extracting(AdminCode::name).containsExactlyInAnyOrder("PASSKEY_APPROVAL_REQUIRED",
                "PASSKEY_APPROVAL_INVALID", "PASSKEY_NONE_REGISTERED", "PASSKEY_CODE_INVALID", "PASSKEY_HOST_MISMATCH",
                "PASSKEY_HTTPS_REQUIRED", "PASSKEY_ASSERTION_INVALID", "PASSKEY_LAST_KEY", "PASSKEY_ALREADY_REGISTERED");
        for (AdminCode code : passkeyCodes) {
            String inEnglish = english.getProperty(code.messageKey());
            String inKorean = korean.getProperty(code.messageKey());
            assertThat(inEnglish).as("English message of %s", code).isNotBlank();
            assertThat(inKorean).as("Korean message of %s", code).isNotBlank().isNotEqualTo(inEnglish);
            assertThat(inKorean.chars().anyMatch(c -> c >= 0xAC00 && c <= 0xD7A3)).as("Korean letters in %s", code).isTrue();
        }
    }
}
