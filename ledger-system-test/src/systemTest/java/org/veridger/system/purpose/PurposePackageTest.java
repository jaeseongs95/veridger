// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.PoolEntry;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;

/** The tests of the purposes cover them all, and they stay outside the product: what they see is what people and agents see. */
@VeridgerKind("E2E")
class PurposePackageTest {

    /** A class of the product, or one that leads to its database, as compiled code names it; the waits of the tests are neither. */
    private static final Pattern INSIDE = Pattern.compile("org/veridger/(?!testing/Waits\\b)[\\w/$]+|javax?/sql/\\w+"
            + "|org/postgresql/\\w+");

    /** The marks that any test with a test case carries: its kind and its number. They are for the tests of the users too. */
    private static final Set<String> MARKS = Set.of("org/veridger/adapter/junit5/VeridgerKind",
            "org/veridger/adapter/junit5/VeridgerCase");

    /** What turns a test off, or lets it end without a result, as compiled code names it. */
    private static final Pattern TURNS_OFF = Pattern.compile("org/junit/jupiter/api/(?:Disabled|condition/|Assumptions)[\\w/$]*"
            + "|org/junit/jupiter/api/extension/\\w*Condition\\w*|org/opentest4j/(?:TestAborted|TestSkipped)\\w*"
            + "|org/assertj/core/api/\\w*Assumptions\\w*");

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0094")
    @Test
    @DisplayName("the tests of the purposes use no class of the product but the marks of a test case, and no database")
    void theTestsStayOutsideTheProduct() throws IOException, URISyntaxException {
        String own = PurposePackageTest.class.getPackageName().replace('.', '/') + "/";
        Set<String> used = named(INSIDE);

        assertThat(used).as("the scan reads the classes").contains(own + "Session");
        assertThat(used.stream().filter(name -> !name.startsWith(own) && !MARKS.contains(name)))
                .containsExactly(InstalledProduct.class.getName().replace('.', '/'));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0095")
    @Test
    @DisplayName("each purpose of the product is shown by tests, and none of them is turned off")
    void eachPurposeIsShown() throws IOException, URISyntaxException {
        Map<Purpose, List<String>> shown = new EnumMap<>(Purpose.class);
        for (Path file : classFiles()) {
            Class<?> type = classOf(file);
            ShowsPurpose purpose = type.getAnnotation(ShowsPurpose.class);
            if (purpose != null) {
                Stream.of(type.getDeclaredMethods()).filter(PurposePackageTest::isTest)
                        .forEach(test -> shown.computeIfAbsent(purpose.value(), _ -> new ArrayList<>()).add(test.getName()));
            }
        }

        assertThat(shown.keySet()).as("the purposes that have tests").containsExactly(Purpose.values());
        assertThat(named(TURNS_OFF)).as("what turns tests off").isEmpty();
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

    /** Every name in the compiled classes of this package that the pattern finds. */
    private static Set<String> named(Pattern pattern) throws IOException, URISyntaxException {
        Set<String> names = new TreeSet<>();
        for (Path file : classFiles()) {
            for (PoolEntry entry : ClassFile.of().parse(file).constantPool()) {
                if (entry instanceof Utf8Entry text) {
                    pattern.matcher(text.stringValue()).results().map(MatchResult::group).forEach(names::add);
                }
            }
        }
        return names;
    }

    private static List<Path> classFiles() throws IOException, URISyntaxException {
        Path classes = Path.of(PurposePackageTest.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve(PurposePackageTest.class.getPackageName().replace('.', '/'));
        try (Stream<Path> files = Files.list(classes)) {
            return files.filter(path -> path.toString().endsWith(".class")).toList();
        }
    }
}
