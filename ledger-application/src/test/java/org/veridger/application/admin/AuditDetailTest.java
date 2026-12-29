// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AuditDetail.Pair;

/** What a person typed stands in the detail of an audit row as one value. */
@VeridgerKind("UNIT")
class AuditDetailTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8029")
    @Test
    @DisplayName("a typed value ends at its own closing quote: quotes, backslashes and line breaks in it do not start another pair")
    void aTypedValueStaysOneValue() {
        assertThat(AuditDetail.quoted("Release 1.0")).isEqualTo("\"Release 1.0\"");
        assertThat(AuditDetail.quoted("")).isEqualTo("\"\"");
        assertThat(AuditDetail.quoted("x\" new_name=\"y")).isEqualTo("\"x\\\" new_name=\\\"y\"");
        assertThat(AuditDetail.quoted("C:\\")).isEqualTo("\"C:\\\\\"");
        assertThat(AuditDetail.quoted("one\ntwo\u202E")).isEqualTo("\"one\\u000Atwo\\u202E\"");
        assertThat(AuditDetail.quoted("출시 🚀")).isEqualTo("\"출시 🚀\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8458")
    @Test
    @DisplayName("a stored detail is taken apart into its names and values: a quoted value is given as it was typed, a reason goes to the "
            + "end of the line, and a text that is no list of pairs stays whole")
    void aDetailIsTakenApart() {
        String typed = "x\" new_name=\"y\none";

        assertThat(AuditDetail.pairs("client_name=" + AuditDetail.quoted(typed) + " redirects=2"))
                .containsExactly(new Pair("client_name", typed), new Pair("redirects", "2"));
        assertThat(AuditDetail.pairs("scope=read reason=it was active=false all along"))
                .containsExactly(new Pair("scope", "read"), new Pair("reason", "it was active=false all along"));
        assertThat(AuditDetail.pairs("label=\"cut off by the len")).containsExactly(new Pair("label", "cut off by the len"));
        for (String whole : List.of("issued", "revoked by the owner", "label=\"a\"b")) {
            assertThat(AuditDetail.pairs(whole)).containsExactly(new Pair("", whole));
        }
        assertThat(AuditDetail.pairs(null)).isEmpty();
    }
}
