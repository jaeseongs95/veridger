// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.CodeUses;
import org.veridger.testing.CodeUses.Use;

/**
 * Rules for the test code of every module, read from the sources: every source set but main, and the main part of the test
 * platform, which holds test code only.
 * <ul>
 *   <li>a test waits for a condition, never for a fixed time: time passes through {@code Waits} of the test platform only;</li>
 *   <li>a small test that changes state of the whole JVM says so with {@code @Isolated} or {@code @ResourceLock}: the small tests
 *       of a module run their classes at the same time in one JVM;</li>
 *   <li>classes are imported for ArchUnit through the test platform only, which imports the classes of a package tree once per
 *       test JVM;</li>
 *   <li>a test leaves nothing that another one starts from: no test says in which order tests or test classes run, and no
 *       static field of a test changes, but the ones that JUnit fills.</li>
 * </ul>
 */
@VeridgerKind("UNIT")
class TestCodeRulesTest {

    /** A pause of a fixed time by {@code Thread}, {@code TimeUnit} or {@code LockSupport}, called or handed on. */
    private static final Pattern PAUSE = Pattern.compile(
            "(?:.*\\.)?(?:Thread\\.sleep|TimeUnit\\.[^.]+\\.sleep|LockSupport\\.park(?:Nanos|Until)?)");

    /** A change of state that the whole JVM shares. */
    private static final Pattern JVM_STATE = Pattern.compile(
            "(?:.*\\.)?System\\.(?:setProperty|clearProperty|setProperties|setOut|setErr|setIn)"
                    + "|(?:.*\\.)?(?:TimeZone|Locale)\\.setDefault"
                    + "|(?:.*\\.)?Security\\.(?:addProvider|insertProviderAt|removeProvider|setProperty)"
                    + "|.*\\.(?:addAppender|detachAppender|detachAndStopAllAppenders|setLevel)"
                    + "|(?:.*\\.)?DriverManager\\.(?:registerDriver|deregisterDriver|setLoginTimeout|setLogWriter)"
                    + "|(?:.*\\.)?Thread\\.setDefaultUncaughtExceptionHandler"
                    + "|(?:.*\\.)?(?:ProxySelector|CookieHandler|Authenticator|ResponseCache|HttpsURLConnection)\\.setDefault\\w*"
                    + "|(?:.*\\.)?setURLStreamHandlerFactory|(?:.*\\.)?OutputCaptureExtension\\.class");

    /** The declaration of a test that changes state of the JVM. */
    private static final Pattern DECLARED = Pattern.compile("@(?:.*\\.)?(?:Isolated|ResourceLock)");

    /** A way to say in which order tests run; the {@code @Order} of Spring, which orders beans, is another one. */
    private static final Pattern TEST_ORDER = Pattern.compile(
            "org\\.junit\\.jupiter\\.api\\.(?:\\*|Order\\b|TestMethodOrder|TestClassOrder|MethodOrderer|ClassOrderer)");

    /** A static field that is not final, with the annotations before it. */
    private static final Pattern CHANGING_STATIC = Pattern.compile("(?m)^[ \\t]*((?:@[\\w.]+(?:\\([^)\\n]*\\))?\\s+)*)"
            + "(?:(?:private|protected|public)[ \\t]+)?static[ \\t]+(?:volatile[ \\t]+)?"
            + "(?!(?:final|class|record|enum|interface|void|abstract|synchronized)\\b)"
            + "[\\w.]+(?:<[^()=;{]*>)?(?:\\[\\])*[ \\t]+\\w+[ \\t]*(?:=[^=;][^;]*)?;");

    /** What is no code: text blocks, texts, characters and comments. */
    private static final Pattern NOT_CODE = Pattern.compile(
            "(?s)\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*.*?\\*/");

    /** The fixtures of the rules of ArchUnit, which break rules on purpose, each with its number of changing static fields. */
    private static final Map<String, Integer> CHANGING_STATICS = Map.of(
            "ledger-test-platform/src/test/java/org/veridger/archfixture/BadCode.java", 1);

    /** An import of classes for ArchUnit. */
    private static final Pattern IMPORTER = Pattern.compile("new (?:.*\\.)?ClassFileImporter");

