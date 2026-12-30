// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;

/** Boundary tests for {@link CodesController.CodeForm} and {@link FlashKeys}. */
@VeridgerKind("UNIT")
class ConsoleLabelsAndFormsBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7302")
    @Test
    @DisplayName("CodesController.CodeForm without attribute columns keeps the attributes as they are, and FlashKeys handles null/empty/non-empty unchecked rules")
    void codeFormAndFlashKeysBoundaries() {
        CodesController.CodeForm form = new CodesController.CodeForm(
                CodeGroup.PROJECT_KIND, "WEB", "웹", "Web", null, null, 10,
                CodeState.ACTIVE, CodeDirection.CANONICAL, null, null, null, null);
        assertThat(form.attribute(1)).isNull();
        assertThat(form.command().attributes()).isNull();
        assertThat(form.confirmsImpact()).isFalse();

        RedirectAttributesModelMap flashNone = new RedirectAttributesModelMap();
        assertThat(FlashKeys.afterOwnerStatusChange(flashNone, List.of(), "/issues/{id}"))
                .isEqualTo("redirect:/issues/{id}");
        assertThat(flashNone.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashNone.getFlashAttributes()).doesNotContainKey("flashWarningKey");

        RedirectAttributesModelMap flashWarn = new RedirectAttributesModelMap();
        assertThat(FlashKeys.afterOwnerStatusChange(flashWarn,
                List.of(new MissingRule("R-1", 2L, "Verify docs"), new MissingRule("R-2", 1L, "Read first")),
                "/tasks/detail")).isEqualTo("redirect:/tasks/detail");
        assertThat(flashWarn.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashWarn.getFlashAttributes().get("flashWarningKey")).isEqualTo("status.rulesUncheckedWarning");
        assertThat(flashWarn.getFlashAttributes().get("flashWarningArgs"))
                .isEqualTo(new Object[] {2, "R-1 v2 (Verify docs), R-2 v1 (Read first)"});

        assertThat(FlashKeys.ruleAllProjectsToggled(true, List.of()).args()).containsExactly(0, "0");
        assertThat(FlashKeys.ruleAllProjectsToggled(false, List.of(new AffectedProjectRev("p1", 3L, "a"),
                new AffectedProjectRev("p2", 4L, "b"))).args()).containsExactly(2, "p1 (rev 3), p2 (rev 4)");
    }
}
