// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.archfixture.BadCode;
import org.veridger.archfixture.BadSpringCode;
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
        Map<ArchRule, List<Class<?>>> refused = Map.ofEntries(
                Map.entry(ArchitectureRules.noProcessExecution(),
                        List.of(BadCode.Run.class, BadCode.ExecTwoArg.class, BadCode.ExecThreeArg.class)),
                Map.entry(ArchitectureRules.noStandardStreamsAndOtherLoggers(),
                        List.of(BadCode.Shout.class, BadCode.Trace.class, BadCode.TraceReference.class)),
                Map.entry(ArchitectureRules.noAmbientTime(),
                        List.of(BadCode.AmbientNow.class, BadCode.AmbientLocal.class, BadCode.AmbientOffset.class,
                                BadCode.DefaultZone.class, BadCode.DefaultTimeZone.class, BadCode.OldDate.class, BadCode.Millis.class)),
                Map.entry(ArchitectureRules.noThreadLocalAndNoMutableStatics(), List.of(BadCode.Local.class)),
                Map.entry(ArchitectureRules.noVirtualThreads(), List.of(BadCode.Virtual.class, BadCode.VirtualPool.class,
                        BadSpringCode.VirtualExecutor.class, BadSpringCode.VirtualSwitch.class)),
                Map.entry(ArchitectureRules.staticFieldsAreFinal(), List.of(BadCode.MutableCounter.class)),
                Map.entry(ArchitectureRules.noLombok(), List.of(BadCode.NeedsLombok.class)),
                // the class whose own fields say what separates the parts of a path here
                Map.entry(ArchitectureRules.noOperatingSystemDetection(), List.of(File.class)),
                Map.entry(ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly(),
                        List.of(BadCode.AsksForViews.class, BadCode.WritesAMode.class, BadCode.ReadsPermissions.class)),
                Map.entry(ArchitectureRules.mainPinsTheJvmZone(), List.of(BadCode.HostZoneProgram.class)),
                Map.entry(ArchitectureRules.noOwnJsonMapper(), List.of(BadSpringCode.BuiltMapper.class,
                        BadSpringCode.SharedMapper.class, BadSpringCode.NewMapper.class, BadSpringCode.MapperReference.class)),
                Map.entry(ArchitectureRules.noOwnJdbcPlumbing(), List.of(BadSpringCode.OwnClient.class,
                        BadSpringCode.OwnManager.class, BadSpringCode.OwnTemplate.class)),
                Map.entry(ArchitectureRules.transactionalOnlyOnServiceClasses(), List.of(BadSpringCode.TransactionalClass.class)),
                Map.entry(ArchitectureRules.transactionalOnlyOnServiceMethods(), List.of(BadSpringCode.TransactionalMethod.class)));
        refused.forEach((rule, samples) -> assertThat(samples).allSatisfy(sample -> assertThat(
                rule.evaluate(ArchitectureRules.classesOf(sample)).hasViolation())
                .as("%s refuses %s", rule.getDescription(), sample.getSimpleName()).isTrue()));
        Map<ArchRule, Class<?>> allowed = Map.of(ArchitectureRules.noAmbientTime(), BadCode.ClockNow.class,
                ArchitectureRules.mainPinsTheJvmZone(), BadCode.UtcProgram.class,
                ArchitectureRules.noOwnJsonMapper(), BadSpringCode.GoodMapper.class,
                ArchitectureRules.noOwnJdbcPlumbing(), BadSpringCode.GoodPlumbing.class,
                ArchitectureRules.transactionalOnlyOnServiceClasses(), BadSpringCode.GoodService.class,
                ArchitectureRules.transactionalOnlyOnServiceMethods(), BadSpringCode.GoodService.class);
        // with a plain class beside the sample: a rule that leaves the sample out would else have nothing to look at
        allowed.forEach((rule, sample) -> assertThat(rule.evaluate(ArchitectureRules.classesOf(sample, BadCode.ClockNow.class))
                .hasViolation())
                .as("%s allows %s", rule.getDescription(), sample.getSimpleName()).isFalse());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7991")
    @Test
    @DisplayName("a bean with two constructors is found as a component, as what a bean method makes behind an interface and as what a factory makes for it, also when the factory answers an object of no type, is an object itself or fills a field; a class that is no bean may have two")
    void aBeanWithTwoConstructorsIsFoundBehindAnInterface() {
        JavaClasses all = ArchitectureRules.classesOf(BadSpringCode.TwoWays.class, BadSpringCode.Port.class,
                BadSpringCode.MadeInTheMethod.class, BadSpringCode.MadeByAFactory.class, BadSpringCode.MadeAsAnObject.class,
                BadSpringCode.MadeForAField.class, BadSpringCode.MadeByAnObject.class, BadSpringCode.PortFactory.class,
                BadSpringCode.GoodPort.class, BadSpringCode.NoBean.class, BadSpringCode.Ports.class);

        List<String> found = ArchitectureRules.beansHaveOneConstructor(all).evaluate(all).getFailureReport().getDetails();
        assertThat(all.stream().filter(type -> found.stream().anyMatch(place -> place.contains("<" + type.getName() + ">")))
                .map(JavaClass::getSimpleName)).containsExactlyInAnyOrder("TwoWays", "MadeInTheMethod", "MadeByAFactory",
                        "MadeAsAnObject", "MadeForAField", "MadeByAnObject");
    }
}
