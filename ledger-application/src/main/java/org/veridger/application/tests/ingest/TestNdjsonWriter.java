// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Writes the Veridger test manifest v2: one JSON object a line, each with {@code format_version} 2 and its
 * {@code kind}, fields in a fixed deterministic order with the optional fields that are not given omitted.
 */
public final class TestNdjsonWriter {

    private static final JsonFactory JSON = JsonFactory.builder().build();

    private final Writer out;

    public TestNdjsonWriter(Writer out) {
        this.out = out;
    }

    public void write(TestRecord record) throws IOException {
        StringWriter line = new StringWriter();
        try (JsonGenerator json = JSON.createGenerator(ObjectWriteContext.empty(), line)) {
            json.writeStartObject();
            json.writeNumberProperty(TestNdjsonReader.FORMAT_VERSION_FIELD, TestNdjsonReader.FORMAT_VERSION);
            switch (record) {
                case Header header -> {
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.HEADER.token());
                    text(json, TestNdjsonReader.TOOL, header.tool());
                    text(json, TestNdjsonReader.TOOL_VERSION, header.toolVersion());
                }
                case CaseLine c -> {
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.CASE.token());
                    json.writeStringProperty(TestNdjsonReader.CASE_KIND, c.caseKind());
                    json.writeStringProperty(TestNdjsonReader.TEST_REF, c.testRef().value());
                    json.writeStringProperty(TestNdjsonReader.TITLE, c.title());
                    json.writeStringProperty(TestNdjsonReader.PURPOSE, c.purpose());
                    text(json, TestNdjsonReader.PRECONDITIONS, c.preconditions());
                    text(json, TestNdjsonReader.STEPS, c.steps());
                    text(json, TestNdjsonReader.EXPECTED_RESULT, c.expectedResult());
                    text(json, TestNdjsonReader.PRIORITY, c.priority() == null ? null : c.priority().token());
                    text(json, TestNdjsonReader.FRAMEWORK, c.framework());
                    text(json, TestNdjsonReader.PATH, c.path());
                    if (c.tags() != null) {
                        json.writeArrayPropertyStart(TestNdjsonReader.TAGS);
                        for (String tag : c.tags()) {
                            json.writeString(tag);
                        }
                        json.writeEndArray();
                    }
                    if (c.disabled()) {
                        json.writeBooleanProperty(TestNdjsonReader.DISABLED, true);
                    }
                }
                case ResultLine r -> {
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.RESULT.token());
                    if (r.caseId() != null) {
                        json.writeStringProperty(TestNdjsonReader.CASE_ID, r.caseId());
                    } else {
                        json.writeStringProperty(TestNdjsonReader.TEST_REF,
                                Objects.requireNonNull(r.testRef()).value());
                    }
                    json.writeStringProperty(TestNdjsonReader.OUTCOME, r.outcome().name());
                    if (r.flaky()) {
                        json.writeBooleanProperty(TestNdjsonReader.FLAKY, true);
                    }
                    if (r.attempts() != 1) {
                        json.writeNumberProperty(TestNdjsonReader.ATTEMPTS, r.attempts());
                    }
                    if (r.durationMs() != null) {
                        json.writeNumberProperty(TestNdjsonReader.DURATION_MS, r.durationMs());
                    }
                    text(json, TestNdjsonReader.MESSAGE, r.message());
                }
            }
            json.writeEndObject();
        }
        out.append(line.getBuffer());
        out.write('\n');
    }

    private static void text(JsonGenerator json, String name, @Nullable String value) {
        if (value != null) {
            json.writeStringProperty(name, value);
        }
    }
}