    private static final String WAITS = "ledger-test-platform/src/main/java/org/veridger/testing/Waits.java";
    private static final String HOOK_CLIENT_PROCESS = "ledger-hook-client/src/processTest/java/org/veridger/hookclient/";

    /**
     * The files that may pause, each with its number of pauses and the reason:
     * <ul>
     *   <li>{@code Waits} is the one way test code lets time pass;</li>
     *   <li>the stubs of the resident program in the process tests of the hook client are each copied alone into a jar of their
     *       own (the launcher starts a jar), so they have no test platform; they stay alive until the test ends them;</li>
     *   <li>the browser helper of the test platform stops a process group on the way out and must finish even when the thread is
     *       interrupted, which no wait of the platform does (each ends on an interrupt).</li>
     * </ul>
     */
    private static final Map<String, Integer> PAUSES = Map.of(
            WAITS, 2,
            HOOK_CLIENT_PROCESS + "HookClientStartDeadlineTest.java", 2,
            HOOK_CLIENT_PROCESS + "ResidentLauncherLifecycleTest.java", 1,
            "ledger-test-platform/src/browser/java/org/veridger/testing/browser/HeadlessBrowser.java", 1);

    /**
     * The state of the JVM that no test of the database layer changes, in any of its suites: the default time zone or locale, a
     * system property, the drivers of DriverManager. The layer is tested in the zones it must work in through the zone of the
     * database session and through a child JVM (JvmZoneTest), never by changing the JVM the other tests run in.
     */
    private static final Pattern DATABASE_TEST_GLOBALS = Pattern.compile(
            "(?:.*\\.)?(?:System\\.(?:setProperty|clearProperty|setProperties)|(?:TimeZone|Locale)\\.setDefault"
                    + "|DriverManager\\.(?:registerDriver|deregisterDriver|setLoginTimeout|setLogWriter))");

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

    /** What the rules look for in the test code of the repository, by the path of the file; parsed once for all of them. */
    private static final class Repository {

        static final List<String> FILES = testCode(BuildScriptRulesTest.repoRoot()).stream()
                .map(file -> relative(BuildScriptRulesTest.repoRoot(), file)).toList();
        static final Map<String, List<Use>> USES = uses();

        private static Map<String, List<Use>> uses() {
            Path root = BuildScriptRulesTest.repoRoot();
            Pattern any = Pattern.compile(Stream.of(PAUSE, JVM_STATE, DECLARED, IMPORTER, DATABASE_TEST_GLOBALS,
                    ChildEnvironmentRulesTest.PLAIN_CHANGE).map(Pattern::pattern).collect(Collectors.joining("|")));
            return CodeUses.in(FILES.stream().map(root::resolve).toList(), any).entrySet().stream()
                    .collect(Collectors.toMap(file -> relative(root, file.getKey()), Map.Entry::getValue));
        }
    }

    private static List<Use> matching(Pattern pattern, List<Use> uses) {
        return uses.stream().filter(use -> pattern.matcher(use.name()).matches()).toList();
    }

    /** The places of the pattern in the code of a file of the repository. */
    private static List<Use> placesIn(String file, Pattern pattern) {
        return matching(pattern, Repository.USES.getOrDefault(file, List.of()));
    }

