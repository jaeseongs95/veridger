// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rules that hold in the main code of every module, whatever the module does. They are applied here once, to every module that
 * settings.gradle.kts includes, so a new module cannot be left out; what one module alone promises stays in the tests of that module.
 */
@VeridgerKind("UNIT")
class PrincipleRulesTest {

    private static final JavaClasses ALL_MAIN = ArchitectureRules.productionClasses("org.veridger");

    /** What a module may do in spite of a rule, with the reason. */
    private static final Map<String, Map<String, String>> ALLOWED = Map.of(
            PrincipleRules.OPTIONAL_STORED, Map.of("LedgerJdbcConfiguration.jdbcMappingContext",
                    "it overrides AbstractJdbcConfiguration.jdbcMappingContext of Spring Data JDBC, whose signature takes an "
                            + "Optional<NamingStrategy>; an override cannot change the type of a parameter"),
            PrincipleRules.NO_EMBEDDED_PROFILE, Map.of("PrincipleRules.java", "the rule itself names the text that it looks for"));

    /** The main sources of every module that has some. */
    private static List<Path> mainSources() throws IOException {
        List<Path> mainSources = modules().map(module -> module.resolve("src/main/java")).filter(Files::isDirectory).toList();
        assertThat(mainSources).as("the modules with main code")
                .contains(BuildScriptRulesTest.repoRoot().resolve("ledger-test-adapter/src/main/java"));
        return mainSources;
    }

