// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.Wire;

/** The settings of the resident program that another program relies on. */
@VeridgerKind("UNIT")
class ResidentSettingsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d6-3")
    @Test
    @DisplayName("the resident program answers as many requests at once as the program that hands on the messages of an agent sends")
    void answersAsManyRequestsAtOnceAsAreSent() throws IOException {
        Properties settings = new Properties();
        try (InputStream in = Objects.requireNonNull(getClass().getResourceAsStream("/application.properties"))) {
            settings.load(in);
        }

        assertThat(settings.getProperty("server.tomcat.threads.max")).isEqualTo(Integer.toString(Wire.REQUESTS_AT_ONCE));
    }
}
