// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.console.OAuthUiProperties;

/** OAW-05: the menu asks {@link Ui#oauth()}, which is true only in console mode with the OAuth switch on. */
class UiOAuthMenuTest {

    private static final LedgerSourceProperties SOURCE = new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY);

    @Test
    @DisplayName("OAW-05: Ui.oauth() is true only in console mode with ledger.admin.oauth.enabled=true; off, or in setup mode "
            + "(even with the switch on) it is false")
    void oaw05_menuEntryOnlyWhenConsoleAndEnabled() {
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(true)).oauth()).isTrue();
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(false)).oauth()).isFalse();
        assertThat(new Ui(AdminMode.SETUP, SOURCE, settings(true)).oauth()).isFalse();
    }

    private static OAuthUiProperties settings(boolean enabled) {
        return new OAuthUiProperties(enabled, "http://127.0.0.1:8765/mcp");
    }
}
