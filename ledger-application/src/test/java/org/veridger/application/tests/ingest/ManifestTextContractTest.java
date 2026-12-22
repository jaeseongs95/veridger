// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.domain.rule.TestCasePriority;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The server reads the tags and the priority of a manifest line as the shared contract vectors say, the ones every producer of a
 * manifest is held to: what a producer writes is not refused here, and what a producer refuses is not accepted here.
 */
class ManifestTextContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\"}\n";

    private static final JsonNode CASE_TEXT = vectors();

    private static JsonNode vectors() {
        try (InputStream in = ManifestTextContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("manifest-vectors.json on the test classpath").isNotNull();
            return JSON.readTree(in).get("caseText");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The vectors of one name; a name that holds none would pass every test over it. */
    private static JsonNode vectorsOf(String name) {
        JsonNode found = CASE_TEXT.get(name);
        assertThat(found).as("caseText.%s", name).isNotEmpty();
        return found;
    }

    /** A text of a vector: a string as it is, or {@code before}, {@code repeat} {@code count} times and {@code then}. */
    private static String text(JsonNode node) {
        if (node.isString()) {
            return node.stringValue();
        }
        return node.path("before").asString("") + node.get("repeat").stringValue().repeat(node.get("count").intValue())
                + node.path("then").asString("");
    }

    private static List<String> texts(JsonNode nodes) {
        List<String> found = new ArrayList<>();
        for (JsonNode node : nodes) {
            found.add(text(node));
        }
        return found;
    }

    private static ObjectNode line() {
        return JSON.createObjectNode().put("format_version", 2).put("kind", "case").put("case_kind", "UNIT")
                .put("test_ref", "pkg.A.one()").put("title", "Title").put("purpose", "Purpose");
    }

    private static ObjectNode lineWithTags(JsonNode tags) {
        ObjectNode line = line();
        if (!tags.isArray()) {
            line.set("tags", tags);
            return line;
        }
        ArrayNode array = line.putArray("tags");
        for (JsonNode tag : tags) {
            if (tag.isObject()) {
                array.add(text(tag));
            } else {
                array.add(tag);
            }
        }
        return line;
    }

    private static CaseLine read(String line) throws IOException {
        List<TestRecord> records = new ArrayList<>();
        TestNdjsonReader.read(new ByteArrayInputStream((HEADER + line + "\n").getBytes(StandardCharsets.UTF_8)), records::add);
        return (CaseLine) records.getLast();
    }

    private static void assertRefused(ObjectNode line, String field, String why) {
        assertThatThrownBy(() -> read(line.toString())).as(why)
                .isInstanceOfSatisfying(IngestFormatException.class, refused -> {
                    assertThat(refused.problem()).isEqualTo(IngestProblem.BAD_FIELD);
                    assertThat(refused.line()).isEqualTo(2);
                    assertThat(refused.field()).contains(field);
                });
    }

    @Test
    @DisplayName("The tags of a manifest line are read, or refused with the line and the field, as the contract vectors say")
    void tagsFollowTheVectors() throws IOException {
        for (JsonNode vector : vectorsOf("tags")) {
            assertThat(read(lineWithTags(vector.get("tags")).toString()).tags()).as(vector.get("name").stringValue())
                    .isEqualTo(texts(vector.get("expect")));
        }
        for (String name : List.of("invalidTags", "invalidTagValues")) {
            for (JsonNode vector : vectorsOf(name)) {
                assertRefused(lineWithTags(vector.get("tags")), "tags", vector.get("why").stringValue());
            }
        }
    }

    @Test
    @DisplayName("The priority of a manifest line is read, or refused with the line and the field, as the contract vectors say")
    void prioritiesFollowTheVectors() throws IOException {
        for (JsonNode vector : vectorsOf("priorities")) {
            ObjectNode line = line();
            line.set("priority", vector.get("input"));
            TestCasePriority priority = read(line.toString()).priority();
            JsonNode expected = vector.get("expect");
            assertThat(priority == null ? null : priority.token()).as(vector.get("name").stringValue())
                    .isEqualTo(expected.isNull() ? null : expected.stringValue());
        }
        for (JsonNode vector : vectorsOf("invalidPriorities")) {
            ObjectNode line = line();
            line.set("priority", vector.get("input"));
            assertRefused(line, "priority", vector.get("why").stringValue());
        }
    }

    @Test
    @DisplayName("Tags that are not given, an empty array of tags and tags stay three different things when a line is written and read again")
    void tagsSurviveTheRoundTrip() throws IOException {
        assertRoundTrip(line().toString(), null);
        assertRoundTrip(line().putNull("tags").toString(), null);
        assertRoundTrip(lineWithTags(JSON.createArrayNode()).toString(), List.of());
        assertRoundTrip(lineWithTags(JSON.createArrayNode().add("b").add("a").add("b")).toString(), List.of("a", "b"));
    }

    private static void assertRoundTrip(String line, @Nullable List<String> tags) throws IOException {
        CaseLine first = read(line);
        assertThat(first.tags()).isEqualTo(tags);
        StringWriter written = new StringWriter();
        new TestNdjsonWriter(written).write(first);
        assertThat(read(written.toString().strip()).tags()).as(written.toString()).isEqualTo(tags);
    }
}
