// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Writes the Veridger test manifest v1: one JSON object a line, each with {@code format_version} 1 and its {@code kind}, the
 * fields in a fixed order and an empty field left out, so that the same records always make the same bytes.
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
                    json.writeStringProperty(TestNdjsonReader.KIND, TestNdjsonReader.HEADER);
                    text(json, TestNdjsonReader.TOOL, header.tool());
                    text(json, TestNdjsonReader.TOOL_VERSION, header.toolVersion());
                }
                case CaseLine c -> {
                    json.writeStringProperty(TestNdjsonReader.KIND, TestNdjsonReader.CASE);
                    json.writeStringProperty(TestNdjsonReader.KEY, c.key().value());
                    text(json, TestNdjsonReader.FRAMEWORK, c.framework());
                    text(json, TestNdjsonReader.NAME, c.name());
                    text(json, TestNdjsonReader.PATH, c.path());
                    if (!c.tags().isEmpty()) {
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
                    json.writeStringProperty(TestNdjsonReader.KIND, TestNdjsonReader.RESULT);
                    json.writeStringProperty(TestNdjsonReader.KEY, r.key().value());
                    json.writeStringProperty(TestNdjsonReader.OUTCOME, r.outcome().name());
                    if (r.flaky()) {
                        json.writeBooleanProperty(TestNdjsonReader.FLAKY, true);
                    }
                    if (r.attempts() != 1) {
                        json.writeNumberProperty(TestNdjsonReader.ATTEMPTS, r.attempts());
                    }
                    if (r.durationMs() != null) {
                        json.writeNumberProperty(TestNdjsonReader.DURATION_MS, r.durationMs().longValue());
                    }
                    text(json, TestNdjsonReader.MESSAGE, r.message());
                }
            }
            json.writeEndObject();
        }
        out.write(line.toString());
        out.write('\n');
    }

    private static void text(JsonGenerator json, String name, String value) {
        if (value != null) {
            json.writeStringProperty(name, value);
        }
    }
}
