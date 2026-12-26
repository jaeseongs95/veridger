// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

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
}
