// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class PasskeyPagesUnitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5814")
    @Test
    @DisplayName("PasskeyPages resolves success query flag from parameter map and raw query string")
    void passkeyPagesQueryFlagAndEnrollingModel() {
        PasskeyRelyingParty party = mock(PasskeyRelyingParty.class);
        when(party.rpId()).thenReturn("ledger.example");
        PasskeyPages pages = new PasskeyPages(party);
        var auth = new UsernamePasswordAuthenticationToken("owner", "n/a",
                List.of(new SimpleGrantedAuthority(OwnerAccounts.ENROLL_AUTHORITY)));

        MockHttpServletRequest bareFlag = new MockHttpServletRequest("GET", "/passkeys");
        bareFlag.setQueryString("tab=1&success");
        Map<String, Object> m1 = pages.model(List.of(), auth, bareFlag);
        assertThat(m1.get("registered")).isEqualTo(true);
        assertThat(m1.get("enrolling")).isEqualTo(true);
        assertThat(m1.get("registrationOpen")).isEqualTo(true);
        assertThat(m1.get("rpId")).isEqualTo("ledger.example");

        MockHttpServletRequest valuedFlag = new MockHttpServletRequest("GET", "/passkeys");
        valuedFlag.setQueryString("success=1&other=2");
        assertThat(pages.model(List.of(), auth, valuedFlag).get("registered")).isEqualTo(true);

        MockHttpServletRequest noFlag = new MockHttpServletRequest("GET", "/passkeys");
        noFlag.setQueryString("other=2&tab=3");
        assertThat(pages.model(List.of(), auth, noFlag).get("registered")).isEqualTo(false);

        MockHttpServletRequest emptyQs = new MockHttpServletRequest("GET", "/passkeys");
        emptyQs.setQueryString("");
        assertThat(pages.model(List.of(), auth, emptyQs).get("registered")).isEqualTo(false);

        MockHttpServletRequest paramMap = new MockHttpServletRequest("GET", "/passkeys");
        paramMap.setParameter("success", "");
        assertThat(pages.model(List.of(), auth, paramMap).get("registered")).isEqualTo(true);
    }
}