    /** The places of the pattern in this source, which is written to the folder. */
    static List<String> found(Pattern pattern, Path folder, String source) throws IOException {
        Path file = Files.writeString(folder.resolve("Sample.java"), source);
        return CodeUses.in(List.of(file), pattern).getOrDefault(file, List.of()).stream().map(Use::toString).toList();
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** The files whose number of places of the pattern is not the allowed number (0 when not named). */
    static List<String> countsOff(Pattern pattern, Map<String, Integer> allowed) {
        assertThat(Repository.FILES).as("the test sources were found").hasSizeGreaterThan(500);
        List<String> problems = new ArrayList<>();
        for (String file : Repository.FILES) {
            List<Use> places = placesIn(file, pattern);
            int expected = allowed.getOrDefault(file, 0);
            if (places.size() != expected) {
                problems.add(file + " (allowed " + expected + "): " + places);
            }
        }
        return problems;
    }

    /** The places of the order of tests and of the changing static fields in this source. */
    static List<String> carriedOver(String source) {
        String code = NOT_CODE.matcher(source).replaceAll(match -> "\n".repeat((int) match.group().chars()
                .filter(c -> c == '\n').count()));
        List<String> places = new ArrayList<>();
        TEST_ORDER.matcher(code).results().forEach(found -> places.add(found.group()));
        // JUnit fills a @TempDir field and makes a @RegisterExtension one before any test runs
        CHANGING_STATIC.matcher(code).results()
                .filter(found -> !found.group(1).contains("@TempDir") && !found.group(1).contains("@RegisterExtension"))
                .forEach(found -> places.add(found.group().strip().replaceAll("\\s+", " ")));
        return places;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA801")
    @Test
    @DisplayName("no test source says in which order tests run or has a static field that changes, so that no test starts from what another one left")
    void noTestStartsFromWhatAnotherLeft() {
        Path root = BuildScriptRulesTest.repoRoot();
        assertThat(Repository.FILES).as("the test sources were found").hasSizeGreaterThan(500);
        List<String> problems = new ArrayList<>();
        for (String file : Repository.FILES) {
            try {
                List<String> places = carriedOver(Files.readString(root.resolve(file)));
                if (places.size() != CHANGING_STATICS.getOrDefault(file, 0)) {
                    problems.add(file + ": " + places);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA802")
    @Test
    @DisplayName("the rule finds the order annotations of JUnit and a static field that changes, and not the order of Spring beans, a final field, a temporary folder, a method, a text or a comment")
    void theRuleFindsWhatIsCarriedOver() {
        assertThat(carriedOver("""
                import org.junit.jupiter.api.Order;
                import org.junit.jupiter.api.TestMethodOrder;
                @org.junit.jupiter.api.TestClassOrder(ClassOrderer.OrderAnnotation.class)
                class Sample {
                    private static boolean filled;
                    static Map<String, Integer> seen = new HashMap<>();
                }
                """)).containsExactly("org.junit.jupiter.api.Order", "org.junit.jupiter.api.TestMethodOrder",
                "org.junit.jupiter.api.TestClassOrder", "private static boolean filled;",
                "static Map<String, Integer> seen = new HashMap<>();");
        assertThat(carriedOver("""
                import org.junit.jupiter.api.Test;
                import org.springframework.core.annotation.Order;
                class Sample {
                    private static final int ROWS = 5;
                    @TempDir
                    private static Path work;
                    static int counted() {
                        int here = 0; // static int there;
                        return here;
                    }
                    String text = "static int inText;";
                }
                """)).isEmpty();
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
        List<String> small = Repository.FILES.stream().filter(file -> file.contains("/src/test/java/")).toList();
        List<String> problems = small.stream().filter(file -> !placesIn(file, JVM_STATE).isEmpty() && placesIn(file, DECLARED).isEmpty())
                .map(file -> file + ": " + placesIn(file, JVM_STATE)).toList();
        assertThat(small).as("the small test sources were found").hasSizeGreaterThan(300);
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7252")
    @Test
    @DisplayName("ARC-043 no test source of the database layer, in any suite, changes the default time zone or locale, a system property or the drivers of DriverManager")
    void databaseTestsLeaveTheJvmAlone() {
        List<String> suites = Repository.FILES.stream().filter(file -> file.startsWith("ledger-database/src/")).toList();
        List<String> problems = suites.stream().filter(file -> !placesIn(file, DATABASE_TEST_GLOBALS).isEmpty())
                .map(file -> file + ": " + placesIn(file, DATABASE_TEST_GLOBALS)).toList();
        assertThat(suites).as("the test sources of the database layer were found").hasSizeGreaterThan(100);
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7253")
    @Test
    @DisplayName("ARC-043 the rule finds a change of the default zone or locale, of a system property and of DriverManager, and not a read of them, a text literal or a comment")
    void theDatabaseGlobalsRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        assertThat(found(DATABASE_TEST_GLOBALS, folder, """
                import static java.lang.System.setProperty;
                class Sample {
                    void changes() {
                        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
                        Locale . setDefault (Locale.KOREA);
                        setProperty("a", "b");
                        System.clearProperty("a");
                        java.sql.DriverManager
                                .registerDriver(driver);
                    }
                    void reads() {
                        TimeZone zone = TimeZone.getDefault();
                        String read = System.getProperty("a");
                        String code = "TimeZone.setDefault(x)"; // System.setProperty(a, b)
                    }
                }
                """)).containsExactly("4: TimeZone.setDefault", "5: Locale.setDefault", "6: java.lang.System.setProperty",
                "7: System.clearProperty", "8: java.sql.DriverManager.registerDriver");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5846")
    @Test
    @DisplayName("ARC-042 test code imports classes for ArchUnit through the test platform only (new ClassFileImporter in ArchitectureRules alone), which imports a package tree once per test JVM")
    void classesAreImportedThroughThePlatform() {
        assertThat(countsOff(IMPORTER, IMPORTERS)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5847")
    @Test
    @DisplayName("ARC-040 the pause rule finds Thread.sleep, its method reference, a TimeUnit sleep and a park, however the call is laid out and imported and whatever comment stands beside it, and not Waits, a text literal, a text block or a comment")
    void thePauseRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        assertThat(found(PAUSE, folder, """
                import static java.lang.Thread.sleep;
                import static java.util.concurrent.TimeUnit.MILLISECONDS;
                import static java.util.concurrent.locks.LockSupport.*;
                class Sample {
                    void pauses() {
                        // a comment with \"""
                        Thread.sleep(20);
                        String block = \"""
                            Thread.sleep(20);
                            \"""; Thread.sleep(21);
                        /* why */ Thread.sleep(22);
                        Thread
                                .sleep(Duration.ofMillis(5));
                        Runnable r = () -> later(Thread::sleep);
                        TimeUnit.MILLISECONDS.sleep(5);
                        sleep(5);
                        MILLISECONDS.sleep(5);
                        parkNanos(100);
                    }
                    /**
                     * {@code Thread.sleep(20)}
                     */
                    void waits() {
                        Waits.until(Duration.ofSeconds(1), () -> true);
                        String code = "Thread.sleep(20)"; // Thread.sleep(20)
                    }
                }
                """)).containsExactly("7: Thread.sleep", "10: Thread.sleep", "11: Thread.sleep", "12: Thread.sleep",
                "14: Thread.sleep", "15: TimeUnit.MILLISECONDS.sleep", "16: java.lang.Thread.sleep",
                "17: java.util.concurrent.TimeUnit.MILLISECONDS.sleep", "18: java.util.concurrent.locks.LockSupport.parkNanos");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5848")
    @Test
    @DisplayName("ARC-041 the rule finds each change of the JVM and the declarations, and not a read of a property")
    void theStateRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        String text = """
                @Isolated("why")
                @org.junit.jupiter.api.parallel.ResourceLock("system properties")
                // @Isolated
                @IsolatedSomething
                @ExtendWith(OutputCaptureExtension.class)
                class Sample {
                    void changes() {
                        System.setProperty("a", "b");
                        System.clearProperty("a");
                        System.setOut(capture);
                        TimeZone.setDefault(utc);
                        Locale.setDefault(Locale.ROOT);
                        Security.insertProviderAt(provider, 1);
                        root.addAppender(appender);
                        logger.setLevel(Level.DEBUG);
                        DriverManager.registerDriver(driver);
                    }
                    void reads() {
                        System.getProperty("a");
                        Locale.getDefault();
                    }
                }
                """;
        assertThat(found(JVM_STATE, folder, text)).containsExactly("5: OutputCaptureExtension.class", "8: System.setProperty",
                "9: System.clearProperty", "10: System.setOut", "11: TimeZone.setDefault", "12: Locale.setDefault",
                "13: Security.insertProviderAt", "14: root.addAppender", "15: logger.setLevel", "16: DriverManager.registerDriver");
        assertThat(found(DECLARED, folder, text)).containsExactly("1: @Isolated",
                "2: @org.junit.jupiter.api.parallel.ResourceLock");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5849")
    @Test
    @DisplayName("ARC-042 the import rule finds a new ClassFileImporter, and not the calls of the platform")
    void theImportRuleFindsTheImporter(@TempDir Path folder) throws IOException {
        assertThat(found(IMPORTER, folder, """
                class Sample {
                    JavaClasses c = new ClassFileImporter().importPackages("x");
                    Supplier<ClassFileImporter> made = ClassFileImporter::new;
                    JavaClasses d = ArchitectureRules.productionClasses("x");
                    JavaClasses e = ArchitectureRules.classesOf(A.class);
                }
                """)).containsExactly("2: new ClassFileImporter", "3: new ClassFileImporter");
    }
}
