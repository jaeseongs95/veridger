// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.tests.ingest.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestResultPart;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Writes the Veridger test manifest v3: one JSON object a line, each with {@code format_version} 3 and its
 * {@code kind}, fields in a fixed deterministic order with the optional fields that are not given omitted. A part names its
 * environment only when it is not that of the header, as in a file joined from files of several environments.
 */
public final class TestNdjsonWriter {

    private static final JsonFactory JSON = JsonFactory.builder().build();

    private final Writer out;
    private @Nullable String headerVariant;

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
                    headerVariant = header.variant();
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.HEADER.token());
                    text(json, TestNdjsonReader.TOOL, header.tool());
                    text(json, TestNdjsonReader.TOOL_VERSION, header.toolVersion());
                    json.writeStringProperty(TestNdjsonReader.SUITE, header.suite());
                    text(json, TestNdjsonReader.VARIANT, header.variant());
                }
                case TestLine test -> {
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.TEST.token());
                    json.writeStringProperty(TestNdjsonReader.NAME, test.name());
                    json.writeStringProperty(TestNdjsonReader.CASE_KIND, test.caseKind());
                    json.writeArrayPropertyStart(TestNdjsonReader.CASE_IDS);
                    for (String caseId : test.caseIds()) {
                        json.writeString(caseId);
                    }
                    json.writeEndArray();
                    text(json, TestNdjsonReader.FRAMEWORK, test.framework());
                    text(json, TestNdjsonReader.PATH, test.path());
                    if (test.disabled()) {
                        json.writeBooleanProperty(TestNdjsonReader.DISABLED, true);
                    }
                }
                case ResultLine reported -> result(json, reported.caseId(), reported.result());
            }
            json.writeEndObject();
        }
        out.append(line.getBuffer());
        out.write('\n');
    }

    private void result(JsonGenerator json, String caseId, TestCaseResult result) {
        json.writeStringProperty(TestNdjsonReader.KIND, LineKind.RESULT.token());
        json.writeStringProperty(TestNdjsonReader.CASE_ID, caseId);
        json.writeStringProperty(TestNdjsonReader.OUTCOME, result.outcome().name());
        flaky(json, result.flaky());
        if (result.attempts() != 1) {
            json.writeNumberProperty(TestNdjsonReader.ATTEMPTS, result.attempts());
        }
        duration(json, result.durationMs());
        text(json, TestNdjsonReader.MESSAGE, result.message());
        if (result.partCount() > 1 || hasOwnVariant(result.parts().getFirst())) {
            json.writeNumberProperty(TestNdjsonReader.PART_COUNT, result.partCount());
            json.writeArrayPropertyStart(TestNdjsonReader.PARTS);
            for (TestResultPart part : result.parts()) {
                json.writeStartObject();
                if (hasOwnVariant(part)) {
                    text(json, TestNdjsonReader.VARIANT, part.variant());
                }
                text(json, TestNdjsonReader.NAME, part.name());
                json.writeStringProperty(TestNdjsonReader.OUTCOME, part.outcome().name());
                flaky(json, part.flaky());
                duration(json, part.durationMs());
                text(json, TestNdjsonReader.MESSAGE, part.message());
                json.writeEndObject();
            }
            json.writeEndArray();
        }
    }

    /** A part without an environment is of the one of the header, as the reader takes it. */
    private boolean hasOwnVariant(TestResultPart part) {
        return part.variant() != null && !Objects.equals(part.variant(), headerVariant);
    }

    private static void flaky(JsonGenerator json, boolean flaky) {
        if (flaky) {
            json.writeBooleanProperty(TestNdjsonReader.FLAKY, true);
        }
    }

    private static void duration(JsonGenerator json, @Nullable Long durationMs) {
        if (durationMs != null) {
            json.writeNumberProperty(TestNdjsonReader.DURATION_MS, durationMs);
        }
    }

    private static void text(JsonGenerator json, String name, @Nullable String value) {
        if (value != null) {
            json.writeStringProperty(name, value);
        }
    }
}
