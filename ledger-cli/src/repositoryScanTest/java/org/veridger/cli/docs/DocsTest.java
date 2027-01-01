// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.Bundles;
import org.veridger.cli.CliCommand;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecations;
import org.veridger.domain.rule.ToolContract;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.RenderDeployCommand;

/**
 * DOC-001 to DOC-029 (and the documentation part of ARC-031): the READMEs, the release note format and the release notes
 * are read as text and checked against the code. Every list that must mirror the code (MCP tools, ledger-cli commands and
 * their syntax, modules, client directories, configuration keys) is derived from the code here and never copied. One case
 * is one invocation of a parameterized test.
 */
@VeridgerKind("UNIT")
class DocsTest {

    private static final String FORMAT = "docs/RELEASE_NOTES_FORMAT.md";
    private static final List<String> REMOVED_TOOLS = List.of("execute_sql_reader", "search_objects_reader");
    private static final String INSTALL_SCRIPT = "deploy/install.sh";
    /** An option of the loop of install.sh: {@code --name=*)} (with a value) or {@code --stdin)} (a flag); a digit is allowed. */
    private static final Pattern SCRIPT_OPTION = Pattern.compile("--([a-z][a-z0-9-]*)(?:=\\*)?\\)");
    private static final List<String> REQUIRED_KEYS = List.of("ledger.mcp.token", "ledger.admin.token",
            "ledger.admin.agent-token", "ledger.admin.driver-directory", "ledger.admin.sign-in",
            "ledger.admin.oidc.owner-email", "ledger.admin.oidc.issuer",
            "ledger.admin.passkey.rp-id", "ledger.admin.passkey.origins",
            "ledger.admin.lockout.global-delay", "ledger.jdbc.url", "ledger.schema.name");

    private static final Pattern KEY = Pattern.compile("ledger(\\.[a-z0-9-]+)+");
    private static final Pattern CONFIGURATION_PROPERTIES = Pattern
            .compile("@ConfigurationProperties\\(\\s*(?:(?:prefix|value)\\s*=\\s*)?\"([a-z.-]+)\"");
    private static final Pattern MCP_TOOL = Pattern.compile("@McpTool\\(\\s*name\\s*=\\s*\"([a-z_-]+)\"");
    private static final Pattern MODULE = Pattern.compile("\"(ledger-[a-z0-9-]+)\"");
    /** The start of a link that leaves the repository: a web page or a mail address. */
    private static final Pattern EXTERNAL_LINK = Pattern.compile("https?://|mailto:");
    private static final Pattern VENDOR = Pattern.compile(
            "(?i)\\b(PostgreSQL|Postgres|MySQL|MariaDB|Oracle|SQL Server|H2|DB2|SQLite|Derby|HSQLDB)\\b");
    private static final Pattern SUPPORT_WORD = Pattern.compile("(?i)support|compatib|certif|지원|호환");

    // ---- sources of the lists: always the code ----

    private static List<String> modules() {
        Matcher matcher = MODULE.matcher(Repository.read("settings.gradle.kts"));
        List<String> modules = new ArrayList<>();
        while (matcher.find()) {
            modules.add(matcher.group(1));
        }
        assertThat(modules).as("modules of settings.gradle.kts").isNotEmpty();
        return modules;
    }

    private static List<String> cliCommandNames() {
        return Stream.of(CliCommand.values()).map(CliCommand::cliName).toList();
    }

    /** The syntax of a command: the text of its usage line before the three spaces that start the description. */
    private static String syntaxOf(String command) {
        Properties bundle = Bundles.ENGLISH.load();
        String usage = bundle.getProperty(CliCommand.parse(command).orElseThrow().usageKey());
        return usage.substring(0, usage.indexOf("   "));
    }

    /** Where each {@code @ConfigurationProperties} prefix is declared: the text of the file that declares it. */
    private static List<Declaration> declarations() {
        List<Declaration> declarations = new ArrayList<>();
        for (String module : modules()) {
            if (Repository.isDirectory(module + "/src/main/java")) {
                for (Path file : Repository.files(module + "/src/main/java", ".java")) {
                    String text = Repository.read(file);
                    Matcher matcher = CONFIGURATION_PROPERTIES.matcher(text);
                    while (matcher.find()) {
                        declarations.add(new Declaration(matcher.group(1), text));
                    }
                }
            }
        }
        return declarations;
    }

    private record Declaration(String prefix, String text) {

        /** The key is the prefix or below it, and every further segment is a component name in the declaring file. */
        boolean declares(String key) {
            if (!key.equals(prefix) && !key.startsWith(prefix + ".")) {
                return false;
            }
            return Arrays.stream(key.substring(prefix.length()).split("\\.")).filter(segment -> !segment.isEmpty())
                    .allMatch(segment -> Pattern.compile("\\b" + camel(segment) + "\\b").matcher(text).find());
        }