    /** The folder of every module that settings.gradle.kts includes. */
    private static Stream<Path> modules() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        return SqlRulesTest.parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts"))).stream().map(root::resolve);
    }

    static Stream<PrincipleRules.Rule> principleRules() throws IOException {
        return PrincipleRules.all(ALL_MAIN, mainSources(), ALLOWED).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7901")
    @Test
    @DisplayName("the rules read the compiled class of every main source file, so a module that is missing in the dependencies of this module is found")
    void theClassesOfEveryModuleAreRead() throws IOException {
        List<String> unread = new ArrayList<>();
        for (Path sources : mainSources()) {
            for (Path file : SourceRules.javaFiles(sources)) {
                String type = file.getFileName().toString().replace(".java", "");
                String packageName = StreamSupport.stream(sources.relativize(file.getParent()).spliterator(), false)
                        .map(Path::toString).collect(Collectors.joining("."));
                if (!"package-info".equals(type) && !ALL_MAIN.contain(packageName + "." + type)) {
                    unread.add(file.toString());
                }
            }
        }
        assertThat(unread).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7890")
    @ParameterizedTest
    @MethodSource("principleRules")
    @DisplayName("the principle rule holds in the main code of every module")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7891")
    @Test
    @DisplayName("no module needs Lombok at run time or keeps state in a static field or a thread local")
    void noModuleKeepsStaticState() {
        ArchitectureRules.noLombok().check(ALL_MAIN);
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(ALL_MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7935")
    @Test
    @DisplayName("no program works on virtual threads: neither its code nor its settings start any")
    void noProgramWorksOnVirtualThreads() throws IOException {
        ArchitectureRules.noVirtualThreads().check(ALL_MAIN);

        List<Path> settings = new ArrayList<>();
        for (Path sources : mainSources()) {
            Path resources = sources.resolveSibling("resources");
            if (Files.isDirectory(resources)) {
                try (Stream<Path> files = Files.list(resources)) {
                    files.filter(file -> file.getFileName().toString().startsWith("application")).forEach(settings::add);
                }
            }
        }
        assertThat(settings).as("the settings of the two servers and the resident program").hasSizeGreaterThanOrEqualTo(3)
                .allSatisfy(file -> assertThat(file).content().doesNotContainPattern("virtual:|threads\\.virtual"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7936")
    @Test
    @DisplayName("no class, neither of the product nor of the tests or the build logic, is given its parts by @Autowired or @Inject")
    void partsComeThroughTheOneConstructor() throws IOException {
        Path[] sources = Stream.concat(modules(), Stream.of(BuildScriptRulesTest.repoRoot().resolve("build-logic")))
                .map(module -> module.resolve("src")).filter(Files::isDirectory).toArray(Path[]::new);

        assertThat(sources).as("the sources of the modules and of the build logic").hasSizeGreaterThan(20)
                .contains(BuildScriptRulesTest.repoRoot().resolve("build-logic/src"));
        assertThat(SourceRules.injectionAnnotations(sources)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7937")
    @Test
    @DisplayName("a class of the product that Spring makes a bean of has one constructor, also one that a bean method answers as an interface")
    void aBeanHasOneConstructor() {
        ArchitectureRules.beansHaveOneConstructor(ALL_MAIN).check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7992")
    @Test
    @DisplayName("@Transactional stands on a @Service or on a method of one, in every module")
    void onlyServicesOpenTransactions() {
        assertThat(ALL_MAIN.stream().filter(type -> type.isAnnotatedWith(Transactional.class))).as("the rule is not vacuous").isNotEmpty();
        ArchitectureRules.transactionalOnlyOnServiceClasses().check(ALL_MAIN);
        ArchitectureRules.transactionalOnlyOnServiceMethods().check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7993")
    @Test
    @DisplayName("no module makes a JsonMapper of its own: the one of Spring Boot is injected")
    void noModuleMakesAJsonMapper() {
        assertThat(ALL_MAIN.stream().filter(type -> type.getDirectDependenciesFromSelf().stream()
                .anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(JsonMapper.class)))).as("the rule is not vacuous").isNotEmpty();
        ArchitectureRules.noOwnJsonMapper().check(ALL_MAIN);
    }

    /** The packages of the three server modules, whose services the PSA rule reads. */
    private static final String[] SERVER_PACKAGES = {"org.veridger.application..", "org.veridger.admin..", "org.veridger.mcp.."};

    static Stream<Arguments> springPrincipleRules() {
        return Stream.of(
                Arguments.of("IoC: beans are made by the container", ArchitectureRules.beansAreMadeByTheContainerOnly(ALL_MAIN)),
                Arguments.of("IoC: beans make no collaborators", ArchitectureRules.beansDoNotMakeTheirCollaborators(ALL_MAIN)),
                Arguments.of("IoC: beans look nothing up", ArchitectureRules.beansDoNotLookUpBeans(ALL_MAIN)),
                Arguments.of("AOP: no self call skips a transaction", ArchitectureRules.transactionsAreNotBypassedBySelfCalls()),
                Arguments.of("AOP: no commit by hand", ArchitectureRules.noHandMadeCommit()),
                Arguments.of("PSA: services are bound to no HTTP client and no JDBC",
                        ArchitectureRules.servicesAreNotBoundToHttpOrJdbc(SERVER_PACKAGES)),
                Arguments.of("PSA: beans start no threads", ArchitectureRules.beansStartNoThreads(ALL_MAIN)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWI09")
    @ParameterizedTest(name = "{0}")
    @MethodSource("springPrincipleRules")
    @DisplayName("the rule of the principles of Spring holds in the main code of every module")
    void theSpringPrincipleRuleHolds(String principle, ArchRule rule) {
        rule.check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWI10")
    @Test
    @DisplayName("the rules of the principles of Spring have something to read: beans, transactions and the server packages")
    void theSpringPrincipleRulesAreNotVacuous() {
        assertThat(ArchitectureRules.beanTypes(ALL_MAIN).stream().filter(type -> type.getName().startsWith("org.veridger.")))
                .as("the beans of the product").hasSizeGreaterThan(100);
        assertThat(ALL_MAIN.stream().flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(Transactional.class))).as("transactional methods").isNotEmpty();
        for (String serverPackage : SERVER_PACKAGES) {
            String prefix = serverPackage.substring(0, serverPackage.length() - 1);
            assertThat(ALL_MAIN.stream().filter(type -> type.getName().startsWith(prefix))).as(serverPackage).isNotEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWI11")
    @Test
    @DisplayName("no module that uses Spring retries or polls with a sleep of its own")
    void springModulesMakeNoWaitByHand() throws IOException {
        List<Path> spring = new ArrayList<>();
        for (Path sources : mainSources()) {
            if (usesSpring(sources)) {
                spring.add(sources);
            }
        }

        assertThat(spring).as("the modules that use Spring").hasSizeGreaterThan(5);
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
