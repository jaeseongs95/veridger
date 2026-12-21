// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.value.TestCaseText;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * tests-scan against the contract vectors of the test manifest (adapters/contract/manifest-vectors.json) that every producer is
 * held to: the test_ref and the case_kind of the Java sources it reads itself, and the cleaning of the text fields and the tags
 * of a case. The JS and Python sources are read by the discoverers of those languages ({@code LanguageDiscoveryProcessTest}).
 */
class ManifestContractVectorsTest {

    static JsonNode vectors() throws IOException {
        try (InputStream in = ManifestContractVectorsTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("the contract vectors adapters/contract/manifest-vectors.json").isNotNull();
            return JsonMapper.builder().build().readTree(in);
        }
    }

    /** A text of the vectors: a string, null, or {"before": b, "repeat": s, "count": n, "then": t}. */
    static @Nullable String text(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.asString();
        }
        String before = node.has("before") ? node.get("before").asString() : "";
        String then = node.has("then") ? node.get("then").asString() : "";
        return before + node.get("repeat").asString().repeat(node.get("count").asInt()) + then;
    }

    static List<@Nullable String> texts(JsonNode array) {
        List<@Nullable String> out = new ArrayList<>();
        array.forEach(item -> out.add(text(item)));
        return out;
    }

    /** The expected cases of an entry of testRefs as "test_ref | case_kind". */
    static List<String> expectedCases(JsonNode entry) {
        List<String> out = new ArrayList<>();
        entry.get("cases").forEach(c -> out.add(c.get("testRef").asString() + " | " + c.get("kind").asString()));
        return out;
    }

    static String describe(CaseLine line) {
        return line.testRef().value() + " | " + line.caseKind();
    }

    @Test
    @DisplayName("the Java sources of the vectors give the test_ref and the case_kind the contract names: the default key, a declared key, a declared or inherited kind, else the kind of the path")
    void theJavaScannerNamesTheCasesOfTheVectors() throws IOException {
        JsonNode testRefs = vectors().get("testRefs");
        TestKindMap kinds = TestKindMap.parse(testRefs.get("kindMap").asString());
        int checked = 0;
        for (JsonNode entry : testRefs.get("java")) {
            List<String> found = new ArrayList<>();
            for (ScannedTestCase scanned : JavaSourceTestScanner.scan(entry.get("source").asString(), entry.get("path").asString())) {
                found.add(describe(scanned.toCaseLine(null, kinds, 2L)));
            }
            assertThat(found).as(entry.get("name").asString()).containsExactlyElementsOf(expectedCases(entry));
            checked += found.size();
        }
        assertThat(checked).isGreaterThanOrEqualTo(7);
    }

    @Test
    @DisplayName("the text fields of a case are cleaned as the vectors say: NFC, the characters a field may not hold dropped, trimmed, clipped in code points and trimmed again")
    void theTextOfACaseIsCleanedAsTheVectorsSay() throws IOException {
        JsonNode vectors = vectors();
        JsonNode limits = vectors.get("limits");
        assertThat(limits.get("maxTitleChars").asInt()).isEqualTo(TestCaseText.MAX_TITLE);
        assertThat(limits.get("maxPurposeChars").asInt()).isEqualTo(TestCaseText.MAX_PURPOSE);
        assertThat(limits.get("maxPathChars").asInt()).isEqualTo(ScannedTestCase.MAX_PATH_CHARS);
        assertThat(limits.get("maxTagCount").asInt()).isEqualTo(ScannedTestCase.MAX_TAG_COUNT);
        assertThat(limits.get("maxTagsJoinedChars").asInt()).isEqualTo(ScannedTestCase.MAX_TAGS_JOINED_CHARS);
        Map<String, Function<@Nullable String, @Nullable String>> cleaners = Map.of(
                "title", input -> ScannedTestCase.sanitizeSingleLineProse(input, TestCaseText.MAX_TITLE),
                "purpose", input -> ScannedTestCase.sanitizeMultiLineProse(input, TestCaseText.MAX_PURPOSE),
                "path", ScannedTestCase::sanitizePath);
        int checked = 0;
        for (JsonNode vector : vectors.get("caseText").get("fields")) {
            String field = vector.get("field").asString();
            Function<@Nullable String, @Nullable String> cleaner = cleaners.get(field);
            if (cleaner == null) {
                throw new IllegalArgumentException("a field the vectors should not name: " + field);
            }
            String cleaned = cleaner.apply(text(vector.get("input")));
            assertThat(cleaned).as(vector.get("name").asString()).isEqualTo(text(vector.get("expect")));
            checked++;
        }
        assertThat(checked).isGreaterThanOrEqualTo(9);
    }

    @Test
    @DisplayName("the tags of a case are cleaned and bounded as the vectors say, the joined length counted in code points as the server counts it")
    void theTagsOfACaseFollowTheVectors() throws IOException {
        JsonNode caseText = vectors().get("caseText");
        for (JsonNode vector : caseText.get("tags")) {
            assertThat(ScannedTestCase.normalizeTags(texts(vector.get("tags")))).as(vector.get("name").asString())
                    .containsExactlyElementsOf(nonNullTexts(vector.get("expect")));
        }
        for (JsonNode vector : caseText.get("invalidTags")) {
            List<@Nullable String> tags = texts(vector.get("tags"));
            assertThatThrownBy(() -> ScannedTestCase.normalizeTags(tags)).as(vector.get("why").asString())
                    .isInstanceOfAny(IllegalArgumentException.class, ValidationException.class);
        }
        assertThat(caseText.get("invalidTags")).hasSizeGreaterThanOrEqualTo(2);
    }

    private static List<String> nonNullTexts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(Objects.requireNonNull(text(item))));
        return out;
    }
}
