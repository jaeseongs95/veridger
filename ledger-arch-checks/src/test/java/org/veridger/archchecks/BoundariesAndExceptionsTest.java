// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.properties.HasName;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.database.LedgerRefusals;
import org.veridger.domain.error.LedgerException;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.SourceRules;

/**
 * Cross-module architecture, exception-seal, component, and boundary rules consolidated in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class BoundariesAndExceptionsTest {

    private static final JavaClasses ALL_MAIN = ArchitectureRules.productionClasses("org.veridger");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1720")
    @Test
    @DisplayName("LedgerException hierarchy is closed and sealed")
    void ledgerExceptionIsSealedAndClosed() {
        assertThat(LedgerException.class.isSealed()).isTrue();
        Class<?>[] permitted = LedgerException.class.getPermittedSubclasses();
        assertThat(permitted).isNotEmpty();
        assertThat(Arrays.stream(permitted)).allMatch(sub -> sub.getPackageName().equals(LedgerException.class.getPackageName()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1721")
    @Test
    @DisplayName("Deleted ServiceAccountAccess wrapper is absent and ServicePrincipalAcl lives in ledger-files")
    void noServiceAccountAccessWrapperAnywhere() {
        noClasses().should().dependOnClassesThat()
                .haveFullyQualifiedName("org.veridger.application.attachment.ServiceAccountAccess")
                .check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1717")
    @Test
    @DisplayName("LedgerRefusals is a Spring @Component bean with non-static translate")
    void ledgerRefusalsIsComponentWithoutStaticTranslate() {
        assertThat(LedgerRefusals.class.isAnnotationPresent(Component.class)).isTrue();
        List<Method> translateMethods = Arrays.stream(LedgerRefusals.class.getDeclaredMethods())
                .filter(m -> "translate".equals(m.getName()))
                .toList();
        assertThat(translateMethods).as("LedgerRefusals must declare translate").isNotEmpty();
        assertThat(translateMethods).allSatisfy(
                m -> assertThat(Modifier.isStatic(m.getModifiers())).as("translate must be an instance method").isFalse());
        classes().that().haveFullyQualifiedName(LedgerRefusals.class.getName())
                .should().beAnnotatedWith(Component.class)
                .check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1718")
    @Test
    @DisplayName("@Transactional is confined to @Service classes")
    void transactionalOnlyOnServices() {
        noClasses().that().areNotAnnotatedWith(Service.class)
                .should().beAnnotatedWith(Transactional.class)
                .check(ALL_MAIN);
        noMethods().that().areDeclaredInClassesThat().areNotAnnotatedWith(Service.class)
                .should().beAnnotatedWith(Transactional.class)
                .check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1719")
    @Test
    @DisplayName("Core, release, domain, database, application, web and hook-client modules stay free of reverse downstream dependencies")
    void pureModulesDependOnNoDownstreamOrSpring() {
        noClasses().that().resideInAnyPackage("org.veridger.attestation..", "org.veridger.files..", "org.veridger.release..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..", "org.veridger.domain..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.jdbc..", "org.springframework.transaction..", "org.springframework.web..",
                        "org.veridger.database..", "org.veridger.application..", "org.veridger.web..",
                        "org.veridger.mcp..", "org.veridger.admin..", "org.veridger.cli..",
                        "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.database..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.application..", "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.application..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..", "org.veridger.cli..",
                        "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.hookclient..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..", "org.veridger.database..", "org.veridger.application..",
                        "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..", "org.veridger.cli..",
                        "org.veridger.seed..", "org.veridger.hook..")
                .check(ALL_MAIN);
        // the request body limit of the two servers needs no module of the product: it sits beside the application, not on it
        assertThat(ALL_MAIN.contain("org.veridger.web.BoundedBodyFilter")).as("the rule is not vacuous").isTrue();
        noClasses().that().resideInAPackage("org.veridger.web..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.domain..", "org.veridger.attestation..", "org.veridger.files..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.mcp..", "org.veridger.admin..", "org.veridger.cli..",
                        "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6031")
    @Test
    @DisplayName("No production class calls symlink-following Files.setOwner or Files.setPosixFilePermissions")
    void noSymlinkFollowingOwnerOrPosixMutators() {
        var rule = noClasses()
                .should().callMethod(Files.class, "setOwner", Path.class, UserPrincipal.class)
                .orShould().callMethod(Files.class, "setPosixFilePermissions", Path.class, Set.class);
        rule.check(ALL_MAIN);

        JavaClasses fixture = ArchitectureRules.classesOf(UnsafeFileMutatorSample.class);
        String report = String.join("\n", rule.evaluate(fixture).getFailureReport().getDetails());
        assertThat(report).contains("setOwner", "setPosixFilePermissions");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7000")
    @Test
    @DisplayName("No production class makes a platform thread or a pool of them: work runs on virtual threads or on an executor of Spring")
    void noPlatformThreadsAreMade() {
        var rule = noClasses()
                .should().callConstructorWhere(JavaAccess.Predicates.targetOwner(JavaClass.Predicates.assignableTo(Thread.class)
                        .or(JavaClass.Predicates.assignableTo(ThreadPoolExecutor.class))
                        .or(JavaClass.Predicates.assignableTo(ForkJoinPool.class))))
                .orShould().callMethod(Thread.class, "ofPlatform")
                .orShould().callMethodWhere(JavaAccess.Predicates.targetOwner(JavaClass.Predicates.equivalentTo(Executors.class))
                        .and(JavaAccess.Predicates.target(HasName.Predicates.nameMatching(
                                "new(SingleThread|FixedThread|CachedThread|ScheduledThread|SingleThreadScheduled|WorkStealing).*"
                                        + "|(default|privileged)ThreadFactory")))
                        .as("an Executors factory of platform threads"));
        rule.check(ALL_MAIN);

        JavaClasses fixture = ArchitectureRules.classesOf(PlatformThreadSample.class);
        String report = String.join("\n", rule.evaluate(fixture).getFailureReport().getDetails());
        assertThat(report).contains("Thread.<init>", "newSingleThreadExecutor", "ofPlatform", "ThreadPoolExecutor.<init>",
                "ScheduledThreadPoolExecutor.<init>", "ForkJoinPool.<init>", "defaultThreadFactory");
    }

    private static final class PlatformThreadSample implements Runnable {
        @Override
        public void run() {
            new Thread(() -> { }).start();
            Executors.newSingleThreadExecutor().close();
            Thread.ofPlatform().start(() -> { });
            new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()).close();
            new ScheduledThreadPoolExecutor(1).close();
            new ForkJoinPool(1).close();
            Executors.defaultThreadFactory().newThread(() -> { }).start();
        }
    }

    private record UnsafeFileMutatorSample(Path path, UserPrincipal owner, Set<PosixFilePermission> mode) implements Executable {
        @Override
        public void execute() throws java.io.IOException {
            Files.setOwner(path, owner);
            Files.setPosixFilePermissions(path, mode);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1722")
    @Test
    @DisplayName("JNA is used only by the package-private boundary classes WindowsAccountNames, WindowsPinnedDirectory and WindowsIsolatedProcess, reached only by WellKnownAccounts, PinnedDirectory and ResidentLauncher respectively, and the foreign function API is absent")
    void theOperatingSystemIsCalledFromOneBoundaryClass() {
        String accountBoundary = "org\\.veridger\\.files\\.WindowsAccountNames(\\$.*)?";
        String pinnedBoundary = "org\\.veridger\\.files\\.WindowsPinnedDirectory(\\$.*)?";
        String processBoundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses()
                .should().dependOnClassesThat().resideInAnyPackage("java.lang.foreign..", "jdk.internal.foreign..")
                .check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary).and().haveNameNotMatching(pinnedBoundary)
                .and().haveNameNotMatching(processBoundary)
                .should().dependOnClassesThat().resideInAPackage("com.sun.jna..")
                .check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.WellKnownAccounts")
                .should().dependOnClassesThat().haveNameMatching(accountBoundary).check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(pinnedBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.PinnedDirectory")
                .should().dependOnClassesThat().haveNameMatching(pinnedBoundary).check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(processBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveNameMatching(processBoundary).check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6032")
    @Test
    @DisplayName("Repository-wide ARC-033: no operating system detection in any module main or test sources or adapters, and file system capabilities are probed in ledger-files only")
    void repositoryWideOsNeutralityAndFileCapabilityBoundary() throws java.io.IOException {
        ArchitectureRules.noOperatingSystemDetection().check(ALL_MAIN);
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(ALL_MAIN);

        Path repoRoot = BuildScriptRulesTest.repoRoot();
        List<String> problems = new java.util.ArrayList<>();
        try (var modules = Files.list(repoRoot)) {
            for (Path module : modules.filter(Files::isDirectory)
                    .filter(dir -> dir.getFileName().toString().startsWith("ledger-"))
                    .sorted().toList()) {
                Path mainJava = module.resolve("src").resolve("main").resolve("java");
                Path testJava = module.resolve("src").resolve("test").resolve("java");
                if (module.getFileName().toString().equals("ledger-test-platform")) {
                    // the main code of the test platform is the rule library: it names the forbidden detections as data
                    problems.addAll(SourceRules.operatingSystemDetection(testJava));
                    continue;
                }
                problems.addAll(SourceRules.operatingSystemDetection(mainJava, testJava));
            }
        }
        Path adaptersDir = repoRoot.resolve("adapters");
        assertThat(adaptersDir).isDirectory();
        var adapterOsSniff = java.util.regex.Pattern.compile(
                "\\b(?:os" + "\\.name|sys\\.platform|process\\.platform)\\b"
                        + "|\\b(?:os\\.platform|os\\.type|platform\\.system|platform\\.platform)\\s*\\(");
        Set<String> skipped = Set.of(".git", "build", ".gradle", "__pycache__", "node_modules", ".pytest_cache");
        try (var walk = Files.walk(adaptersDir)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                boolean skip = false;
                for (Path part : adaptersDir.relativize(file)) {
                    if (skipped.contains(part.toString())) {
                        skip = true;
                        break;
                    }
                }
                if (skip) {
                    continue;
                }
                String name = file.getFileName().toString();
                if (!name.endsWith(".js") && !name.endsWith(".py")) {
                    continue;
                }
                var match = adapterOsSniff.matcher(Files.readString(file));
                if (match.find()) {
                    problems.add(repoRoot.relativize(file).toString().replace('\\', '/')
                            + ": adapter OS sniffing '" + match.group() + "'");
                }
            }
        }
        assertThat(problems).isEmpty();
    }
}
