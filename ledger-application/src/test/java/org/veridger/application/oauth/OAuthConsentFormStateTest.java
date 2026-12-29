// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthConsentScreens.ConsentFormState;

/** What the consent page reads of the kept form to show and open the group of each project. */
@VeridgerKind("UNIT")
class OAuthConsentFormStateTest {

    private static ConsentFormState holding(Set<String> projectScopes) {
        return new ConsentFormState("oc_1", "http://127.0.0.1:1/cb", "code", "st", "c", "S256", "r", "mcp:tools",
                "oauth:agent", projectScopes, "", "");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0859")
    @Test
    @DisplayName("ODX-01: the number of permissions chosen in a project counts only the scopes of that project, never "
            + "those of a project whose code starts with the same letters; a project with none counts 0")
    void odx01_chosenPermissionsArePerProject() {
        ConsentFormState form = holding(Set.of("ADM:issue_create", "ADM:verify", "ADM2:issue_create", "OPS:task_update"));

        assertThat(form.chosenIn("ADM")).isEqualTo(2L);
        assertThat(form.chosenIn("ADM2")).isEqualTo(1L);
        assertThat(form.chosenIn("OPS")).isEqualTo(1L);
        assertThat(form.chosenIn("AD")).isZero();
        assertThat(form.chosenIn("NEW")).isZero();
        assertThat(holding(Set.of()).chosenIn("ADM")).isZero();
        assertThat(form.hasProjectScope("ADM", "verify")).isTrue();
    }
}
