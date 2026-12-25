// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.model.ProjectAttrInput;

/**
 * Boundary tests for {@link AttributeArguments#parse(List)} including null entries, malformed pairs, and clearing syntax.
 */
@VeridgerKind("UNIT")
class AttributeArgumentsBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6380")
    @Test
    @DisplayName("AttributeArguments rejects null element and missing equals sign, and parses multi-valued and clearing entries")
    void parsesAndRejectsNullAndMalformedEntries() {
        assertThat(AttributeArguments.parse(null)).isEmpty();

        assertThatThrownBy(() -> AttributeArguments.parse(Collections.singletonList(null)))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        assertThatThrownBy(() -> AttributeArguments.parse(List.of("=value")))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        List<ProjectAttrInput> parsed = AttributeArguments.parse(List.of("kind=WEB, API", "note="));
        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).attr()).isEqualTo("kind");
        assertThat(parsed.get(0).values()).containsExactly("WEB", "API");
        assertThat(parsed.get(1).attr()).isEqualTo("note");
        assertThat(parsed.get(1).values()).isEmpty();
    }
}
