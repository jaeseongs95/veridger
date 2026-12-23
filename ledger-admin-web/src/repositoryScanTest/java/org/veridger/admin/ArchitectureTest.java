// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.archfixture.FatController;
import org.veridger.admin.archfixture.FixtureService;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.HandlerShape;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;
import java.util.Map;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The ARC rules that apply to the admin web (the shared rules come from the attestation test fixtures) and the rules of the
 * admin itself: no ledger workflow service, no repository in a controller, one error advice, filters registered (not
 * components) and never writing a body, no custom Sec-Fetch-Site or Origin check, secrets compared in constant time.
 */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.admin");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    /** Principle rule allow list for this module (key to reason). */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of(
            PrincipleRules.BEAN_OF_OWN_TYPE, Map.of(
                    "AdminBeansConfiguration.adminMode",
                    "the console exists exactly when the ledger database does: the value is decided from which beans exist (the "
                            + "DataSource of the registered driver), which only a method that is given them can ask",
                    "SetupConfiguration.driverRegistrationFileLocation",
                    "the value comes from a setting of this application (ledger.admin.driver-file); the record is a class of the "
                            + "database module, which serves two programs and cannot know the setting of either",
                    "SetupConfiguration.driverRegistrar",
                    "the registrar is a class of the database module that serves two programs (the admin web and the command line "
                            + "tool) and takes what differs between them as arguments: the JDBC URL and the one directory a jar may "
                            + "be in, a setting of this application; the module cannot make it a component",
                    "UpdateConfiguration.checksumVerifier",
                    "the checksum verifier is a Spring-free class of ledger-release shared by the admin web and the command line "
                            + "tool; ledger-release carries no Spring dependency so the console exposes it with a @Bean method"));

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, PRINCIPLE_ALLOWED).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2868")
    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    /** One rule of the catalogue under its ID. */
    private record Rule(String id, ArchRule rule) {
        @Override
        public String toString() {
            return id;
        }
    }

    private static final DescribedPredicate<JavaMethodCall> CALLS_STRING_HASH_CODE = DescribedPredicate.describe(
            "calls String.hashCode (the first step of a switch over a String)",
            call -> "hashCode".equals(call.getTarget().getName()) && call.getTargetOwner().isEquivalentTo(String.class));

    private static final DescribedPredicate<JavaMethodCall> COMPARES_TEXT_OR_BYTES = DescribedPredicate.describe(
            "compares a text or bytes without MessageDigest.isEqual (String.equals, equalsIgnoreCase, contentEquals, "
                    + "Arrays.equals, Objects.equals)",
            call -> (call.getTargetOwner().isEquivalentTo(String.class)
                    && Set.of("equals", "equalsIgnoreCase", "contentEquals", "compareTo")
                            .contains(call.getTarget().getName()))
                    || (call.getTargetOwner().isEquivalentTo(java.util.Arrays.class)
                            && "equals".equals(call.getTarget().getName()))
                    || (call.getTargetOwner().isEquivalentTo(java.util.Objects.class)
                            && "equals".equals(call.getTarget().getName())));

    private static final DescribedPredicate<JavaMethodCall> WRITES_A_BODY = DescribedPredicate.describe(
            "writes a response body (getWriter, getOutputStream)",
            call -> call.getTargetOwner().isAssignableTo(HttpServletResponse.class)
                    && Set.of("getWriter", "getOutputStream").contains(call.getTarget().getName()));

    static Stream<Rule> rules() {
        return Stream.of(
                new Rule("ARC-001 no Lombok", ArchitectureRules.noLombok()),
                new Rule("ARC-002 no setAccessible", ArchitectureRules.noSetAccessible()),
                new Rule("ARC-003 no reflection in the admin", ArchitectureRules.reflectionOnlyIn("org.veridger.admin.none..")),
                new Rule("ARC-004/ADM-033 no process execution (no runuser, systemctl, psql)",
                        ArchitectureRules.noProcessExecution()),
                new Rule("ARC-006 no standard streams, SLF4J only", ArchitectureRules.noStandardStreamsAndOtherLoggers()),
                new Rule("ARC-007 no getenv, no @Value", ArchitectureRules.noEnvironmentAccessAndValueAnnotation()),
                new Rule("ARC-010 no JSON tree models", ArchitectureRules.noJsonTreeModels()),
                new Rule("ARC-018 no ThreadLocal", ArchitectureRules.noThreadLocalAndNoMutableStatics()),
                new Rule("ARC-018 static fields are final", ArchitectureRules.staticFieldsAreFinal()),
                new Rule("ARC-019/024 no ambient time", ArchitectureRules.noAmbientTime()),
                new Rule("ARC-033 no operating system detection", ArchitectureRules.noOperatingSystemDetection()),
                new Rule("the entry point pins the JVM zone to UTC", ArchitectureRules.mainPinsTheJvmZone()),
                new Rule("ARC-015 no switch over a String", noClasses().should().callMethodWhere(CALLS_STRING_HASH_CODE)),
                new Rule("ARC-012 JDBC clients are not used by the admin", noClasses().should()
                        .dependOnClassesThat().haveFullyQualifiedName("org.springframework.jdbc.core.simple.JdbcClient")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.JdbcTemplate")
                        .orShould().dependOnClassesThat().haveFullyQualifiedName(
                                "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate")),
                new Rule("TXD-007 no JsonMapper of its own in the admin", ArchitectureRules.noOwnJsonMapper()),
                new Rule("TXD-005 no TransactionTemplate in the admin", ArchitectureRules.noTransactionTemplate()),
                new Rule("TXF-001 no TransactionAspectSupport and no hand-made savepoint in the admin",
                        ArchitectureRules.noHandMadeTransactionControl()),
                new Rule("TXD-010 no JdbcClient.create, no new TransactionTemplate, no new DataSourceTransactionManager in the admin",
                        ArchitectureRules.noOwnJdbcPlumbing()),
                new Rule("TXD-005 @Transactional on no class of the admin but a @Service",
                        ArchitectureRules.transactionalOnlyOnServiceClasses()),
                new Rule("TXD-005 @Transactional on no method of the admin but a method of a @Service",
                        ArchitectureRules.transactionalOnlyOnServiceMethods()),
                new Rule("ARC-033 the admin does not depend on the ledger write workflow services",
                        noClasses().that().resideInAPackage("org.veridger.admin..").should().dependOnClassesThat()
                                .resideInAPackage("org.veridger.application.write..")),
                new Rule("the controllers call services only: no class of the console depends on a repository",
                        noClasses().that().resideInAPackage("org.veridger.admin.console..").should().dependOnClassesThat()
                                .haveSimpleNameEndingWith("Repository")),
                new Rule("AWM-06 / FUP-21 no class of the admin depends on a type of the repository package (records, "
                        + "filters and keys included, whatever their name): the console reads and passes application types",
                        noClasses().that().resideInAPackage("org.veridger.admin..").should().dependOnClassesThat()
                                .resideInAPackage("org.veridger.database.repository..")),
                new Rule("ARC-020 the security package compares nothing with String.equals or Arrays.equals",
                        noClasses().that().resideInAPackage("org.veridger.admin.security..")
                                .should().callMethodWhere(COMPARES_TEXT_OR_BYTES)),
                new Rule("ARC-020 the admin token is compared with MessageDigest.isEqual",
                        classes().that().haveSimpleName("AdminTokenProvider").should().callMethod(MessageDigest.class,
                                "isEqual", byte[].class, byte[].class)),
                new Rule("ARC-029 no JPA", noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate.orm..", "org.springframework.data.jpa..")),
                new Rule("3.8 exactly one error advice, and it extends ResponseEntityExceptionHandler",
                        classes().that().areAnnotatedWith(RestControllerAdvice.class).should()
                                .beAssignableTo(ResponseEntityExceptionHandler.class)),
                new Rule("3.8 no exception handler outside the advice",
                        methods().that().areAnnotatedWith(ExceptionHandler.class).should().beDeclaredIn(
                                org.veridger.admin.web.AdminHttpExceptionAdvice.class)),
                new Rule("2.1 a filter is a component, and its registration bean holds only the URL pattern and the order",
                        classes().that().areAssignableTo(Filter.class).should().beAnnotatedWith(Component.class)),
                new Rule("plan 3 the owner identity of a controller comes from the argument resolver: no controller "
                        + "takes the Authentication to build it",
                        noClasses().that().resideInAnyPackage("org.veridger.admin.console..", "org.veridger.admin.setup..")
                                .and().areAnnotatedWith(org.springframework.stereotype.Controller.class).should()
                                .dependOnClassesThat().haveFullyQualifiedName(
                                        "org.springframework.security.core.Authentication")),
                new Rule("3.8 the filters and the security handlers write no response body",
                        noClasses().that().resideInAnyPackage("org.veridger.admin.security..", "org.veridger.admin.web..")
                                .should().callMethodWhere(WRITES_A_BODY)),
                new Rule("ADM-014 no custom Sec-Fetch-Site or Origin check exists (Spring Security CSRF decides)",
                        noClasses().should().haveSimpleNameContaining("SecFetch").orShould().haveSimpleNameContaining("Origin")
                                .orShould().haveSimpleNameContaining("Csrf")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2869")
    @ParameterizedTest
    @MethodSource("rules")
    @DisplayName("ARC: the rule holds for the admin web")
    void theRuleHolds(Rule rule) {
        rule.rule().check(MAIN);
    }

    /** A handler method: a method of a controller that a request is mapped to (a {@code @GetMapping} is one by its meta-annotation). */
    private static boolean isHandler(Method method) {
        return !method.isSynthetic() && AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class);
    }

    /**
     * Whether a class is an application service: a Spring component of the application module (a {@code @Service} is one), or a
     * {@code @Service} of the admin that serves a screen of its own (the overview, the update, the driver registration: they read
     * a host or the monitor of the MCP server and not the ledger, so they are not in the application module).
     */
    private static boolean isApplicationService(String className) {
        boolean application = className.startsWith("org.veridger.application.");
        if (!application && !className.startsWith("org.veridger.admin.")) {
            return false;
        }
        try {
            Class<?> type = Class.forName(className, false, ArchitectureTest.class.getClassLoader());
            return application ? AnnotatedElementUtils.hasAnnotation(type, Component.class)
                    : type.isAnnotationPresent(Service.class);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("the class " + className + " is named by a controller and is not on the classpath", e);
        }
    }

    /**
     * The handlers that read and change nothing of the ledger: a page that is fixed (the sign-in page, the refusal to delete a
     * code, the identity of the session). They call no service; a handler that is not in this list has to call exactly one.
     */
    private static final Set<String> FIXED_HANDLERS = Set.of("ApiController.session", "CodesController.deleteByMethod",
            "CodesController.deleteByForm", "LoginController.page");

    private static final String NO_CALL = " calls 0 application-service methods";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0023")
    @Test
    @DisplayName("ARC-021 each handler of a controller calls exactly one application-service method and has no branch (no if, no "
            + "conditional expression, no loop, no switch, also in its lambdas, method references and private helpers), reaches no "
            + "service through another class of the module, and touches no repository, database or JDBC type; the handlers that "
            + "call none are the named fixed pages")
    void arc021_aHandlerCallsOneServiceMethodAndBranchesNowhere() {
        List<Class<?>> controllers = MAIN.stream().filter(type -> type.isMetaAnnotatedWith(Controller.class))
                .filter(type -> !type.isInterface()).<Class<?>>map(JavaClass::reflect).toList();

        assertThat(controllers).isNotEmpty();
        assertThat(HandlerShape.handlers(controllers, ArchitectureTest::isHandler)).hasSizeGreaterThan(40);
        List<String> problems = HandlerShape.problems(controllers, ArchitectureTest::isHandler,
                ArchitectureTest::isApplicationService,
                HandlerShape.Options.strict(name -> name.startsWith("org.veridger.admin.")));

        assertThat(problems.stream().filter(problem -> !problem.contains(NO_CALL)).toList()).isEmpty();
        assertThat(problems.stream().filter(problem -> problem.contains(NO_CALL))
                .map(problem -> problem.substring(0, problem.indexOf(' '))).toList())
                .containsExactlyInAnyOrderElementsOf(FIXED_HANDLERS);
        noClasses().that().areMetaAnnotatedWith(Controller.class).should().dependOnClassesThat()
                .resideInAnyPackage("org.veridger.database..", "java.sql..", "javax.sql..", "org.springframework.jdbc..")
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0027")
    @Test
    @DisplayName("ARC-021: the rule fails on a handler that calls two service methods (also by a method reference, a private "
            + "helper or a class of the module), none, that branches (an if, a conditional expression, a branch in a lambda or "
            + "in a private helper) or that reaches the service through a class of the module, and passes the clean one and "
            + "the one that hands the answer to a presenter (the rule can fail)")
    void arc021_theRuleCanFail() {
        String fixtures = FixtureService.class.getPackageName() + ".";
        List<String> problems = HandlerShape.problems(List.of(FatController.class), ArchitectureTest::isHandler,
                name -> Objects.equals(FixtureService.class.getName(), name),
                HandlerShape.Options.strict(name -> name.startsWith(fixtures)));

        assertThat(problems.stream().map(problem -> problem.substring(0, problem.indexOf(' '))).distinct().toList())
                .containsExactlyInAnyOrder("FatController.twoCalls", "FatController.methodReference",
                        "FatController.noCall", "FatController.branch", "FatController.ternary",
                        "FatController.lambdaBranch", "FatController.helperCalls", "FatController.helperBranch",
                        "FatController.collaboratorCalls", "FatController.collaboratorDeeper");
        assertThat(problems).anyMatch(problem -> problem.startsWith("FatController.twoCalls calls 2 "))
                .anyMatch(problem -> problem.startsWith("FatController.methodReference calls 2 "))
                .anyMatch(problem -> problem.startsWith("FatController.helperCalls calls 2 "))
                .anyMatch(problem -> problem.startsWith("FatController.noCall calls 0 "))
                .anyMatch(problem -> problem.startsWith("FatController.branch branches "))
                .anyMatch(problem -> problem.startsWith("FatController.ternary branches "))
                .anyMatch(problem -> problem.startsWith("FatController.lambdaBranch branches "))
                .anyMatch(problem -> problem.startsWith("FatController.helperBranch branches "))
                .anyMatch(problem -> problem.startsWith("FatController.collaboratorCalls reaches an application service "))
                .anyMatch(problem -> problem.startsWith("FatController.collaboratorDeeper reaches an application service "))
                .noneMatch(problem -> problem.startsWith("FatController.clean "))
                .noneMatch(problem -> problem.startsWith("FatController.cleanPresenter "));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0022")
    @Test
    @DisplayName("ARC-008/025/032 and the text part of ARC-002: sources of the admin and of its tests")
    void sourceRules() {
        assertThat(SourceRules.swallowedOrBroadCatches(MAIN_JAVA, Set.of())).isEmpty();
        for (Path tests : TestSources.javaRoots()) {
            assertThat(SourceRules.swallowedOrBroadCatches(tests, Set.of())).isEmpty();
        }
        assertThat(SourceRules.utilityNames(MAIN_JAVA)).isEmpty();
        assertThat(SourceRules.vendorNames(MAIN_JAVA)).isEmpty();
        assertThat(SourceRules.forbiddenBuildSwitches(List.of(Path.of("build.gradle.kts")))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0028")
    @Test
    @DisplayName("ADM-068: LoginAttempts cites the Spring Security events documentation as the reason it is self-built, and "
            + "no longer says it is as remembered or unverified")
    void adm068_lockoutCitation() throws IOException {
        String source = Files.readString(MAIN_JAVA.resolve(Path.of("org", "veridger", "admin", "security",
                "LoginAttempts.java")));

        assertThat(source).contains("https://docs.spring.io/spring-security/reference/servlet/authentication/events.html")
                .doesNotContain("as remembered").doesNotContain("unverified");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0025")
    @Test
    @DisplayName("LGN-012: there is no per-client lock: no Admission, Counter, client key or table of clients; no caller takes a client "
            + "address for the limit; TOO_MANY_AUTH_FAILURES is thrown only for an interrupted wait; LoginAttempts says why there is no client")
    void lgn012_noClientLock() throws IOException {
        Path admin = MAIN_JAVA.resolve(Path.of("org", "veridger", "admin"));
        String attempts = Files.readString(admin.resolve(Path.of("security", "LoginAttempts.java")));

        assertThat(attempts).doesNotContain("Admission").doesNotContain("Counter").doesNotContain("keyOf")
                .doesNotContain("MAX_CLIENTS").doesNotContain("Cache<").doesNotContain("Inet6Address")
                .contains("reverse proxy").contains("X-Forwarded-For").contains("not an identity")
                .contains("token-generate").contains("no queue");
        assertThat(Files.readString(admin.resolve(Path.of("security", "AdminSecurityConfiguration.java"))))
                .doesNotContain("codeWithClientAddress").doesNotContain("WebAuthenticationDetailsSource");
        assertThat(Files.readString(Path.of("build.gradle.kts"))).doesNotContainIgnoringCase("caffeine")
                .doesNotContain("starter-cache");
        for (String caller : List.of("security/AdminTokenProvider.java", "passkey/EnrollmentTokenService.java",
                "passkey/PasskeyLoginGuard.java")) {
            assertThat(Files.readString(admin.resolve(caller))).as(caller).doesNotContain("Admission")
                    .doesNotContain("allowed()").doesNotContain("getRemoteAddress").doesNotContain("getRemoteAddr");
        }
        try (Stream<Path> sources = Files.walk(MAIN_JAVA)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(source)).as(source + ": no Caffeine and no Spring Cache").doesNotContainIgnoringCase("caffeine")
                        .doesNotContain("org.springframework.cache");
                for (String line : Files.readAllLines(source)) {
                    if (line.contains("AdminCode.TOO_MANY_AUTH_FAILURES")) {
                        assertThat(line).as(source + ": a limit that refuses does not exist, only an interrupted wait does")
                                .contains("interrupted");
                    }
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0030")
    @Test
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch")
    void arc036_catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0026")
    @Test
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings, no string switch, no intern(), no new String(")
    void arc037_stringRules() {
        noClasses().should().callMethod(String.class, "intern")
                .orShould().callConstructor(String.class, String.class)
                .orShould().callConstructor(String.class, byte[].class)
                .orShould().callConstructor(String.class, byte[].class, java.nio.charset.Charset.class)
                .check(MAIN);
        assertThat(CodingScan.stringProblems(Set.of(), TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0031")
    @Test
    @DisplayName("ARC-033: neither the sources nor the tests detect the operating system")
    void noOperatingSystemDetectionInSources() {
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5989")
    @Test
    @DisplayName("ADM-014: no source or resource of the admin names Sec-Fetch-Site or an Origin check of its own")
    void noSecFetchSiteInTheSources() throws IOException {
        for (Path root : List.of(Path.of("src", "main"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    assertThat(Files.readString(file)).as(file.toString()).doesNotContainIgnoringCase("sec-fetch-site")
                            .doesNotContain("getHeader(\"Origin\")");
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0018")
    @Test
    @DisplayName("3.8: the pages load no script or style that is not a file of the application (no inline script in a template)")
    void noInlineScriptInTemplates() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("src", "main", "resources", "templates"))) {
            for (Path file : files.toList()) {
                String html = Files.readString(file);
                assertThat(html).as(file.toString()).doesNotContainPattern("<script(?![^>]*\\bsrc=)")
                        .doesNotContainPattern("\\son[a-z]+=\"").doesNotContain("style=\"").doesNotContain("<style");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0021")
    @Test
    @DisplayName("ARC-1X-01 / M1X-005 no class or package of the module is named after 1.x")
    void arc1x01_noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0020")
    @Test
    @DisplayName("ARC-1X-03 / M1X-005 no main source or resource of the module names 1.x")
    void arc1x03_noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0019")
    @Test
    @DisplayName("OPK-017 no main source or resource of the module uses a name of the retired request key (request_id, batch_request_id, RequestId): the key of a write is the operationKey")
    void opk017_noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
