// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.archfixture.BadCode;
import org.veridger.archfixture.Side;
import org.veridger.archfixture.SwitchOverEnum;

/** The architecture rules themselves: a rule that finds nothing in bad code lets every module pass. */
@VeridgerKind("UNIT")
class ArchitectureRulesTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2124")
    void negativeControl_theModelRuleSkipsGeneratedClassesButRefusesAHandWrittenPlainClass() {
        JavaClasses fixture = ArchitectureRules.classesWithTests("org.veridger.archfixture");
        assertThat(Stream.of(Side.values()).map(SwitchOverEnum::new).map(SwitchOverEnum::sign))
                .as("the switch of the fixture covers the enum").containsExactly(-1, 1);
        assertThat(fixture.contain(SwitchOverEnum.class.getName() + "$1")).as("javac made the switch map").isTrue();

        String report = String.join("\n", ArchitectureRules.modelTypesAreRecordsEnumsOrInterfaces("org.veridger.archfixture")
                .evaluate(fixture).getFailureReport().getDetails());
        assertThat(report).as("the handwritten plain class is refused").contains(BadCode.class.getName());
        assertThat(report).as("the generated switch map and the records are not")
                .doesNotContain(SwitchOverEnum.class.getSimpleName());
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2136")
    void negativeControl_theRulesDetectBadCode() {
        // every sample is given to its rule alone, so one violation never stands in for another
        Map<ArchRule, List<Class<?>>> refused = Map.of(
                ArchitectureRules.noProcessExecution(),
                List.of(BadCode.Run.class, BadCode.ExecTwoArg.class, BadCode.ExecThreeArg.class),
                ArchitectureRules.noStandardStreamsAndOtherLoggers(),
                List.of(BadCode.Shout.class, BadCode.Trace.class, BadCode.TraceReference.class),
                ArchitectureRules.noAmbientTime(),
                List.of(BadCode.AmbientNow.class, BadCode.AmbientLocal.class, BadCode.AmbientOffset.class,
                        BadCode.DefaultZone.class, BadCode.DefaultTimeZone.class, BadCode.OldDate.class, BadCode.Millis.class),
                ArchitectureRules.noThreadLocalAndNoMutableStatics(), List.of(BadCode.Local.class),
                ArchitectureRules.noVirtualThreads(), List.of(BadCode.Virtual.class, BadCode.VirtualPool.class),
                ArchitectureRules.staticFieldsAreFinal(), List.of(BadCode.MutableCounter.class));
        refused.forEach((rule, samples) -> assertThat(samples).allSatisfy(sample -> assertThat(
                rule.evaluate(ArchitectureRules.classesOf(sample)).hasViolation())
                .as("%s refuses %s", rule.getDescription(), sample.getSimpleName()).isTrue()));
        assertThat(ArchitectureRules.noAmbientTime().evaluate(ArchitectureRules.classesOf(BadCode.ClockNow.class))
                .hasViolation()).as("the time of a clock is allowed").isFalse();
    }
}
