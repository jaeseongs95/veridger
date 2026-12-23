// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.cli.CliException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.Patch;
import org.veridger.hook.Client;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.testing.SourceRules;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * Rows of the architecture section that need the classes and the build scripts of every module together: the exceptions (ARC-014,
 * ARC-016), the tool adapters (ARC-021, ARC-023), the build (ARC-028), the schema (ARC-030) and the hook module (ARC-034). The rule
 * of each row that the product keeps differently is in the evidence of the row, not here.
 */
@VeridgerKind("UNIT")
class ModuleRowsTest {

    private static final JavaClasses ALL_MAIN = ArchitectureRules.productionClasses("org.veridger");

    private static final String MCP_TOOL = "org.springframework.ai.mcp.annotation.McpTool";

    private static final Pattern DECISION_ON_A_MESSAGE = Pattern.compile(
            "getMessage\\(\\)\\s*\\.\\s*(contains|startsWith|endsWith|matches|equals|equalsIgnoreCase|indexOf)\\s*\\(");

    private static List<Path> mainSourceRoots() throws IOException {
        try (Stream<Path> modules = Files.list(BuildScriptRulesTest.repoRoot())) {
            return modules.filter(module -> module.getFileName().toString().startsWith("ledger-"))
                    .map(module -> module.resolve("src").resolve("main").resolve("java")).filter(Files::isDirectory)
                    .sorted().toList();
        }
    }

