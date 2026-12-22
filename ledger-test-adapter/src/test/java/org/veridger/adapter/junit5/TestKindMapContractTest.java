// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The kind map of the JUnit adapter (and of the static scanner, which uses it) against the shared contract vectors. */
class TestKindMapContractTest {

    static JsonNode vectors() throws IOException {
        try (InputStream in = TestKindMapContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("the contract vectors adapters/contract/manifest-vectors.json").isNotNull();
            return JsonMapper.builder().build().readTree(in);
        }
    }

    @Test
    @DisplayName("every valid map of the contract vectors gives the expected kind for each path, and every invalid one is refused")
    void theKindMapFollowsTheContractVectors() throws IOException {
        JsonNode kindMap = vectors().get("kindMap");
        assertThat(kindMap.get("fileName").asString()).isEqualTo(TestKindMap.FILE_NAME);
        assertThat(kindMap.get("fallback").asString()).isEqualTo(TestKindMap.FALLBACK_KIND);
        int checked = 0;
        for (JsonNode valid : kindMap.get("valid")) {
            TestKindMap map = TestKindMap.parse(valid.get("text").asString());
            for (JsonNode c : valid.get("cases")) {
                assertThat(map.kindOf(c.get("path").asString())).as("%s: %s", valid.get("name").asString(),
                        c.get("path").asString()).isEqualTo(c.get("kind").asString());
                checked++;
            }
        }
        for (JsonNode invalid : kindMap.get("invalid")) {
            assertThatThrownBy(() -> TestKindMap.parse(invalid.get("text").asString()))
                    .as(invalid.get("why").asString()).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("line 1");
            checked++;
        }
        assertThat(checked).isGreaterThan(20);
    }

