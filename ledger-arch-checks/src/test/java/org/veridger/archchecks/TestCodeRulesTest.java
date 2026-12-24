// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Rules for the test code of every module, read from the sources: every source set but main, and the main part of the test
 * platform, which holds test code only.
 * <ul>
 *   <li>a test waits for a condition, never for a fixed time: time passes through {@code Waits} of the test platform only;</li>
 *   <li>a small test that changes state of the whole JVM says so with {@code @Isolated} or {@code @ResourceLock}: the small tests
 *       of a module run their classes at the same time in one JVM;</li>
 *   <li>classes are imported for ArchUnit through the test platform only, which imports the classes of a package tree once per
 *       test JVM.</li>
 * </ul>
 */
@VeridgerKind("UNIT")
class TestCodeRulesTest {

    /** A pause of a fixed time by {@code Thread} (also as a method reference), {@code TimeUnit} or {@code LockSupport}. */
    static final Pattern PAUSE = Pattern.compile(
            "\\bThread\\s*\\.\\s*sleep\\s*\\(|\\bThread\\s*::\\s*sleep\\b|\\bTimeUnit\\s*\\.\\s*\\w+\\s*\\.\\s*sleep\\s*\\("
                    + "|\\bLockSupport\\s*\\.\\s*park(?:Nanos|Until)?\\s*\\(");

    /** A change of state that the whole JVM shares. */
    static final Pattern JVM_STATE = Pattern.compile(
            "\\bSystem\\s*\\.\\s*(?:setProperty|clearProperty|setProperties|setOut|setErr|setIn)\\s*\\("
                    + "|\\b(?:TimeZone|Locale)\\s*\\.\\s*setDefault\\s*\\("
                    + "|\\bSecurity\\s*\\.\\s*(?:addProvider|insertProviderAt|removeProvider|setProperty)\\s*\\("
                    + "|\\.\\s*(?:addAppender|detachAppender|detachAndStopAllAppenders|setLevel)\\s*\\("
                    + "|\\bDriverManager\\s*\\.\\s*(?:registerDriver|deregisterDriver|setLoginTimeout|setLogWriter)\\s*\\("
                    + "|\\bThread\\s*\\.\\s*setDefaultUncaughtExceptionHandler\\s*\\("
                    + "|\\b(?:ProxySelector|CookieHandler|Authenticator|ResponseCache|HttpsURLConnection)\\s*\\.\\s*setDefault\\w*\\s*\\("
                    + "|\\bsetURLStreamHandlerFactory\\s*\\(|\\bOutputCaptureExtension\\b");

    /** The declaration of a test that changes state of the JVM. */
    static final Pattern DECLARED = Pattern.compile("@(?:org\\.junit\\.jupiter\\.api\\.parallel\\.)?(?:Isolated|ResourceLock)\\b");

    /** An import of classes for ArchUnit. */
    static final Pattern IMPORTER = Pattern.compile("\\bnew\\s+ClassFileImporter\\b");

    /** Text literals and line comments, which hold text but are not code. */
    private static final Pattern NOT_CODE = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|//.*$");

    private static final String WAITS = "ledger-test-platform/src/main/java/org/veridger/testing/Waits.java";
    private static final String HOOK_CLIENT_PROCESS = "ledger-hook-client/src/processTest/java/org/veridger/hookclient/";

    /**
     * The files that may pause, each with its number of pauses and the reason:
     * <ul>
     *   <li>{@code Waits} is the one way test code lets time pass;</li>
     *   <li>the stubs of the resident program in the process tests of the hook client are each copied alone into a jar of their
     *       own (the launcher starts a jar), so they have no test platform; they stay alive until the test ends them;</li>
     *   <li>the browser helper of the admin web stops a process group on the way out and must finish even when the thread is
     *       interrupted, which no wait of the platform does (each ends on an interrupt).</li>
     * </ul>
     */
    private static final Map<String, Integer> PAUSES = Map.of(
            WAITS, 2,
            HOOK_CLIENT_PROCESS + "HookClientCallBudgetTest.java", 1,
            HOOK_CLIENT_PROCESS + "HookClientStartDeadlineTest.java", 2,
            HOOK_CLIENT_PROCESS + "ResidentLauncherLifecycleTest.java", 2,
            "ledger-admin-web/src/test/java/org/veridger/admin/support/HeadlessBrowser.java", 1);