        private static String camel(String kebab) {
            String[] words = kebab.split("-");
            StringBuilder camel = new StringBuilder(words[0]);
            for (int i = 1; i < words.length; i++) {
                camel.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
            }
            return camel.toString();
        }
    }

    private static Stream<Arguments> languageAnd(List<String> items) {
        return Stream.of(Language.values())
                .flatMap(language -> items.stream().map(item -> Arguments.argumentSet(language + " " + item, language, item)));
    }

    private static Markdown format() {
        return Markdown.of(Repository.read(FORMAT));
    }

    // ---- README pair ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6081")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-001 README.md and README.ko.md exist and each links the other one near the top")
    void readmesExistAndLinkEachOther(Language language) {
        String top = String.join("\n", language.readme().lines().stream().limit(12).toList());

        assertThat(top).contains("](" + language.other().readmeFile() + ")");
        assertThat(language.readme().links()).anyMatch(link -> link.startsWith(language.guideFile() + "#"));
    }

    // ---- MCP tools ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6082")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-002 the tables of MCP tools list exactly the tools of ToolContract: every write and read tool, nothing else")
    void toolTablesListExactlyTheToolsOfTheServer(Language language) {
        List<String> documented = language.guide().tables().stream()
                .filter(table -> language.toolHeader().equals(table.firstHeader()))
                .flatMap(table -> table.firstCellNames().stream()).toList();

        assertThat(documented).containsExactlyInAnyOrderElementsOf(ToolContract.all());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6083")
    @ParameterizedTest
    @MethodSource("removedToolCases")
    @DisplayName("DOC-003 a removed tool (execute_sql_reader, search_objects_reader) is named only in lines that say it is removed, never in a table of tools")
    void removedToolsAreNeverPresentedAsAvailable(Language language, String tool) {
        List<String> lines = language.guide().lines().stream().filter(line -> line.contains(tool)).toList();

        assertThat(lines).as("the migration text names %s", tool).isNotEmpty();
        assertThat(lines).allSatisfy(line -> {
            assertThat(line.strip()).doesNotStartWith("|");
            assertThat(line.toLowerCase(Locale.ROOT)).contains(language.removedMarker());
        });
    }

    static Stream<Arguments> removedToolCases() {
        return languageAnd(REMOVED_TOOLS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6084")
    @Test
    @DisplayName("DOC-004 the premise of DOC-002: the names of the @McpTool registrations of the server sources are exactly ToolContract")
    void theRegistrationsOfTheServerAreTheContract() {
        Set<String> registered = new TreeSet<>();
        for (Path file : Repository.files("ledger-mcp-server/src/main/java", ".java")) {
            Matcher matcher = MCP_TOOL.matcher(Repository.read(file));
            while (matcher.find()) {
                registered.add(matcher.group(1));
            }
        }

        assertThat(registered).containsExactlyInAnyOrderElementsOf(ToolContract.all());
    }

    // ---- ledger-cli commands ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6085")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-005 the tables of ledger-cli commands list exactly the commands of CliCommand")
    void commandTablesListExactlyTheCommandsOfTheCli(Language language) {
        List<String> documented = language.guide().tables().stream()
                .filter(table -> language.commandHeader().equals(table.firstHeader()))
                .flatMap(table -> table.firstCellNames().stream()).toList();

        assertThat(documented).containsExactlyInAnyOrderElementsOf(cliCommandNames());
    }

    static Stream<Arguments> commandCases() {
        return languageAnd(cliCommandNames());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6086")
    @ParameterizedTest
    @MethodSource("commandCases")
    @DisplayName("DOC-006 the row of each command shows the syntax of its usage line (the usage text of ledger-cli is the source) as the second cell")
    void commandRowsShowTheSyntaxOfTheUsageText(Language language, String command) {
        List<String> row = language.guide().tables().stream()
                .filter(table -> language.commandHeader().equals(table.firstHeader()))
                .map(table -> table.rowOf(command)).filter(Objects::nonNull).findFirst().orElse(null);

        assertThat(row).as("row of %s", command).isNotNull();
        assertThat(row.get(1)).isEqualTo("`" + syntaxOf(command) + "`");
    }

    // ---- what the text must not say ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6088")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-009 (ARC-031) no list of databases: a line names at most one DBMS")
    void noLineNamesTwoDatabases(Language language) {
        List<String> offending = language.guide().lines().stream().filter(line -> {
            Set<String> names = new TreeSet<>();
            Matcher matcher = VENDOR.matcher(line);
            while (matcher.find()) {
                names.add(matcher.group().toLowerCase(Locale.ROOT));
            }
            return names.size() > 1;
        }).toList();

        assertThat(offending).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6089")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-010 (ARC-031) no DBMS is named as supported, compatible or certified (naming the one tested DBMS is allowed)")
    void noDatabaseIsNamedAsSupported(Language language) {
        List<String> offending = language.guide().lines().stream()
                .filter(line -> VENDOR.matcher(line).find() && SUPPORT_WORD.matcher(line).find()).toList();

        assertThat(offending).isEmpty();
    }

    static Stream<Arguments> requiredPhraseCases() {
        return Stream.of(Language.values()).flatMap(language -> language.requiredPhrases().stream()
                .map(phrase -> Arguments.argumentSet(language + " " + phrase, language, phrase)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6090")
    @ParameterizedTest
    @MethodSource("requiredPhraseCases")
    @DisplayName("DOC-011 (ARC-031) the README states the DBMS wording (JDBC driver attached by the user and not bundled, ANSI SQL only, no DBMS-specific feature, UTC) and the install procedure (sudo deploy/install.sh)")
    void readmeStatesTheDatabaseWordingAndTheInstaller(Language language, String phrase) {
        assertThat(language.guide().text()).contains(phrase);
    }

    /** The options of the installer: those of the script (derived from its option loop) and those of render-deploy. */
    private static List<String> installerOptions() {
        List<String> options = new ArrayList<>();
        Matcher matcher = SCRIPT_OPTION.matcher(Repository.read(INSTALL_SCRIPT));
        while (matcher.find()) {
            options.add(matcher.group(1));
        }
        options.addAll(RenderDeployCommand.OPTION_NAMES);
        return options.stream().distinct().sorted().toList();
    }

    static Stream<Arguments> installerNameCases() {
        String defaultName;
        try (var context = new AnnotationConfigApplicationContext(InstallDefaults.class, PackagedSeed.class)) {
            defaultName = context.getBean(InstallDefaults.class).instanceName();
        }
        List<String> names = new ArrayList<>(List.of(defaultName, DeployLayout.linux(defaultName).adminName()));
        installerOptions().forEach(option -> names.add("--" + option));
        return languageAnd(names);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6092")
    @ParameterizedTest
    @MethodSource("installerNameCases")
    @DisplayName("DOC-031 the README names the two services and documents every option of the installer (the options of deploy/install.sh and of render-deploy, derived from the code) as a code span")
    void readmeDocumentsTheInstaller(Language language, String name) {
        boolean documented = language.guide().codeSpans().stream()
                .anyMatch(span -> span.equals(name) || span.startsWith(name + "="));

        assertThat(documented).as("a code span of the README for %s", name).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6093")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("PCS-023 (replaces) the README option table shows --mcp-host and --admin-host as one host name each, no comma list")
    void readmeShowsOneHostNameForEachService(Language language) {
        assertThat(language.guide().codeSpans()).anyMatch("--mcp-host=<host>"::equals)
                .anyMatch("--admin-host=<host>"::equals)
                .noneMatch(span -> (span.startsWith("--mcp-host=") || span.startsWith("--admin-host=")) && span.contains("[,"))
                .noneMatch(span -> span.startsWith("render-deploy ") && span.contains("[,<host>...]"))
                .noneMatch(span -> span.startsWith("prepare-host ") && span.contains("[,<host>...]"));
    }

    // ---- what the text must say, derived from the code ----

    static Stream<Arguments> moduleCases() {
        return languageAnd(modules());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6096")
    @ParameterizedTest
    @MethodSource("moduleCases")
    @DisplayName("DOC-012 every Gradle module of settings.gradle.kts is named in the README as a code span")
    void everyModuleIsNamed(Language language, String module) {
        assertThat(language.guide().codeSpans()).contains(module);
    }

    static Stream<Arguments> clientCases() {
        return languageAnd(Repository.subdirectories("clients").stream().map(directory -> "clients/" + directory).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6097")
    @ParameterizedTest
    @MethodSource("clientCases")
    @DisplayName("DOC-013 every client directory below clients/ is named in the README")
    void everyClientDirectoryIsNamed(Language language, String directory) {
        assertThat(language.guide().text()).contains(directory);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6099")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-015 every configuration key written as a code span exists: its prefix is a @ConfigurationProperties prefix and each further segment is a component of the declaring file, or it is a deprecated setting of Deprecations")
    void documentedConfigurationKeysExist(Language language) {
        List<Declaration> declarations = declarations();
        // a deprecated setting is still accepted and no longer has a component: the list of deprecations declares it
        List<String> deprecated = Deprecations.PRODUCT.of(Deprecation.Kind.SETTING).stream().map(Deprecation::name).toList();
        List<String> unknown = language.guide().codeSpans().stream().filter(span -> KEY.matcher(span).matches())
                .filter(key -> !deprecated.contains(key))
                .filter(key -> declarations.stream().noneMatch(declaration -> declaration.declares(key))).toList();

        assertThat(unknown).isEmpty();
    }

    static Stream<Arguments> requiredKeyCases() {
        return languageAnd(REQUIRED_KEYS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6100")
    @ParameterizedTest
    @MethodSource("requiredKeyCases")
    @DisplayName("DOC-016 the deploy settings are documented: tokens, agent-token, driver directory, OIDC owners, global-delay, JDBC url, schema name")
    void deploySettingsAreDocumented(Language language, String key) {
        assertThat(language.guide().codeSpans()).contains(key);
    }

    // ---- licence (DOC-033) ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6101")
    @Test
    @DisplayName("DOC-033 LICENSE is the text of the GNU Affero General Public License version 3 and not the MIT License")
    void licenseIsTheAgplText() {
        String text = Repository.read("LICENSE");

        assertThat(text).startsWith("                    GNU AFFERO GENERAL PUBLIC LICENSE\n                       Version 3, 19 November 2007\n");
        assertThat(text).contains("END OF TERMS AND CONDITIONS").contains("13. Remote Network Interaction; Use with the GNU General Public License.")
                .doesNotContain("MIT License");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6102")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-033 the README links the license and the guide documents AGPL-3.0-or-later, earlier MIT releases, and copyright")
    void readmeStatesTheLicense(Language language) {
        String heading = language == Language.EN ? "License" : "라이선스";
        String section = language.guide().part(heading).text();

        assertThat(language.readme().part(heading).links()).contains("LICENSE");
        assertThat(section).contains("`AGPL-3.0-or-later`").contains("Copyright (C) 2026 Jaeseong Song").contains("](../LICENSE)")
                .contains("MIT").contains("v1.0.0").contains("v1.1.0").doesNotContain("up to 1.x").doesNotContain("1.x까지");
        assertThat(section.lines().filter(line -> !line.isBlank()).toList()).hasSizeGreaterThan(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6104")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the License section of the guide says that the admin web links to the source code through ledger.source.url, which a modified version points at its own source")
    void licenseNamesTheSourceLink(Language language) {
        String heading = language == Language.EN ? "License" : "라이선스";

        assertThat(language.guide().part(heading).text()).contains("`ledger.source.url`").contains("`http`");
    }

    // ---- the Java runtime and the build instruction (DOC-034) ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6106")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the installation guide of each language lists --java=<path> among the options of install.sh and says that the Java runtime is at a path every account can execute, not under /home")
    void javaRuntimeIsAtAPathEveryAccountCanExecute(Language language) {
        String installation = language.guide().part(language == Language.EN ? "Installation" : "설치").text();

        assertThat(installation).contains("| `--java=<path>` |").contains("`/home`");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6107")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-034 the jars for an installation are built with ./gradlew assemble (no test database needed); ./gradlew build stays in Build and test")
    void jarsAreBuiltWithAssemble(Language language) {
        String installation = language.guide().part(language == Language.EN ? "Installation" : "설치").text();
        String build = language.guide().part(language == Language.EN ? "Build and test" : "빌드와 시험").text();

        assertThat(installation).contains("`./gradlew assemble`").doesNotContain("`./gradlew build`로").doesNotContain("with `./gradlew build`");
        assertThat(build).contains("./gradlew build");
    }

    // ---- both languages say the same ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6108")
    @Test
    @DisplayName("DOC-017 README.md and README.ko.md have the same number of sections")
    void readmesHaveTheSameSections() {
        assertThat(Language.KO.readme().headings()).hasSameSizeAs(Language.EN.readme().headings());
        assertThat(Language.KO.guide().headings()).hasSameSizeAs(Language.EN.guide().headings());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6109")
    @Test
    @DisplayName("DOC-018 README.md and README.ko.md name the same code (the same set of code spans: tools, commands, keys, values)")
    void readmesNameTheSameCode() {
        assertThat(Language.KO.readme().codeSpans()).isEqualTo(Language.EN.readme().codeSpans());
        assertThat(Language.KO.guide().codeSpans()).isEqualTo(Language.EN.guide().codeSpans());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6110")
    @Test
    @DisplayName("DOC-019 README.md and README.ko.md hold the same code blocks (commands and examples are language neutral)")
    void readmesHoldTheSameCodeBlocks() {
        assertThat(Language.KO.readme().fences()).isEqualTo(Language.EN.readme().fences());
        assertThat(Language.KO.guide().fences()).isEqualTo(Language.EN.guide().fences());
    }

    // ---- links and build instructions ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6111")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-020 every relative link in the README and guide points to a file or directory of the repository")
    void relativeLinksResolve(Language language) {
        assertRelativeLinks(language.readme(), language.readmeFile());
        for (String file : language.guideFiles()) {
            assertRelativeLinks(Markdown.of(Repository.read(file)), file);
        }
    }

    private static void assertRelativeLinks(Markdown markdown, String document) {
        List<String> missing = markdown.links().stream()
                .filter(link -> !link.startsWith("http") && !link.startsWith("#") && !link.startsWith("mailto:"))
                .map(link -> link.contains("#") ? link.substring(0, link.indexOf('#')) : link)
                .filter(link -> !Repository.exists(Path.of(document).resolveSibling(link).normalize().toString())).toList();

        assertThat(missing).as("unresolved links in %s", document).isEmpty();
    }

    static Stream<Arguments> documentCases() {
        List<String> documents = new ArrayList<>(Repository.filesDirectlyIn("docs/release-notes").stream()
                .map(name -> "docs/release-notes/" + name).toList());
        documents.add(FORMAT);
        return languageAnd(documents);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6112")
    @ParameterizedTest
    @MethodSource("documentCases")
    @DisplayName("DOC-021 the guide links every release note and the release note format")
    void readmeLinksTheReleaseNotes(Language language, String document) {
        assertThat(language.guide().links()).contains(document.substring("docs/".length()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6113")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-022 the README gives the build command (./gradlew build) and the JDK of the Gradle toolchain")
    void readmeGivesTheBuildInstructions(Language language) {
        Matcher toolchain = Pattern.compile("JavaLanguageVersion\\.of\\((\\d+)\\)").matcher(Repository.read("build-logic/src/main/java/org/veridger/gradle/JavaModulePlugin.java"));
        assertThat(toolchain.find()).isTrue();
        String text = language.guide().text();

        assertThat(text).contains("./gradlew build").contains("JDK " + toolchain.group(1));
    }

    // ---- release note format and release notes ----

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6114")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-023 RELEASE_NOTES_FORMAT.md holds an English and a Korean part in one file, each with a table of sections, each in its own language")
    void formatHoldsBothLanguages(Language language) {
        Markdown part = format().part(language.partHeading());

        assertThat(part.tables()).as("tables of %s", language).isNotEmpty();
        assertThat(part.tables().getFirst().firstHeader()).isEqualTo(language.sectionHeader());
        assertThat(part.hasHangul()).isEqualTo(language.writtenInHangul());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6115")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("DOC-024 the format names the sections of a release note: Highlights, Upgrading & Breaking Changes, Security, Added, Changed, Deprecated, Removed, Fixed, Compatibility & Full Changelog (and the same nine in Korean)")
    void formatNamesTheSections(Language language) {
        List<String> sections = format().part(language.partHeading()).tables().getFirst().firstCellNames();

        assertThat(sections).containsExactlyElementsOf(language.sections());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6130")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("PCS-051 the READMEs and the header of install.cmd say that the secrets of Windows are the installing user's with read for the accounts of the services, that nothing is handed over, and that the installer is run again as the same user; none says that another administrator is kept out")
    void pcs051_theWindowsSecretsAreTheInstallingUsersWithReadForTheServices(Language language) {
        String readme = language.guide().text();

        assertThat(readme).contains("LocalService").contains(language == Language.EN ? "same user" : "같은 사용자");
        assertThat(readme).contains(language == Language.EN ? "Nothing is handed over to the services" : "서비스에 넘기는 것은 없으므로");
        assertThat(readme.toLowerCase(java.util.Locale.ROOT)).doesNotContain("another administrator");
        assertThat(Repository.read("deploy/install.cmd")).contains("Run it again as the same user").contains("nothing is handed over");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6131")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("SPL-009 the guides tell the folders of the secrets (name, who reads, folder), the key folder beside the secret directory, that the file permissions do not separate the two services (one operating system user), and that the per-client lock settings are gone; the headers of both installers name the folders")
    void spl009_theSecretFoldersAreTold(Language language) {
        String readme = language.guide().text();

        assertThat(language.guide().codeSpans()).contains("common", "admin", "mcp", "<settings folder>/secrets",
                "<settings folder>/attachment-keys", "UNKNOWN_SECRET_NAME", "ledger.jdbc.password", "ledger.admin.token",
                "ledger.admin.agent-token", "ledger.mcp.token")
                .doesNotContain("ledger.import.source.password");
        assertThat(readme).doesNotContain("secrets/attachment-keys").doesNotContain("lockout.max-failures")
                .doesNotContain("lockout.lock-period");
        assertThat(readme).contains(language == Language.EN ? "one operating system user" : "같은 운영체제 사용자");
        assertThat(Repository.read("deploy/install.sh")).contains("(common, admin, mcp)").doesNotContain("mcp, tool");
        assertThat(Repository.read("deploy/install.cmd")).contains("(common, admin, mcp)").doesNotContain("mcp, tool");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7153")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("LGN-014 the guides name token-generate, SecureRandom and ledger.admin.token, none tells to remove the admin token and make it again, and the security text ties the 256 bits to a token that token-generate made")
    void lgn014_theAdminTokenIsMadeByTokenGenerate(Language language) {
        String readme = language.guide().text();

        assertThat(language.guide().codeSpans()).contains("token-generate", "SecureRandom", "ledger.admin.token")
                .doesNotContain("PGLEDGER_ADMIN_TOKEN");
        assertThat(readme).doesNotContain("token-generate ledger.admin.token --print").doesNotContain(language == Language.EN
                ? "Generate the admin token again" : "관리 토큰을 다시 만듭니다");
        assertThat(readme).doesNotContain(language == Language.EN ? "the admin token is 256 bits from" : "관리 토큰은 `SecureRandom` 256비트");
        assertThat(Repository.read("docs/administration" + (language == Language.KO ? ".ko.md" : ".md")))
                .contains(language == Language.EN ? "made by `token-generate` (256 bits from `SecureRandom`)"
                        : "`token-generate`가 만든 토큰(`SecureRandom` 256비트)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6132")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("PCS-050 the README defines the personal edition (one person, their own computer or server, the whole installation target trusted, loopback only, the network exposure the operator's) and names no reverse proxy, certificate authority, nginx, ACME, tls-issue, tls-renew or seal-host")
    void theReadmeDefinesThePersonalEditionAndNamesNoProxyProduct(Language language) {
        String readme = language.guide().text();

        assertThat(readme).contains(language == Language.EN ? "personal edition" : "개인판").contains("127.0.0.1");
        assertThat(readme.toLowerCase(java.util.Locale.ROOT)).doesNotContain("nginx", "acme", "let's encrypt", "certbot", "caddy", "traefik",
                "cloudflare", "tls-issue", "tls-renew", "seal-host", "--tls-acme", "--nginx-conf", "--tls-certificate", "--tls-key");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6133")
    @ParameterizedTest
    @MethodSource("clientCases")
    @DisplayName("client plugin READMEs (EN and KO) describe the host key signed attestation: the host-key command, its registration by the owner, the key folder and the refusals of an unregistered or unsigned call; no per-session key")
    void clientReadmesDescribeHostKeySigning(Language language, String directory) {
        String file = directory + "/" + (language == Language.EN ? "README.md" : "README.ko.md");
        String text = Repository.read(file);

        assertThat(text).as(file)
                .contains("ledger.mcp.token")
                .contains("HOST_ATTESTATION_REQUIRED")
                .contains("host-key")
                .contains("host-key-register")
                .contains("LEDGER_HOOK_KEY_DIR")
                .contains("ATTESTATION_UNSIGNED")
                .contains("ATTESTATION_SIGNATURE_INVALID")
                .doesNotContain("session-key")
                .doesNotContain("`key-register`");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6134")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the guide describes the signed attestation: token ala5, the host key and its commands, the key folder, and every refusal of the host proof; it never says that the hook stamps a plain <vendor>:<session-id>")
    void guideDescribesHostKeySigning(Language language) {
        String guide = language.guide().text();

        assertThat(guide).contains("ala5", "host-key <server>", "host-key-register", "host-key-revoke", "host-key-list",
                "LEDGER_HOOK_KEY_DIR", "ledger.attestation.window", "HOST_ATTESTATION_REQUIRED", "ATTESTATION_UNSIGNED",
                "ATTESTATION_MALFORMED", "ATTESTATION_SIGNATURE_INVALID", "ATTESTATION_BINDING_MISMATCH",
                "ATTESTATION_TIME_WINDOW", "SESSION_NOT_GRANTED")
                .doesNotContain("session-key")
                .doesNotContain("AuthorAttestationVerifier")
                .doesNotContain("hook stamps")
                .doesNotContain("host-stamped");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6135")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the README of each language says that the line of --stdin is UTF-8 and how Windows PowerShell 5.1 pipes text ($OutputEncoding: ASCII unless changed; UTF-8 without a byte order mark)")
    void theReadmeSaysHowAStdinSecretIsEncoded(Language language) {
        String readme = language.guide().text();

        assertThat(readme).contains("$OutputEncoding", "UTF8Encoding]::new($false)", "INVALID_ENCODING");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6136")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the README of each language names the settings directory of each host as the default of ledger.secrets.home (/etc/<name> on Linux, C:/ProgramData/<name>/etc on Windows)")
    void theReadmeNamesTheDefaultOfEachHost(Language language) {
        String readme = language.guide().text();

        assertThat(readme).contains("`/etc/veridger`", "`C:/ProgramData/veridger/etc`");
        assertThat(readme).doesNotContain("(the Windows installer gives its own)").doesNotContain("(Windows 설치기는 자기 것을 지정합니다)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6137")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the README of each language says that the programs set their own JVM to UTC, so a command needs no -Duser.timezone")
    void theReadmeSaysTheProgramsPinUtc(Language language) {
        String readme = language.guide().text();

        assertThat(readme).contains("-Duser.timezone=UTC");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6138")
    @Test
    @DisplayName("SECURITY.md and SECURITY.ko.md exist, cross-link each other, prohibit public issue reports, point to GitHub PVR, and are linked from READMEs")
    void securityPolicyExistsAndIsLinkedInBothLanguages() {
        String en = Repository.read("SECURITY.md");
        String ko = Repository.read("SECURITY.ko.md");

        // the supported release line is the minor line of this release (docs/compatibility.md, support): the release raises it
        ProductVersion version = ProductVersion.current();
        String line = "`" + version.major() + "." + version.minor() + ".x`";
        assertThat(en).contains("[한국어](SECURITY.ko.md)")
                .contains(line).contains("docs/compatibility.md")
                .containsIgnoringCase("do not report security vulnerabilities through public GitHub issues")
                .contains("https://github.com/jaeseongs95/veridger/security/advisories/new");
        assertThat(ko).contains("[English](SECURITY.md)")
                .contains(line).contains("docs/compatibility.ko.md")
                .contains("공개 GitHub Issue")
                .contains("https://github.com/jaeseongs95/veridger/security/advisories/new");

        String licenseHeadingEn = Language.EN.readme().part("License").text();
        String licenseHeadingKo = Language.KO.readme().part("라이선스").text();
        assertThat(licenseHeadingEn).contains("](SECURITY.md)");
        assertThat(licenseHeadingKo).contains("](SECURITY.ko.md)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6139")
    @Test
    @DisplayName("CONTRIBUTING and ADDITIONAL-TERMS document the no-external-PR/no-CLA policy and commercial licensing in both languages and are linked from READMEs")
    void contributingAndCommercialLicensePolicyAreDocumentedAndLinked() {
        String contributingEn = Repository.read("CONTRIBUTING.md");
        String contributingKo = Repository.read("CONTRIBUTING.ko.md");
        assertThat(contributingEn).contains("[한국어](CONTRIBUTING.ko.md)")
                .containsIgnoringCase("do not accept external pull requests")
                .contains("CLA")
                .contains("[SECURITY.md](SECURITY.md)");
        assertThat(contributingKo).contains("[English](CONTRIBUTING.md)")
                .contains("외부 Pull Request")
                .contains("CLA")
                .contains("[SECURITY.ko.md](SECURITY.ko.md)");

        String termsEn = Repository.read("ADDITIONAL-TERMS.md");
        String termsKo = Repository.read("ADDITIONAL-TERMS.ko.md");
        assertThat(termsEn).contains("[한국어](ADDITIONAL-TERMS.ko.md)")
                .contains("## Commercial Licensing")
                .doesNotContainIgnoringCase("licensed solely under");
        assertThat(termsKo).contains("[English](ADDITIONAL-TERMS.md)")
                .contains("## 상용 라이선스")
                .doesNotContain("단일 `AGPL-3.0-or-later`");

        String licenseHeadingEn = Language.EN.readme().part("License").text();
        String licenseHeadingKo = Language.KO.readme().part("라이선스").text();
        assertThat(licenseHeadingEn).contains("](CONTRIBUTING.md)").contains("](ADDITIONAL-TERMS.md#commercial-licensing)");
        assertThat(licenseHeadingKo).contains("](CONTRIBUTING.ko.md)").contains("](ADDITIONAL-TERMS.ko.md#상용-라이선스)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6140")
    @Test
    @DisplayName("Every internal Markdown #anchor link across root docs and docs/**/*.md resolves to a GitHub-slugified heading in its target file")
    void internalMarkdownAnchorsResolve() {
        List<Path> markdownFiles = new ArrayList<>();
        for (String rootDoc : List.of("README.md", "README.ko.md", "SECURITY.md", "SECURITY.ko.md",
                "CONTRIBUTING.md", "CONTRIBUTING.ko.md", "ADDITIONAL-TERMS.md", "ADDITIONAL-TERMS.ko.md")) {
            if (Repository.exists(rootDoc)) {
                markdownFiles.add(Repository.resolve(rootDoc).toAbsolutePath().normalize());
            }
        }
        for (Path doc : Repository.files("docs", ".md")) {
            markdownFiles.add(doc.toAbsolutePath().normalize());
        }
        assertThat(markdownFiles).hasSizeGreaterThan(60);

        Map<Path, Set<String>> slugsByFile = new HashMap<>();
        List<String> broken = new ArrayList<>();
        Path repoRoot = Repository.resolve("").toAbsolutePath().normalize();

        for (Path source : markdownFiles) {
            Markdown md = Markdown.of(Repository.read(source));
            for (String link : md.linksOutsideCodeSpans()) {
                if (EXTERNAL_LINK.matcher(link).lookingAt()) {
                    continue;
                }
                int hash = link.indexOf('#');
                if (hash < 0) {
                    continue;
                }
                String targetPart = link.substring(0, hash);
                String rawFragment = link.substring(hash + 1);
                String fragment = URLDecoder.decode(rawFragment.replace("+", "%2B"), StandardCharsets.UTF_8)
                        .toLowerCase(Locale.ROOT);
                Path target = targetPart.isEmpty()
                        ? source
                        : source.resolveSibling(targetPart).toAbsolutePath().normalize();
                if (!java.nio.file.Files.isRegularFile(target)) {
                    broken.add(repoRoot.relativize(source) + ": missing anchor target for " + link);
                    continue;
                }
                Set<String> slugs = slugsByFile.computeIfAbsent(target,
                        p -> Markdown.of(Repository.read(p)).headingSlugs());
                if (!slugs.contains(fragment)) {
                    broken.add(repoRoot.relativize(source) + ": broken anchor " + link);
                }
            }
        }
        assertThat(broken).as("broken internal Markdown #anchor links").isEmpty();

        // Negative control verifying Korean/English slugification and duplicate heading suffixes.
        Markdown sample = Markdown.of("""
                # Upgrading & Breaking Changes
                #### Windows 설치기의 알려진 한계
                ### Security
                ### Security
                """);
        assertThat(sample.headingSlugs())
                .contains("upgrading--breaking-changes", "windows-설치기의-알려진-한계", "security", "security-1")
                .doesNotContain("windows-설치기의-알려진-제한");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5865")
    @Test
    @DisplayName("v17 upgrade path, attested tool counts, CLI message bundles, and documented NDJSON examples match live code constants")
    void v17DocsAndMessagesMatchCodeConstants() throws IOException {
        var path = org.veridger.database.schema.UpgradePath.CURRENT;
        String minRel = path.minimumRelease();
        String minVer = "V" + path.minimumVersion();
        for (String doc : List.of("README.md", "README.ko.md", "docs/compatibility.md", "docs/compatibility.ko.md",
                "docs/installation.md", "docs/installation.ko.md", "docs/operations.md", "docs/operations.ko.md")) {
            String text = Repository.read(doc);
            assertThat(text).as(doc).contains(minRel, minVer);
        }

        int attested = ToolContract.WRITE.size() + ToolContract.ATTACHMENT.size() + ToolContract.READ.size();
        int writes = ToolContract.WRITE.size();
        for (String doc : List.of("docs/mcp.md", "docs/mcp.ko.md", "docs/client-hooks.md", "docs/client-hooks.ko.md",
                "docs/compatibility.md", "docs/compatibility.ko.md")) {
            assertThat(Repository.read(doc)).as(doc).contains(Integer.toString(attested));
        }
        for (String clientReadme : List.of("clients/claude/README.md", "clients/claude/README.ko.md",
                "clients/codex/README.md", "clients/codex/README.ko.md",
                "clients/antigravity/README.md", "clients/antigravity/README.ko.md")) {
            assertThat(Repository.read(clientReadme)).as(clientReadme).contains("test_case_save");
            if (clientReadme.endsWith(".ko.md")) {
                assertThat(Repository.read(clientReadme)).as(clientReadme).contains(writes + "종");
            }
        }

        for (Bundles bundleName : Bundles.values()) {
            Properties props = bundleName.load();
            assertThat(props.getProperty("tests.problem.UNKNOWN_FORMAT_VERSION")).as(bundleName.name())
                    .contains(Integer.toString(org.veridger.testformat.TestNdjsonReader.FORMAT_VERSION));
            if (!path.requireReleaseMark()) {
                assertThat(props.getProperty("error.UPGRADE_PATH_REFUSED")).as(bundleName.name())
                        .doesNotContain("mark that a completed migrate")
                        .doesNotContain("남기는 표지가 없습니다");
            }
        }

        // the examples of a manifest and of results in the two administration documents are read as files of this version
        for (String adminDoc : List.of("docs/administration.md", "docs/administration.ko.md")) {
            String text = Repository.read(adminDoc);
            List<String> jsonLines = text.lines().filter(l -> l.startsWith("{\"format_version\":")).toList();
            assertThat(jsonLines).as("NDJSON examples in " + adminDoc).hasSize(3);
            String manifestSample = jsonLines.get(0) + "\n" + jsonLines.get(1) + "\n";
            String resultSample = jsonLines.get(0) + "\n" + jsonLines.get(2) + "\n";
            var manifestRecords = parseNdjson(manifestSample);
            assertThat(manifestRecords).anySatisfy(r -> assertThat(r).isInstanceOf(
                    org.veridger.testformat.TestRecord.TestLine.class));
            var resultRecords = parseNdjson(resultSample);
            assertThat(resultRecords).anySatisfy(r -> assertThat(r).isInstanceOf(
                    org.veridger.testformat.TestRecord.ResultLine.class));
        }
    }

    private static List<org.veridger.testformat.TestRecord> parseNdjson(String sample) throws IOException {
        var records = new ArrayList<org.veridger.testformat.TestRecord>();
        int count = org.veridger.testformat.TestNdjsonReader.read(
                new java.io.ByteArrayInputStream(sample.getBytes(StandardCharsets.UTF_8)),
                records::add);
        assertThat(count).isEqualTo(1);
        return records;
    }
}