    @Test
    @DisplayName("a pattern of many wildcards is matched in a short time against a long path that it does not match")
    void manyWildcardsAreMatchedInAShortTime() {
        String longPath = "a/".repeat(400) + "b";
        Map<String, String> pathByPattern = Map.of(
                "**/a/".repeat(60) + "c", longPath,
                "**/".repeat(60) + "c", longPath,
                "**/*a*/".repeat(40) + "c", longPath,
                "*a".repeat(60) + "c", "a".repeat(900) + "b");
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> pathByPattern.forEach((pattern, path) -> {
            TestKindMap map = TestKindMap.parse(pattern + " = INT\n");
            assertThat(map.kindOf(path)).as(pattern).isEqualTo(TestKindMap.FALLBACK_KIND);
            assertThat(map.kindOf(path.substring(0, path.length() - 1) + "c")).as("%s, matching", pattern).isEqualTo("INT");
        }));
    }

    @Test
    @DisplayName("the discovery of the compiled Java sources of the contract vectors gives their test_ref and kind")
    void theDiscoveryFollowsTheTestRefVectors(@TempDir Path root) throws Exception {
        JsonNode testRefs = vectors().get("testRefs");
        Files.writeString(root.resolve(TestKindMap.FILE_NAME), testRefs.get("kindMap").asString(), StandardCharsets.UTF_8);
        Path classes = Files.createDirectory(root.resolve("classes"));
        List<String> compile = new ArrayList<>(List.of("-proc:none", "-classpath", System.getProperty("java.class.path"),
                "-d", classes.toString()));
        Map<String, String> expected = new HashMap<>();
        for (JsonNode entry : testRefs.get("java")) {
            Path source = root.resolve(entry.get("path").asString());
            Files.createDirectories(source.getParent());
            Files.writeString(source, entry.get("source").asString(), StandardCharsets.UTF_8);
            compile.add(source.toString());
            for (JsonNode c : entry.get("cases")) {
                expected.put(c.get("testRef").asString(), c.get("kind").asString());
            }
        }
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, compile.toArray(String[]::new)))
                .as("exit of the compiler").isZero();

        Path out = root.resolve("discovered.ndjson");
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, before)) {
            thread.setContextClassLoader(loader);
            VeridgerJUnitDiscovery.run(new String[] { "--out=" + out, "--root=" + root,
                    "--source-roots=src/test/java,src/integration/java", "--classpath-root=" + classes });
        } finally {
            thread.setContextClassLoader(before);
        }

        assertThat(VeridgerTestExecutionListenerTest.parseWithVeridger(out).stream().filter(CaseLine.class::isInstance)
                .map(CaseLine.class::cast).collect(Collectors.toMap(c -> c.testRef().value(), CaseLine::caseKind)))
                .isNotEmpty().isEqualTo(expected);
    }

    @Test
    @DisplayName("The manifest limits of this adapter are the ones of the shared contract vectors")
    void theLimitsFollowTheContractVectors() throws IOException {
        JsonNode limits = vectors().get("limits");
        assertThat(ManifestFormat.FORMAT_VERSION).isEqualTo(limits.get("formatVersion").asInt());
        assertThat(ManifestFormat.MAX_KEY_BYTES).isEqualTo(limits.get("maxKeyBytes").asInt());
        assertThat(ManifestFormat.MAX_TITLE_CHARS).isEqualTo(limits.get("maxTitleChars").asInt());
        assertThat(ManifestFormat.MAX_PURPOSE_CHARS).isEqualTo(limits.get("maxPurposeChars").asInt());
        assertThat(ManifestFormat.MAX_PRECONDITIONS_CHARS).isEqualTo(limits.get("maxPreconditionsChars").asInt());
        assertThat(ManifestFormat.MAX_STEPS_CHARS).isEqualTo(limits.get("maxStepsChars").asInt());
        assertThat(ManifestFormat.MAX_EXPECTED_RESULT_CHARS).isEqualTo(limits.get("maxExpectedResultChars").asInt());
        assertThat(ManifestFormat.MAX_PATH_CHARS).isEqualTo(limits.get("maxPathChars").asInt());
        assertThat(ManifestFormat.MAX_TAG_COUNT).isEqualTo(limits.get("maxTagCount").asInt());
        assertThat(ManifestFormat.MAX_TAGS_JOINED_CHARS).isEqualTo(limits.get("maxTagsJoinedChars").asInt());
        assertThat(ManifestFormat.MAX_FRAMEWORK_CHARS).isEqualTo(limits.get("maxFrameworkChars").asInt());
        assertThat(ManifestFormat.MAX_MESSAGE_CHARS).isEqualTo(limits.get("maxMessageChars").asInt());
        int maxKey = limits.get("maxKeyBytes").asInt();
        assertThat(ManifestFormat.normalizeTestRef("k".repeat(maxKey))).hasSize(maxKey);
        assertThatThrownBy(() -> ManifestFormat.normalizeTestRef("k".repeat(maxKey + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("case text sanitization and tag limits follow the shared contract vectors")
    void theCaseTextAndTagsFollowTheContractVectors() throws IOException {
        JsonNode caseText = vectors().get("caseText");
        JsonNode limits = vectors().get("limits");
        for (JsonNode entry : caseText.get("fields")) {
            String name = entry.get("name").asString();
            String field = entry.get("field").asString();
            String input = expandVectorText(entry.get("input"));
            String expected = entry.get("expect").isNull() ? null : expandVectorText(entry.get("expect"));
            String actual = switch (field) {
                case "title" -> ManifestFormat.sanitizeQaSingleLine(input, limits.get("maxTitleChars").asInt());
                case "purpose" -> ManifestFormat.sanitizeQaMultiLine(input, limits.get("maxPurposeChars").asInt());
                case "path" -> ManifestFormat.sanitizePath(input);
                default -> throw new AssertionError("unexpected contract field: " + field);
            };
            assertThat(actual).as("%s (%s)", name, field).isEqualTo(expected);
        }
        for (JsonNode entry : caseText.get("tags")) {
            List<@Nullable String> input = expandVectorList(entry.get("tags"));
            List<@Nullable String> expected = expandVectorList(entry.get("expect"));
            assertThat(ManifestFormat.normalizeTags(input)).as(entry.get("name").asString()).isEqualTo(expected);
        }
        for (JsonNode entry : caseText.get("invalidTags")) {
            List<@Nullable String> input = expandVectorList(entry.get("tags"));
            assertThatThrownBy(() -> ManifestFormat.normalizeTags(input))
                    .as(entry.get("why").asString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (JsonNode entry : caseText.get("priorities")) {
            assertThat(ManifestFormat.normalizePriority(expandVectorText(entry.get("input"))))
                    .as(entry.get("name").asString()).isEqualTo(expandVectorText(entry.get("expect")));
        }
        for (JsonNode entry : caseText.get("invalidPriorities")) {
            assertThatThrownBy(() -> ManifestFormat.normalizePriority(expandVectorText(entry.get("input"))))
                    .as(entry.get("why").asString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    static @Nullable String expandVectorText(JsonNode node) {
        if (node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.asString();
        }
        StringBuilder sb = new StringBuilder();
        JsonNode before = node.get("before");
        if (before != null && !before.isNull()) {
            sb.append(before.asString());
        }
        if (node.has("repeat")) {
            sb.repeat(node.get("repeat").asString(), node.get("count").asInt());
        }
        JsonNode then = node.get("then");
        if (then != null && !then.isNull()) {
            sb.append(then.asString());
        }
        return sb.toString();
    }

    static List<@Nullable String> expandVectorList(JsonNode array) {
        List<@Nullable String> out = new ArrayList<>(array.size());
        for (JsonNode item : array) {
            out.add(expandVectorText(item));
        }
        return out;
    }

    @Test
    @DisplayName("a kind declared on the test wins over the map; a null path is the fallback")
    void aDeclaredKindWins() {
        TestKindMap map = TestKindMap.parse("** = INT\n");
        assertThat(map.resolve("SEC", "src/a.java")).isEqualTo("SEC");
        assertThat(map.resolve(null, "src/a.java")).isEqualTo("INT");
        assertThat(map.resolve(" ", "src/a.java")).isEqualTo("INT");
        assertThat(map.kindOf(null)).isEqualTo("UNIT");
    }

    @Test
    @DisplayName("the file is required, read without following a link, at most 64 KiB of UTF-8; a refusal names the file")
    void theFileIsRequiredAndReadSafely(@TempDir Path root) throws IOException {
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(TestKindMap.FILE_NAME).hasMessageContaining("missing");

        Path file = root.resolve(TestKindMap.FILE_NAME);
        Files.writeString(file, "**/src/integrationTest/** = INT\n", StandardCharsets.UTF_8);
        assertThat(TestKindMap.load(root).kindOf("m/src/integrationTest/A.java")).isEqualTo("INT");

        Files.writeString(file, "src/** = lower\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(TestKindMap.FILE_NAME).hasMessageContaining("line 1");

        Files.write(file, new byte[] {'*', '*', ' ', '=', ' ', 'U', 'N', 'I', 'T', (byte) 0xC3});
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("UTF-8");

        Files.writeString(file, "# " + "x".repeat(TestKindMap.MAX_FILE_BYTES) + "\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("larger");

        Files.delete(file);
        Files.createDirectory(file);
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a regular file");
        Files.delete(file);

        Path elsewhere = Files.createDirectory(root.resolve("elsewhere"));
        Files.writeString(elsewhere.resolve("kinds.txt"), "** = INT\n", StandardCharsets.UTF_8);
        DirectoryLinks.createDirectoryLink(file, elsewhere);
        assertThatThrownBy(() -> TestKindMap.load(root)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a regular file");
    }
}
