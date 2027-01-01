// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/**
 * The rules of the principles of Spring over the test code of every module: every source set but main. The build compiles them
 * before this test runs. The planted samples that a rule test checks a rule on are the input of those tests, not code of the
 * ledger; they live in the fixture packages and are left out here.
 */
@VeridgerKind("UNIT")
class TestSpringRulesTest {

    private static final List<String> SAMPLE_PACKAGES = List.of("org.veridger.principlefixture", "org.veridger.archfixture");

    private record SourceSet(Path module, String name) {

        Path sources() {
            return module.resolve("src").resolve(name).resolve("java");
        }

        Path classes() {
            return module.resolve("build/classes/java").resolve(name);
        }
    }

    private static List<SourceSet> sourceSets() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<SourceSet> sets = new ArrayList<>();
        for (String module : SqlRulesTest.parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")))) {
            Path sources = root.resolve(module).resolve("src");
            if (Files.isDirectory(sources)) {
                try (Stream<Path> found = Files.list(sources)) {
                    found.filter(set -> Files.isDirectory(set.resolve("java")))
                            .forEach(set -> sets.add(new SourceSet(root.resolve(module), set.getFileName().toString())));
                }
            }
        }
        return sets;
    }

    /** The compiled classes, read and filtered once, when the first test asks for them. */
    private static final class Compiled {

        /** Every class of the ledger, main and test code, for the rules need to know which types are beans. */
        private static final JavaClasses EVERYTHING = everything();
        private static final JavaClasses TEST_CODE =
                EVERYTHING.that(DescribedPredicate.describe("are test code", ArchitectureRules::isTestCode));

        private static JavaClasses everything() {
            try {
                return ArchitectureRules.compiledClasses(sourceSets().stream().map(SourceSet::classes).sorted().toList());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }

    /** What each rule found in all the test code; both tests of a rule read it, whichever runs first. */
    private static final Map<String, List<String>> FOUND = new ConcurrentHashMap<>();

    private static List<String> found(String principle, ArchRule rule) {
        return FOUND.computeIfAbsent(principle,
                _ -> List.copyOf(rule.evaluate(Compiled.TEST_CODE).getFailureReport().getDetails()));
    }

    /** Whether the code that the violation names first, which is the code that breaks the rule, is a planted sample. */
    private static boolean isInSample(String violation) {
        String origin = violation.substring(violation.indexOf('<') + 1);
        return SAMPLE_PACKAGES.stream().anyMatch(origin::startsWith);
    }

    static Stream<Arguments> rules() {
        JavaClasses all = Compiled.EVERYTHING;
        return Stream.of(
                Arguments.of("IoC: tests assemble no beans", ArchitectureRules.testsAssembleNoBeans(all)),
                Arguments.of("IoC: beans make no collaborators", ArchitectureRules.beansDoNotMakeTheirCollaborators(all)),
                Arguments.of("IoC: beans look nothing up", ArchitectureRules.beansDoNotLookUpBeans(all)),
                Arguments.of("IoC: beans have one constructor", ArchitectureRules.beansHaveOneConstructor(all)),
                Arguments.of("AOP: no self call skips a transaction", ArchitectureRules.transactionsAreNotBypassedBySelfCalls()),
                Arguments.of("AOP: tests commit through the shared tools", ArchitectureRules.testsCommitThroughTheSharedTools()),
                Arguments.of("PSA: tests call HTTP and JDBC through the shared tools",
                        ArchitectureRules.testsUseNoClientOfTheirOwn("org.veridger.application..", "org.veridger.admin..",
                                "org.veridger.mcp..", "org.veridger.principlefixture..")),
                Arguments.of("PSA: beans start no threads", ArchitectureRules.beansStartNoThreads(all)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8822")
    @ParameterizedTest(name = "{0}")
    @MethodSource("rules")
    @DisplayName("the rule of the principles of Spring holds in the test code of every module")
    void theRuleHoldsInTestCode(String principle, ArchRule rule) {
        assertThat(found(principle, rule).stream().filter(violation -> !isInSample(violation)))
                .as(rule.getDescription()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8823")
    @ParameterizedTest(name = "{0}")
    @MethodSource("rules")
    @DisplayName("the rule reads the test code: it finds the planted sample that breaks it and nothing else")
    void theRuleFindsThePlantedSample(String principle, ArchRule rule) {
        assertThat(found(principle, rule)).isNotEmpty()
                .allMatch(violation -> SAMPLE_PACKAGES.stream().anyMatch(violation::contains));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8824")
    @Test
    @DisplayName("no test code of a module that uses Spring retries or polls with a sleep of its own")
    void testsOfSpringModulesMakeNoWaitByHand() throws IOException {
        List<SourceSet> sets = sourceSets();
        List<Path> spring = new ArrayList<>();
        for (SourceSet set : sets) {
            if ("main".equals(set.name()) && usesSpring(set.sources())) {
                sets.stream().filter(other -> other.module().equals(set.module()) && !"main".equals(other.name()))
                        .forEach(other -> spring.add(other.sources()));
            }
        }

        assertThat(spring).as("the test source sets of the modules that use Spring").hasSizeGreaterThan(10);
        assertThat(spring.stream().flatMap(sources -> PrincipleRules.handMadeWaits(sources).stream())).isEmpty();
    }

    private static boolean usesSpring(Path sources) throws IOException {
        for (Path file : SourceRules.javaFiles(sources)) {
            if (Files.readString(file).contains("\nimport org.springframework.")) {
                return true;
            }
        }
        return false;
    }
}