    // ---- ARC-014 / ARC-016: exceptions ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1724")
    @Test
    @DisplayName("ARC-014: every exception class of the domain is a LedgerException, and no main code decides on the text of getMessage()")
    void arc014_exceptionsAreLedgerExceptionsAndNoCodeReadsTheirText() throws IOException {
        assertThat(ALL_MAIN.stream().filter(type -> "org.veridger.domain.error".equals(type.getPackageName()))
                .filter(type -> type.isAssignableTo(Throwable.class)).count()).as("the rule is not vacuous").isPositive();
        classes().that().resideInAPackage("org.veridger.domain..").and().areAssignableTo(Throwable.class)
                .should().beAssignableTo(LedgerException.class).check(ALL_MAIN);

        List<String> decisions = new ArrayList<>();
        for (Path root : mainSourceRoots()) {
            for (Path file : SourceRules.javaFiles(root)) {
                if (DECISION_ON_A_MESSAGE.matcher(Files.readString(file)).find()) {
                    decisions.add(file.toString());
                }
            }
        }
        assertThat(decisions).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1726")
    @Test
    @DisplayName("ARC-016: exactly one MessageSource bean is declared in the main code, and no exception of the ledger or of the command line tool takes a free text")
    void arc016_oneMessageSourceAndNoLiteralInTheExceptionsOfTheProduct() {
        List<String> beans = ALL_MAIN.stream().flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(Bean.class) && method.getRawReturnType().isAssignableTo(MessageSource.class))
                .map(method -> method.getOwner().getName() + "." + method.getName()).toList();
        assertThat(beans).containsExactly("org.veridger.hook.HookMessagesConfiguration.messageSource");

        List<Class<?>> exceptions = new ArrayList<>();
        exceptions.add(LedgerException.class);
        exceptions.addAll(List.of(LedgerException.class.getPermittedSubclasses()));
        exceptions.add(CliException.class);
        exceptions.addAll(List.of(CliException.class.getPermittedSubclasses()));
        assertThat(exceptions).hasSizeGreaterThan(10);
        for (Class<?> type : exceptions) {
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                assertThat(constructor.getParameterTypes()).as("the constructor %s takes a code, not a text", constructor)
                        .doesNotContain(String.class);
            }
        }
    }

    // ---- ARC-021 / ARC-023: the tool adapters ----

    private static List<JavaMethod> toolMethods() {
        return ALL_MAIN.stream().flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(MCP_TOOL)).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1723")
    @Test
    @DisplayName("ARC-021: every @McpTool method is a method of a ToolAdapter bean that calls the application, and no adapter reaches a repository, the database module or JDBC")
    void arc021_theAdaptersCallTheApplicationAndNothingBelowIt() {
        List<JavaMethod> tools = toolMethods();
        assertThat(tools).as("the 50 tools of the server").hasSize(50);
        for (JavaMethod tool : tools) {
            assertThat(tool.getOwner().isAssignableTo(ToolAdapter.class)).as("%s is in a ToolAdapter", tool.getFullName())
                    .isTrue();
            assertThat(tool.getMethodCallsFromSelf().stream()
                    .anyMatch(call -> call.getTargetOwner().getPackageName().startsWith("org.veridger.application")))
                    .as("%s calls the application", tool.getFullName()).isTrue();
        }
        noClasses().that().implement(ToolAdapter.class).should().dependOnClassesThat().resideInAnyPackage(
                "org.veridger.database..", "java.sql..", "javax.sql..", "org.springframework.jdbc..").check(ALL_MAIN);
    }

    private static boolean isTextOrPatchOfText(Class<?> type, java.lang.reflect.Type generic) {
        if (type == String.class) {
            return true;
        }
        return type == Patch.class && generic instanceof ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1
                && parameterized.getActualTypeArguments()[0] == String.class;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1727")
    @Test
    @DisplayName("ARC-023: @CommonCode is applied only to a text (a String or a patch of a String) and only with a group of CodeGroup")
    void arc023_commonCodeIsOnlyOnTextsWithAGroup() {
        int found = 0;
        Set<CodeGroup> used = EnumSet.noneOf(CodeGroup.class);
        for (Class<?> type : ALL_MAIN.stream().filter(candidate -> candidate.getPackageName().startsWith("org.veridger.mcp"))
                .filter(candidate -> candidate.getDirectDependenciesFromSelf().stream()
                        .anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(CommonCode.class)))
                .map(JavaClass::reflect).toList()) {
            for (Method method : type.getDeclaredMethods()) {
                for (Parameter parameter : method.getParameters()) {
                    CommonCode code = parameter.getAnnotation(CommonCode.class);
                    if (code != null) {
                        found++;
                        used.add(code.group());
                        assertThat(isTextOrPatchOfText(parameter.getType(), parameter.getParameterizedType()))
                                .as("%s of %s", parameter, method).isTrue();
                    }
                }
            }
            if (type.isRecord()) {
                for (RecordComponent component : type.getRecordComponents()) {
                    CommonCode code = component.getAnnotation(CommonCode.class);
                    if (code != null) {
                        found++;
                        used.add(code.group());
                        assertThat(isTextOrPatchOfText(component.getType(), component.getGenericType()))
                                .as("%s of %s", component, type).isTrue();
                    }
                }
            }
        }
        assertThat(found).as("the rule is not vacuous").isGreaterThanOrEqualTo(5);
        assertThat(CodeGroup.values()).containsAll(used);
        assertThat(used).containsExactlyInAnyOrder(CodeGroup.ISSUE_CATEGORY, CodeGroup.ISSUE_SEVERITY,
                CodeGroup.DELIVERABLE_KIND, CodeGroup.RELATION_KIND, CodeGroup.WORK_RULE_KIND,
                CodeGroup.TEST_CASE_KIND);
    }

    // ---- ARC-028: the build ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1725")
    @Test
    @DisplayName("ARC-028: the one module convention plugin of build-logic sets the Java 25 toolchain and -Werror for every module; no module script changes the toolchain or switches -Werror off for its own code")
    void arc028_javaTwentyFiveAndWerrorOnEveryModule() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        String convention = Files.readString(root.resolve("build-logic/src/main/java/org/veridger/gradle/JavaModulePlugin.java"));
        assertThat(convention).contains("JavaLanguageVersion.of(25)", "getRelease().set(25)", "\"-Werror\"");
        assertThat(Files.readString(root.resolve("build-logic/src/main/java/org/veridger/gradle/DatabaseTestsPlugin.java")))
                .contains("getPluginManager().apply(JavaModulePlugin.class)");
        for (String module : Files.readAllLines(root.resolve("settings.gradle.kts")).stream()
                .flatMap(line -> java.util.regex.Pattern.compile("\"(ledger-[a-z0-9-]+)\"").matcher(line).results())
                .map(match -> match.group(1)).toList()) {
            assertThat(Files.readString(root.resolve(module).resolve("build.gradle.kts"))).as(module)
                    .containsAnyOf("id(\"veridger.java-module\")", "id(\"veridger.database-tests\")");
        }

        List<String> problems = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).filter(dir -> dir.getFileName().toString().startsWith("ledger-"))
                    .sorted().toList()) {
                Path file = module.resolve("build.gradle.kts");
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                for (String line : Files.readAllLines(file)) {
                    String code = line.strip();
                    if (code.startsWith("//")) {
                        continue;
                    }
                    if (code.contains("languageVersion") || code.contains("JavaLanguageVersion")) {
                        problems.add(module.getFileName() + ": " + code);
                    }
                    if (code.contains("-Werror")) {
                        problems.add(module.getFileName() + ": " + code);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1728")
    @Test
    @DisplayName("ARC-028: every library of the version catalog that is not a BOM carries a comment line with its reason, and no module script names a library with a version of its own")
    void arc028_everyVersionedLibraryHasItsReason() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> lines = Files.readAllLines(root.resolve("gradle").resolve("libs.versions.toml"));
        int libraries = lines.indexOf("[libraries]");
        assertThat(libraries).isPositive();
        List<String> without = new ArrayList<>();
        int entries = 0;
        for (int index = libraries + 1; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.startsWith("[")) {
                break;
            }
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            entries++;
            String name = line.substring(0, line.indexOf('=')).strip();
            if (!name.endsWith("-bom") && !lines.get(index - 1).startsWith("#")) {
                without.add(name);
            }
        }
        assertThat(entries).isPositive();
        assertThat(without).as("libraries without a comment line above").isEmpty();

        Pattern versioned = Pattern.compile("\"[A-Za-z0-9._-]+:[A-Za-z0-9._-]+:[0-9][^\"]*\"");
        Set<String> own = new TreeSet<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).toList()) {
                Path file = module.resolve("build.gradle.kts");
                if (Files.isRegularFile(file) && versioned.matcher(Files.readString(file)).find()) {
                    own.add(module.getFileName().toString());
                }
            }
        }
        assertThat(own).isEmpty();
    }

    // ---- ARC-030: the schema ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6033")
    @Test
    @DisplayName("ARC-030: only the database module and ledger-cli reference the migrator, the file applier and the grant applier; the two servers hold only the startup guard and apply no DDL")
    void arc030_onlyTheCliAppliesTheSchema() throws IOException {
        String schema = "org.veridger.database.schema.";
        noClasses().that().resideOutsideOfPackages("org.veridger.database..", "org.veridger.cli..")
                .should().dependOnClassesThat().haveFullyQualifiedName(schema + "SchemaMigrator")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(schema + "SchemaFileApplier")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(schema + "GrantApplier").check(ALL_MAIN);
        assertThat(ALL_MAIN.contain(schema + "SchemaMigrator")).as("the rule is not vacuous").isTrue();
        assertThat(ALL_MAIN.contain("org.veridger.cli.schema.SchemaMigration")).isTrue();

        Pattern ddl = Pattern.compile("(?i)\\b(create|alter|drop)\\s+(table|index|sequence|schema|view)\\b");
        List<String> statements = new ArrayList<>();
        for (Path root : mainSourceRoots()) {
            String module = root.getParent().getParent().getParent().getFileName().toString();
            if (!"ledger-mcp-server".equals(module) && !"ledger-admin-web".equals(module)) {
                continue;
            }
            for (Path file : SourceRules.javaFiles(root)) {
                if (ddl.matcher(Files.readString(file)).find()) {
                    statements.add(file.toString());
                }
            }
        }
        assertThat(statements).as("a source of the servers that holds a DDL statement").isEmpty();
    }

    // ---- ARC-034: the hook module ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1729")
    @Test
    @DisplayName("ARC-034: the hook module reaches no module of the ledger server or of the database, and its clients are an enum of the three clients, not three trees of code")
    void arc034_theHookIsOneModuleForThreeClients() {
        noClasses().that().resideInAPackage("org.veridger.hook..").should().dependOnClassesThat().resideInAnyPackage(
                "org.veridger.domain..", "org.veridger.application..", "org.veridger.database..", "org.veridger.mcp..",
                "org.veridger.admin..", "org.veridger.cli..", "org.veridger.seed..",
                "java.sql..", "javax.sql..").check(ALL_MAIN);
        assertThat(Stream.of(Client.values()).map(Client::argument).toList())
                .containsExactly("claude", "codex", "antigravity");
        Set<String> clientNames = Set.of("claude", "codex", "antigravity", "gemini");
        List<String> perClientPackages = ALL_MAIN.stream().map(JavaClass::getPackageName)
                .filter(name -> "org.veridger.hook".equals(name) || name.startsWith("org.veridger.hook."))
                .filter(name -> clientNames.contains(name.substring(name.lastIndexOf('.') + 1))).distinct().toList();
        assertThat(perClientPackages).as("a package of code for one client").isEmpty();
        assertThat(ALL_MAIN.stream().anyMatch(type -> "org.veridger.hook".equals(type.getPackageName()))).isTrue();
    }
}
