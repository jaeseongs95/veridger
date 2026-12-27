// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;

/**
 * Boundary tests for {@link Labels} test-domain localization helpers, {@link CodesController.CodeForm}, {@link Links},
 * and {@link FlashKeys}.
 */
@VeridgerKind("UNIT")
class ConsoleLabelsAndFormsBoundaryTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    /** Labels over English messages for one value of each test-management enum, with no codes. */
    private static Labels testLabels() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("tests.caseState.ACTIVE", Locale.ENGLISH, "Active Case");
        messages.addMessage("tests.priority." + TestCasePriority.P1.name(), Locale.ENGLISH, "P1 (Critical)");
        messages.addMessage("tests.planState.PUBLISHED", Locale.ENGLISH, "Published Plan");
        messages.addMessage("tests.runState." + TestRunState.PUBLISHED.name(), Locale.ENGLISH, "Published Run");
        messages.addMessage("tests.runSource." + TestRunSource.LOCAL.name(), Locale.ENGLISH, "Local");
        messages.addMessage("tests.outcome." + TestOutcome.PASS.name(), Locale.ENGLISH, "Pass");
        messages.addMessage("tests.standing." + TestStanding.MET.name(), Locale.ENGLISH, "Met");

        ChoiceLists choices = mock(ChoiceLists.class);
        when(choices.allCodes()).thenReturn(List.of());
        return new Labels(messages, choices);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7301")
    @Test
    @DisplayName("Labels localizes all test-management enums, blank inputs, and unknown fallbacks")
    void labelsCoversTestEnums() {
        Labels labels = testLabels();
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        assertThat(labels.testCaseState(null)).isEmpty();
        assertThat(labels.testCaseState("ACTIVE")).isEqualTo("Active Case");

        assertThat(labels.testCasePriority(null)).isEmpty();
        assertThat(labels.testCasePriority("   ")).isEmpty();
        assertThat(labels.testCasePriority(TestCasePriority.P1.name())).isEqualTo("P1 (Critical)");
        assertThat(labels.testCasePriority("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testPlanState("")).isEmpty();
        assertThat(labels.testPlanState("PUBLISHED")).isEqualTo("Published Plan");
        assertThat(labels.testPlanState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testRunState(null)).isEmpty();
        assertThat(labels.testRunState(TestRunState.PUBLISHED.name())).isEqualTo("Published Run");
        assertThat(labels.testRunState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testRunSource("")).isEmpty();
        assertThat(labels.testRunSource(TestRunSource.LOCAL.name())).isEqualTo("Local");
        assertThat(labels.testRunSource("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testOutcome(null)).isEmpty();
        assertThat(labels.testOutcome(TestOutcome.PASS.name())).isEqualTo("Pass");
        assertThat(labels.testOutcome("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testStanding("")).isEmpty();
        assertThat(labels.testStanding(TestStanding.MET.name())).isEqualTo("Met");
        assertThat(labels.testStanding("UNKNOWN")).isEqualTo("UNKNOWN");
    }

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
