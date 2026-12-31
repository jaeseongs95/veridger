// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The tests of the purposes cover them all, and they stay outside the product: what they see is what people and agents see. */
@VeridgerKind("E2E")
class PurposePackageTest {

    /** The folder of the compiled classes of this module: each purpose is in a package below it. */
    private static final String MODULE = "org/veridger/system/";

    /**
     * A class of the product as compiled code names it. The classes of this module, the support of all tests and the marks that any
     * test with a test case carries, those of the users of the product too, are none.
     */
    private static final Pattern PRODUCT = Pattern.compile("org/veridger/(?!system/|testing/|adapter/junit5/Veridger(?:Kind|Case)\\b)"
            + "[\\w/$]+");

    /** A class that leads to the database of the product past the product. */
    private static final Pattern DATABASE = Pattern.compile("org/veridger/testing/database/\\w+|" + MODULE + "OwnerDatabase"
            + "|javax?/sql/\\w+|org/postgresql/\\w+");

    /**
     * The classes that may lead to the database: the shared installation, which needs the accounts to install and drops its schema at
     * the end, the test of the installation itself, which looks at what the commands of the owner left in the database, and what
     * these two look with, and the test of the services on a real host, which installs a schema of its own and drops it. A test
     * that shows what the product does for people and agents is none of them.
     */
    private static final Set<String> AT_THE_DATABASE = Set.of("InstalledProduct", "PackagedProductSystemTest", "OwnerDatabase",
            "ServiceAccountSystemTest");

    /** What turns a test off, or lets it end without a result, as compiled code names it. */
    private static final Pattern TURNS_OFF = Pattern.compile("org/junit/jupiter/api/(?:Disabled|condition/|Assumptions)[\\w/$]*"
            + "|org/junit/jupiter/api/extension/\\w*Condition\\w*|org/opentest4j/(?:TestAborted|TestSkipped)\\w*"
            + "|org/assertj/core/api/\\w*Assumptions\\w*");

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0094")
    @Test
    @DisplayName("no system test and none of their helpers uses a class of the product but the marks of a test case, and none but the installation reaches the database")
    void theTestsStayOutsideTheProduct() throws IOException, URISyntaxException {
        List<Path> all = classFiles("");

        assertThat(all).as("the scan reads the classes").extracting(PurposePackageTest::topLevel)
                .contains("purpose.Session", "AgentAddressSystemTest", "InstalledProduct");
        assertThat(named(PRODUCT, all)).as("the classes of the product that the tests use").isEmpty();
        assertThat(all.stream().filter(file -> !named(DATABASE, List.of(file)).isEmpty()).map(PurposePackageTest::topLevel).distinct())
                .as("the classes that reach the database").containsExactlyInAnyOrderElementsOf(AT_THE_DATABASE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0095")
    @Test
    @DisplayName("each purpose of the product is shown by tests, and none of them is turned off")
    void eachPurposeIsShown() throws IOException, URISyntaxException {
        Map<Purpose, List<String>> shown = new EnumMap<>(Purpose.class);
        for (Path file : classFiles("purpose")) {
            Class<?> type = classOf(file);
            ShowsPurpose purpose = type.getAnnotation(ShowsPurpose.class);
            if (purpose != null) {
                Stream.of(type.getDeclaredMethods()).filter(PurposePackageTest::isTest)
                        .forEach(test -> shown.computeIfAbsent(purpose.value(), _ -> new ArrayList<>()).add(test.getName()));
            }
        }

        assertThat(shown.keySet()).as("the purposes that have tests").containsExactly(Purpose.values());
        assertThat(named(TURNS_OFF, classFiles("purpose"))).as("what turns tests off").isEmpty();
    }

    private static boolean isTest(Method method) {
        return method.isAnnotationPresent(Test.class) || method.isAnnotationPresent(ParameterizedTest.class);
    }

    private static Class<?> classOf(Path file) {
        String name = file.getFileName().toString();
        try {
            return Class.forName(PurposePackageTest.class.getPackageName() + "." + name.substring(0, name.lastIndexOf('.')));
        } catch (ClassNotFoundException impossible) {
            throw new IllegalStateException("the class file " + file + " is on the class path", impossible);
        }
    }

    /** The class of a file, or the one that it is nested in, as the module names it. */
    private static String topLevel(Path file) {
        String path = file.toString().replace('\\', '/');
        return path.substring(path.lastIndexOf(MODULE) + MODULE.length()).split("[$.]", 2)[0].replace('/', '.');
    }

    /** Every name in the compiled classes that the pattern finds; a text that the code only handles is no name. */
    private static Set<String> named(Pattern pattern, List<Path> files) {
        Set<String> names = new TreeSet<>();
        for (Path file : files) {
            List<PoolEntry> pool = pool(file);
            Set<Integer> texts = pool.stream().filter(StringEntry.class::isInstance).map(entry -> ((StringEntry) entry).utf8().index())
                    .collect(Collectors.toSet());
            for (PoolEntry entry : pool) {
                if (entry instanceof Utf8Entry name && !texts.contains(name.index())) {
                    pattern.matcher(name.stringValue()).results().map(MatchResult::group).forEach(names::add);
                }
            }
        }
        return names;
    }

    private static List<PoolEntry> pool(Path file) {
        try {
            List<PoolEntry> entries = new ArrayList<>();
            ClassFile.of().parse(file).constantPool().forEach(entries::add);
            return entries;
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    /** The compiled classes of a package of this module and of the packages below it. */
    private static List<Path> classFiles(String below) throws IOException, URISyntaxException {
        Path classes = Path.of(PurposePackageTest.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve(MODULE).resolve(below);
        try (Stream<Path> files = Files.walk(classes)) {
            return files.filter(path -> path.toString().endsWith(".class")).toList();
        }
    }
}
