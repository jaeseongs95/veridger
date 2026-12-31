// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.SourceRules;

/**
 * Cross-module architecture, exception-seal, component, and boundary rules consolidated in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class BoundariesAndExceptionsTest {

    private static final JavaClasses ALL_MAIN = ArchitectureRules.productionClasses("org.veridger");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1719")
    @Test
    @DisplayName("Core, release, domain, database, application, web and hook-client modules stay free of reverse downstream dependencies")
    void pureModulesDependOnNoDownstreamOrSpring() {
        noClasses().that().resideInAnyPackage("org.veridger.attestation..", "org.veridger.files..", "org.veridger.release..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..", "org.veridger.domain..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..", "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.jdbc..", "org.springframework.transaction..", "org.springframework.web..",
                        "org.veridger.database..", "org.veridger.application..", "org.veridger.web..",
                        "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..",
                        "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.database..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.application..", "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..", "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.application..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..",
                        "org.veridger.seed..", "org.veridger.hookclient..", "org.veridger.hook..")
                .check(ALL_MAIN);
        noClasses().that().resideInAPackage("org.veridger.hookclient..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..", "org.veridger.database..", "org.veridger.application..",
                        "org.veridger.web..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..",
                        "org.veridger.seed..", "org.veridger.hook..")
                .check(ALL_MAIN);
        // the request body limit of the two servers needs no module of the product: it sits beside the application, not on it
        assertThat(ALL_MAIN.contain("org.veridger.web.BoundedBodyFilter")).as("the rule is not vacuous").isTrue();
        noClasses().that().resideInAPackage("org.veridger.web..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.domain..", "org.veridger.attestation..", "org.veridger.files..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.mcp..", "org.veridger.admin..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..",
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

    private record UnsafeFileMutatorSample(Path path, UserPrincipal owner, Set<PosixFilePermission> mode) implements Executable {
        @Override
        public void execute() throws java.io.IOException {
            Files.setOwner(path, owner);
            Files.setPosixFilePermissions(path, mode);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1722")
    @Test
    @DisplayName("JNA is used only by the package-private boundary classes WindowsAccountNames, WindowsPinnedDirectory, WindowsTakeOwnership and WindowsIsolatedProcess, reached only by WellKnownAccounts, PinnedDirectory, AclAccess and ResidentLauncher respectively, and the foreign function API is absent")
    void theOperatingSystemIsCalledFromOneBoundaryClass() {
        String accountBoundary = "org\\.veridger\\.files\\.WindowsAccountNames(\\$.*)?";
        String pinnedBoundary = "org\\.veridger\\.files\\.WindowsPinnedDirectory(\\$.*)?";
        String ownershipBoundary = "org\\.veridger\\.files\\.WindowsTakeOwnership(\\$.*)?";
        String processBoundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses()
                .should().dependOnClassesThat().resideInAnyPackage("java.lang.foreign..", "jdk.internal.foreign..")
                .check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary).and().haveNameNotMatching(pinnedBoundary)
                .and().haveNameNotMatching(processBoundary).and().haveNameNotMatching(ownershipBoundary)
                .should().dependOnClassesThat().resideInAPackage("com.sun.jna..")
                .check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.WellKnownAccounts")
                .should().dependOnClassesThat().haveNameMatching(accountBoundary).check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(pinnedBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.PinnedDirectory")
                .should().dependOnClassesThat().haveNameMatching(pinnedBoundary).check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(ownershipBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.AclAccess")
                .should().dependOnClassesThat().haveNameMatching(ownershipBoundary).check(ALL_MAIN);
        noClasses().that().haveNameNotMatching(processBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveNameMatching(processBoundary).check(ALL_MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6032")
    @Test
    @DisplayName("Repository-wide ARC-033: no operating system detection in any module main or test sources, build scripts, build logic or adapters, and file system capabilities are probed in ledger-files only")
    void repositoryWideOsNeutralityAndFileCapabilityBoundary() throws java.io.IOException {
        ArchitectureRules.noOperatingSystemDetection().check(ALL_MAIN);
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(ALL_MAIN);

        Path repoRoot = BuildScriptRulesTest.repoRoot();
        List<Path> sources = new java.util.ArrayList<>();
        try (var modules = Files.list(repoRoot)) {
            for (Path module : modules.filter(Files::isDirectory)
                    .filter(dir -> dir.getFileName().toString().startsWith("ledger-"))
                    .sorted().toList()) {
                sources.addAll(javaRootsOf(module));
                sources.add(module.resolve("build.gradle.kts"));
            }
        }
        // the build itself: the scripts of the root and of the published adapters, and the plugins of the build logic
        for (String build : List.of("build.gradle.kts", "settings.gradle.kts", "build-logic/build.gradle.kts",
                "build-logic/settings.gradle.kts", "build-logic/src", "adapters/publish/build.gradle.kts",
                "adapters/publish/settings.gradle.kts")) {
            assertThat(repoRoot.resolve(build)).exists();
            sources.add(repoRoot.resolve(build));
        }
        // a module without a rule test of its own is read here alone, and the suites of a module have names of their own
        assertThat(sources).contains(repoRoot.resolve("ledger-system-test").resolve("src").resolve("systemTest").resolve("java"));
        List<String> problems = new java.util.ArrayList<>(SourceRules.operatingSystemDetection(sources.toArray(Path[]::new)));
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

    /** The Java folder of every source set of the module: the main code, the tests of every size and the fixtures. */
    private static List<Path> javaRootsOf(Path module) throws java.io.IOException {
        Path sourceSets = module.resolve("src");
        if (!Files.isDirectory(sourceSets)) {
            return List.of();
        }
        // the main code of the test platform is the rule library: it names the forbidden detections as data
        boolean ruleLibrary = module.endsWith("ledger-test-platform");
        try (var folders = Files.list(sourceSets)) {
            return folders.filter(folder -> !(ruleLibrary && folder.endsWith("main")))
                    .map(folder -> folder.resolve("java")).filter(Files::isDirectory).sorted().toList();
        }
    }
}
