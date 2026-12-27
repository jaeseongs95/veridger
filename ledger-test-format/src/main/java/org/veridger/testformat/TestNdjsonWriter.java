// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.testformat.TestRecord.CoverageLine;
import org.veridger.testformat.TestRecord.Header;
import org.veridger.testformat.TestRecord.ResultLine;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestResultPart;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Writes the Veridger test manifest v3: one JSON object a line, each with {@code format_version} 3 and its
 * {@code kind}, fields in a fixed deterministic order with the optional fields that are not given omitted. A part names its
 * environment only when it is not that of the header, as in a file joined from files of several environments. A line lists the
 * parts of a result from the gravest one on as long as it stays within {@link IngestLimits#MAX_LINE_BYTES}.
 */
@RequiredArgsConstructor
public final class TestNdjsonWriter {

    private static final JsonFactory JSON = JsonFactory.builder().build();
    /** The bytes that close the parts and the object of a result. */
    private static final int END_OF_LINE = 2;

    private final Writer out;
    private @Nullable String headerVariant;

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
                case CoverageLine measured -> {
                    CodeCoverage coverage = measured.coverage();
                    json.writeStringProperty(TestNdjsonReader.KIND, LineKind.COVERAGE.token());
                    json.writeStringProperty(TestNdjsonReader.COMMIT, coverage.commit());
                    json.writeNumberProperty(TestNdjsonReader.LINES_TOTAL, coverage.lines().total());
                    json.writeNumberProperty(TestNdjsonReader.LINES_COVERED, coverage.lines().covered());
                    json.writeNumberProperty(TestNdjsonReader.BRANCHES_TOTAL, coverage.branches().total());
                    json.writeNumberProperty(TestNdjsonReader.BRANCHES_COVERED, coverage.branches().covered());
                }
                case ResultLine reported -> result(json, line, reported.caseId(), reported.result());
            }
            json.writeEndObject();
        }
        out.append(line.getBuffer());
        out.write('\n');
    }

    private void result(JsonGenerator json, StringWriter line, String caseId, TestCaseResult result) {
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
            json.flush();
            int bytes = utf8Length(line.toString()) + END_OF_LINE;
            for (TestResultPart part : result.parts()) {
                String text = part(part);
                bytes += utf8Length(text) + 1;
                if (bytes > IngestLimits.MAX_LINE_BYTES) {
                    break;
                }
                json.writeRawValue(text);
            }
            json.writeEndArray();
        }
    }

    private String part(TestResultPart part) {
        StringWriter text = new StringWriter();
        try (JsonGenerator json = JSON.createGenerator(ObjectWriteContext.empty(), text)) {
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
        return text.toString();
    }

    private static int utf8Length(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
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