    /**
     * The state of the JVM that no test of the database layer changes, in any of its suites: the default time zone or locale, a
     * system property, the drivers of DriverManager. The layer is tested in the zones it must work in through the zone of the
     * database session and through a child JVM (JvmZoneTest), never by changing the JVM the other tests run in.
     */
    static final Pattern DATABASE_TEST_GLOBALS = Pattern.compile(
            "\\bSystem\\s*\\.\\s*(?:setProperty|clearProperty|setProperties)\\s*\\("
                    + "|\\b(?:TimeZone|Locale)\\s*\\.\\s*setDefault\\s*\\("
                    + "|\\bDriverManager\\s*\\.\\s*(?:registerDriver|deregisterDriver|setLoginTimeout|setLogWriter)\\s*\\(");

    /** The one file that imports classes: three imports, the two caches and the import of a few named classes. */
    private static final Map<String, Integer> IMPORTERS = Map.of(
            "ledger-test-platform/src/main/java/org/veridger/testing/ArchitectureRules.java", 3);

    /** The Java files of every source set but main of each module, and of the main part of the test platform. */
    static List<Path> testCode(Path root) {
        try (Stream<Path> modules = Files.list(root)) {
            List<Path> sources = new ArrayList<>();
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path src = module.resolve("src");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                boolean platform = "ledger-test-platform".equals(module.getFileName().toString());
                List<Path> sourceSets;
                try (Stream<Path> sets = Files.list(src)) {
                    sourceSets = sets.filter(Files::isDirectory)
                            .filter(dir -> platform || !"main".equals(dir.getFileName().toString()))
                            .sorted()
                            .toList();
                }
                for (Path sourceSet : sourceSets) {
                    Path java = sourceSet.resolve("java");
                    if (Files.isDirectory(java)) {
                        try (Stream<Path> files = Files.walk(java)) {
                            files.filter(file -> file.toString().endsWith(".java")).sorted().forEach(sources::add);
                        }
                    }
                }
            }
            return sources;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The places where the pattern is found in the code of this text, as {@code <line>: <text>}: text literals, text blocks,
     * line comments and the lines of a block or doc comment are left out.
     */
    static List<String> found(Pattern pattern, String text) {
        List<String> places = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        boolean inTextBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            int quotes = countTextBlockQuotes(line);
            if (inTextBlock) {
                inTextBlock = quotes % 2 == 0;
                continue;
            }
            if (quotes % 2 == 1) {
                line = line.substring(0, line.indexOf("\"\"\""));
                inTextBlock = true;
            }
            if (line.startsWith("*") || line.startsWith("/*")) {
                continue;
            }
            if (pattern.matcher(NOT_CODE.matcher(line).replaceAll("\"\"")).find()) {
                places.add((i + 1) + ": " + line);
            }
        }
        return places;
    }

