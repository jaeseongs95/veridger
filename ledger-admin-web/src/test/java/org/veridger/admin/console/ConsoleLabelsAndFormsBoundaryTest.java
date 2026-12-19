// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.admin.web.FormErrors;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;

/**
 * Boundary tests for {@link Labels} test-domain localization helpers, {@link CodesController.CodeForm}, {@link Links},
 * and {@link FlashKeys}.
 */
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
        messages.addMessage("tests.waiverKind." + TestWaiverKind.SKIP.name(), Locale.ENGLISH, "Skip");
        messages.addMessage("tests.waiverState." + TestWaiverState.REQUESTED.name(), Locale.ENGLISH, "Requested");

        ChoiceLists choices = new ChoiceLists(null, null) {
            @Override
            public List<org.veridger.application.read.CatalogService.CodeView> allCodes() {
                return List.of();
            }
        };
        return new Labels(messages, choices);
    }

    @Test
    @DisplayName("Labels localizes all test-management enums, blank inputs, unknown fallbacks, and test history states")
    void labelsCoversTestEnumsAndHistoryStates() {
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

        assertThat(labels.testWaiverKind(" ")).isEmpty();
        assertThat(labels.testWaiverKind(TestWaiverKind.SKIP.name())).isEqualTo("Skip");
        assertThat(labels.testWaiverKind("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testWaiverState(null)).isEmpty();
        assertThat(labels.testWaiverState(TestWaiverState.REQUESTED.name())).isEqualTo("Requested");
        assertThat(labels.testWaiverState("UNKNOWN")).isEqualTo("UNKNOWN");

        // historyState disambiguation for test_run and test_case (waiver vs case state)
        assertThat(labels.historyState("test_run", TestRunState.PUBLISHED.name())).isEqualTo("Published Run");
        assertThat(labels.historyState("test_case", TestWaiverState.REQUESTED.name())).isEqualTo("Requested");
        assertThat(labels.historyState("test_case", "ACTIVE")).isEqualTo("Active Case");
    }

    @Test
    @DisplayName("CodesController refuses to be made without its screen service, its pages or its form errors")
    void codesControllerRefusesAMissingCollaborator() {
        CodeScreens screens = mock(CodeScreens.class);
        Pages pages = new Pages(mock(SessionNames.class), new SafeMarkdown());
        FormErrors forms = new FormErrors();

        assertThatThrownBy(() -> new CodesController(null, pages, forms))
                .isInstanceOf(NullPointerException.class).hasMessage("screens");
        assertThatThrownBy(() -> new CodesController(screens, null, forms))
                .isInstanceOf(NullPointerException.class).hasMessage("pages");
        assertThatThrownBy(() -> new CodesController(screens, pages, null))
                .isInstanceOf(NullPointerException.class).hasMessage("forms");
    }

    @Test
    @DisplayName("CodesController.CodeForm without attribute columns keeps the attributes as they are, and FlashKeys handles null/empty/non-empty unchecked rules")
    void codeFormAndFlashKeysBoundaries() {
        CodesController.CodeForm form = new CodesController.CodeForm(
                CodeGroup.PROJECT_KIND, "WEB", "웹", "Web", null, null, 10,
                CodeState.ACTIVE, CodeDirection.CANONICAL, null, null, null);
        assertThat(form.atrb()).isNull();
        assertThat(form.attribute(1)).isNull();
        assertThat(form.command().attributes()).isNull();
        assertThat(form.confirmsImpact()).isFalse();

        RedirectAttributesModelMap flashNone = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashNone, List.of());
        assertThat(flashNone.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashNone.getFlashAttributes()).doesNotContainKey("flashWarningKey");

        RedirectAttributesModelMap flashEmpty = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashEmpty, List.of());
        assertThat(flashEmpty.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashEmpty.getFlashAttributes()).doesNotContainKey("flashWarningKey");

        RedirectAttributesModelMap flashWarn = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashWarn, List.of(new MissingRule("R-1", 2L, "Verify docs")));
        assertThat(flashWarn.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashWarn.getFlashAttributes().get("flashWarningKey")).isEqualTo("status.rulesUncheckedWarning");
    }
}
