// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.files.PathGuards;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * tests-scan against the contract vectors of the test manifest (adapters/contract/manifest-vectors.json) that every producer is
 * held to: the tests of the Java sources, which it reads itself, what it refuses, and the names of a suite. The JS and Python
 * sources are read by the discoverers of those languages ({@code LanguageDiscoveryProcessTest}).
 */
@VeridgerKind("UNIT")
class ManifestContractVectorsTest {

    static JsonNode vectors() throws IOException {
        try (InputStream in = ManifestContractVectorsTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("the contract vectors adapters/contract/manifest-vectors.json").isNotNull();
            return JsonMapper.builder().build().readTree(in);
        }
    }

    static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(item -> texts.add(item.isString() ? item.asString()
                : item.required("repeat").asString().repeat(item.required("count").asInt())));
        return texts;
    }

    /** The tests that an entry of the vectors expects, each as its name, its kind and its numbers. */
    static List<String> expectedTests(JsonNode entry) {
        List<String> expected = new ArrayList<>();
        entry.required("tests").forEach(test -> expected.add(describe(test.required("name").asString(),
                test.required("kind").asString(), texts(test.required("caseIds")))));
        return expected;
    }

    static String describe(String name, String kind, List<String> caseIds) {
        return name + " " + kind + " " + caseIds;
    }

    private static TestCollection scan(JsonNode entry) {
        List<JavaSourceFile> files = new ArrayList<>();
        entry.required("files").forEach(file ->
                files.add(JavaSourceFile.parse(file.required("source").asString(), file.required("path").asString())));
        TestCollection collection = new TestCollection();
        new JavaTestFinder(files).addTo(collection, null);
        return collection;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7671")
    @Test
    @DisplayName("the Java sources of the vectors give the tests, the kinds and the numbers that the contract names")
    void theJavaSourcesGiveTheTestsOfTheVectors() throws IOException {
        JsonNode entries = vectors().required("sources").required("java");
        for (JsonNode entry : entries) {
            String title = entry.required("name").asString();
            TestCollection found = scan(entry);

            assertThat(found.problems(true)).as(title).isEmpty();
            assertThat(found.tests().stream().map(ManifestContractVectorsTest::describe)).as(title)
                    .containsExactlyElementsOf(expectedTests(entry));
        }
        assertThat(entries).isNotEmpty();
    }

    private static String describe(TestEntry test) {
        return describe(test.name(), Objects.requireNonNull(test.caseKind()), test.caseIds());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7672")
    @Test
    @DisplayName("the Java sources that the vectors refuse are refused, with every problem named")
    void theRefusedJavaSourcesNameTheirProblems() throws IOException {
        JsonNode entries = vectors().required("sources").required("refused").required("java");
        for (JsonNode entry : entries) {
            assertThat(String.join("\n", scan(entry).problems(true))).as(entry.required("why").asString())
                    .contains(texts(entry.required("mentions")));
        }
        assertThat(entries).isNotEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7673")
    @Test
    @DisplayName("a path that a person gives is refused or taken as the vectors say")
    void theGivenPathsFollowTheVectors() throws IOException {
        JsonNode paths = vectors().required("givenPaths");
        for (String refused : texts(paths.required("refused"))) {
            assertThatThrownBy(() -> PathGuards.userPath(refused)).as(refused).isInstanceOf(InvalidPathException.class);
        }
        for (String accepted : texts(paths.required("accepted"))) {
            assertThat(PathGuards.userPath(accepted)).as(accepted).isRelative();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7674")
    @Test
    @DisplayName("--suite takes the names that the vectors allow and no other")
    void theNameOfASuiteFollowsTheVectors() throws IOException {
        JsonNode suites = vectors().required("suites");
        for (String name : texts(suites.required("valid"))) {
            assertThat(TestsScanCommand.label(new DefaultApplicationArguments("--suite=" + name), "suite")).isEqualTo(name);
        }
        for (String name : texts(suites.required("invalid"))) {
            assertThatThrownBy(() -> TestsScanCommand.label(new DefaultApplicationArguments("--suite=" + name), "suite")).as(name)
                    .isInstanceOfSatisfying(UsageException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(ClientErrorCode.TESTS_SUITE_INVALID);
                        assertThat(refused.arguments()).containsExactly("--suite", name);
                    });
        }
        assertThat(TestsScanCommand.label(new DefaultApplicationArguments(), "suite")).isNull();
    }
}