    private static int countTextBlockQuotes(String line) {
        int count = 0;
        for (int at = line.indexOf("\"\"\""); at >= 0; at = line.indexOf("\"\"\"", at + 3)) {
            count++;
        }
        return count;
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The files whose number of places of the pattern is not the allowed number (0 when not named). */
    private static List<String> countsOff(Pattern pattern, Map<String, Integer> allowed) {
        Path root = BuildScriptRulesTest.repoRoot();
        List<Path> files = testCode(root);
        assertThat(files).as("the test sources were found").hasSizeGreaterThan(500);
        List<String> problems = new ArrayList<>();
        for (Path file : files) {
            String name = relative(root, file);
            List<String> places = found(pattern, read(file));
            int expected = allowed.getOrDefault(name, 0);
            if (places.size() != expected) {
                problems.add(name + " (allowed " + expected + "): " + places);
            }
        }
        return problems;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5844")
    @Test
    @DisplayName("ARC-040 no test code pauses for a fixed time (Thread.sleep, TimeUnit sleep, LockSupport park) but the waits of the test platform; the stubs copied alone into a jar and the stop of a browser group are named with their number of pauses")
    void testsWaitForConditions() {
        assertThat(countsOff(PAUSE, PAUSES)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5845")
    @Test
    @DisplayName("ARC-041 a small test source that changes state of the whole JVM (system properties, default time zone or locale, standard streams, security providers, appenders or levels of a logger, drivers, default handlers) declares @Isolated or @ResourceLock")
    void smallTestsDeclareTheirChangesOfTheJvm() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        int small = 0;
        for (Path file : testCode(root)) {
            String name = relative(root, file);
            if (!name.contains("/src/test/java/")) {
                continue;
            }
            small++;
            String text = read(file);
            boolean changes = !found(JVM_STATE, text).isEmpty();
            boolean declared = !found(DECLARED, text).isEmpty();
            if (changes && !declared) {
                problems.add(name + ": " + found(JVM_STATE, text));
            }
        }
        assertThat(small).as("the small test sources were found").isGreaterThan(300);
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7252")
    @Test
    @DisplayName("ARC-043 no test source of the database layer, in any suite, changes the default time zone or locale, a system property or the drivers of DriverManager")
    void databaseTestsLeaveTheJvmAlone() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        int suites = 0;
        for (Path file : testCode(root)) {
            String name = relative(root, file);
            if (!name.startsWith("ledger-database/src/")) {
                continue;
            }
            suites++;
            List<String> places = found(DATABASE_TEST_GLOBALS, read(file));
            if (!places.isEmpty()) {
                problems.add(name + ": " + places);
            }
        }
        assertThat(suites).as("the test sources of the database layer were found").isGreaterThan(100);
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7253")
    @Test
    @DisplayName("ARC-043 the rule finds a change of the default zone or locale, of a system property and of DriverManager, and not a read of them, a text literal or a comment")
    void theDatabaseGlobalsRuleFindsEveryForm() {
        String text = String.join("\n",
                "TimeZone.setDefault(TimeZone.getTimeZone(\"Asia/Seoul\"));",
                "Locale . setDefault (Locale.KOREA);",
                "System.setProperty(\"a\", \"b\");",
                "System.clearProperty(\"a\");",
                "DriverManager.registerDriver(driver);",
                "TimeZone zone = TimeZone.getDefault();",
                "String read = System.getProperty(\"a\");",
                "String code = \"TimeZone.setDefault(x)\"; // System.setProperty(a, b)");

        assertThat(found(DATABASE_TEST_GLOBALS, text)).hasSize(5);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5846")
    @Test
    @DisplayName("ARC-042 test code imports classes for ArchUnit through the test platform only (new ClassFileImporter in ArchitectureRules alone), which imports a package tree once per test JVM")
    void classesAreImportedThroughThePlatform() {
        assertThat(countsOff(IMPORTER, IMPORTERS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5847")
    @Test
    @DisplayName("ARC-040 the pause rule finds Thread.sleep, its method reference, a TimeUnit sleep and a park, and not Waits, a text literal, a text block, a comment or a line of a doc comment")
    void thePauseRuleFindsEveryForm() {
        String text = String.join("\n",
                "Thread.sleep(20);",
                "Thread .sleep (Duration.ofMillis(5));",
                "Runnable r = () -> later(Thread::sleep);",
                "TimeUnit.MILLISECONDS.sleep(5);",
                "LockSupport.parkNanos(100);",
                "Waits.until(Duration.ofSeconds(1), () -> true);",
                "String code = \"Thread.sleep(20)\"; // Thread.sleep(20)",
                "String block = \"\"\"",
                "    Thread.sleep(20);",
                "    \"\"\";",
                " * {@code Thread.sleep(20)}");
        assertThat(found(PAUSE, text)).containsExactly("1: Thread.sleep(20);", "2: Thread .sleep (Duration.ofMillis(5));",
                "3: Runnable r = () -> later(Thread::sleep);", "4: TimeUnit.MILLISECONDS.sleep(5);",
                "5: LockSupport.parkNanos(100);");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5848")
    @Test
    @DisplayName("ARC-041 the rule finds each change of the JVM and the declarations, and not a read of a property")
    void theStateRuleFindsEveryForm() {
        String text = String.join("\n",
                "System.setProperty(\"a\", \"b\");",
                "System.clearProperty(\"a\");",
                "System.setOut(capture);",
                "TimeZone.setDefault(utc);",
                "Locale.setDefault(Locale.ROOT);",
                "Security.insertProviderAt(provider, 1);",
                "root.addAppender(appender);",
                "logger.setLevel(Level.DEBUG);",
                "DriverManager.registerDriver(driver);",
                "@ExtendWith(OutputCaptureExtension.class)",
                "System.getProperty(\"a\");",
                "Locale.getDefault();");
        assertThat(found(JVM_STATE, text)).hasSize(10).noneMatch(place -> place.contains("getProperty") || place.contains("getDefault"));
        assertThat(found(DECLARED, "@Isolated(\"why\")\n@ResourceLock(\"system properties\")\n// @Isolated")).hasSize(2);
        assertThat(found(DECLARED, "@IsolatedSomething")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5849")
    @Test
    @DisplayName("ARC-042 the import rule finds a new ClassFileImporter, and not the calls of the platform")
    void theImportRuleFindsTheImporter() {
        assertThat(found(IMPORTER, """
                JavaClasses c = new ClassFileImporter().importPackages("x");
                JavaClasses d = ArchitectureRules.productionClasses("x");
                JavaClasses e = ArchitectureRules.classesOf(A.class);"""))
                .containsExactly("1: JavaClasses c = new ClassFileImporter().importPackages(\"x\");");
    }
}
