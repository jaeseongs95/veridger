// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.tests.ingest.TestRecord.TestLine;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;

/**
 * Reads a file of the Veridger test manifest v3: newline-delimited JSON objects, each with {@code format_version} 3 and
 * a {@code kind}: first one {@code header}, then {@code test} or {@code result} lines. Unknown fields are skipped for
 * forward compatibility; duplicate fields, project fields, a test name or a case number given twice, and format versions other
 * than 3 are refused. A refusal names the line, never its text.
 */
public final class TestNdjsonReader {

    /** The one format version that is read. */
    public static final int FORMAT_VERSION = 3;

    /** The most case numbers of one test. */
    public static final int MAX_CASE_IDS = 100;

    /** The most code points of the name and of the version of the tool in the header. */
    static final int MAX_TOOL = 100;

    static final String FORMAT_VERSION_FIELD = "format_version";
    static final String KIND = "kind";
    static final String TOOL = "tool";
    static final String TOOL_VERSION = "tool_version";
    static final String SUITE = "suite";
    static final String VARIANT = "variant";
    static final String NAME = "name";
    static final String CASE_KIND = "case_kind";
    static final String CASE_IDS = "case_ids";
    static final String CASE_ID = "case_id";
    static final String FRAMEWORK = "framework";
    static final String PATH = "path";
    static final String DISABLED = "disabled";
    static final String OUTCOME = "outcome";
    static final String FLAKY = "flaky";
    static final String ATTEMPTS = "attempts";
    static final String DURATION_MS = "duration_ms";
    static final String MESSAGE = "message";
    static final String PART_COUNT = "part_count";
    static final String PARTS = "parts";

    private static final int MAX_TOKEN = 16;

    /** The fields that would name a project: the project is the argument of the call, never a field of the file. */
    private static final Set<String> PROJECT_FIELDS = Set.of("project", "project_id", "projectId", "projectID");

    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(IngestLimits.MAX_JSON_DEPTH)
                    .maxStringLength(IngestLimits.MAX_JSON_STRING).maxNameLength(256).maxNumberLength(40).build())
            .build();

    private TestNdjsonReader() {
    }

    /**
     * Reads every line of {@code content} into {@code sink}, in the order of the file; returns how many test and result
     * lines there were.
     */
    public static int read(InputStream content, Consumer<TestRecord> sink) throws IOException {
        Lines lines = new Lines(content);
        Seen seen = new Seen();
        Header header = null;
        int records = 0;
        for (String text = lines.next(); text != null; text = lines.next()) {
            if (text.isBlank()) {
                continue;
            }
            long line = lines.number();
            Fields fields = new Fields(topLevel(text, line), line);
            LineKind kind = kind(fields);
            TestRecord record;
            if (kind == LineKind.HEADER) {
                if (header != null) {
                    throw new IngestFormatException(IngestProblem.HEADER_TWICE, line);
                }
                header = header(fields);
                record = header;
            } else {
                if (header == null) {
                    throw new IngestFormatException(IngestProblem.NO_HEADER, line);
                }
                if (++records > IngestLimits.MAX_CASES) {
                    throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, line);
                }
                record = kind == LineKind.TEST ? seen.add(test(fields)) : seen.add(result(fields, header.variant()));
            }
            sink.accept(record);
        }
        if (header == null) {
            throw new IngestFormatException(IngestProblem.NO_HEADER, lines.number());
        }
        return records;
    }

    /** What the lines read so far name: a test name, and a case number of a test or of a result, is named once in a file. */
    private static final class Seen {

        private final Set<String> names = new HashSet<>();
        private final Set<String> linked = new HashSet<>();
        private final Set<String> reported = new HashSet<>();

        TestLine add(TestLine test) {
            if (!names.add(test.name())) {
                throw new IngestFormatException(IngestProblem.KEY_TWICE, test.line(), NAME);
            }
            for (String caseId : test.caseIds()) {
                if (!linked.add(caseId)) {
                    throw new IngestFormatException(IngestProblem.KEY_TWICE, test.line(), CASE_IDS);
                }
            }
            if (linked.size() > IngestLimits.MAX_CASES) {
                throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, test.line());
            }
            return test;
        }

        ResultLine add(ResultLine result) {
            if (!reported.add(result.caseId())) {
                throw new IngestFormatException(IngestProblem.KEY_TWICE, result.line(), CASE_ID);
            }
            return result;
        }
    }

    private static LineKind kind(Fields fields) {
        Object version = fields.values().get(FORMAT_VERSION_FIELD);
        if (version == null) {
            throw new IngestFormatException(IngestProblem.NO_FORMAT_VERSION, fields.line());
        }
        if (!(version instanceof Long number) || number != FORMAT_VERSION) {
            throw new IngestFormatException(IngestProblem.UNKNOWN_FORMAT_VERSION, fields.line());
        }
        return LineKind.ofToken(fields.token(KIND))
                .orElseThrow(() -> new IngestFormatException(IngestProblem.UNKNOWN_KIND, fields.line(), KIND));
    }

    private static Header header(Fields fields) {
        String suite = fields.label(SUITE);
        if (suite == null) {
            throw fields.bad(SUITE);
        }
        return new Header(fields.toolText(TOOL), fields.toolText(TOOL_VERSION), suite, fields.label(VARIANT), fields.line());
    }

    private static TestLine test(Fields fields) {
        String name = fields.name();
        if (name == null) {
            throw fields.bad(NAME);
        }
        String caseKind = fields.caseKind();
        List<String> caseIds = fields.caseIds();
        if (caseIds.stream().anyMatch(id -> !Objects.equals(TestCaseId.of(id).kindCode(), caseKind))) {
            throw new IngestFormatException(IngestProblem.KIND_MISMATCH, fields.line(), CASE_IDS);
        }
        return new TestLine(name, caseKind, caseIds, fields.singleLine(FRAMEWORK, TestCaseText.MAX_FRAMEWORK),
                fields.singleLine(PATH, TestCaseText.MAX_PATH), fields.flag(DISABLED), fields.line());
    }

    private static ResultLine result(Fields fields, @Nullable String variant) {
        String caseId = fields.text(CASE_ID);
        if (!TestCaseId.isValid(caseId)) {
            throw new IngestFormatException(IngestProblem.BAD_KEY, fields.line(), CASE_ID);
        }
        TestOutcome outcome = fields.outcome();
        boolean flaky = fields.flaky(outcome);
        int attempts = fields.attempts(flaky);
        Long durationMs = fields.durationMs();
        String message = ResultMessage.of(fields.text(MESSAGE));
        List<TestResultPart> parts = fields.parts(variant);
        Long partCount = fields.number(PART_COUNT);
        if (parts.isEmpty() && partCount == null) {
            return new ResultLine(caseId, TestCaseResult.single(variant, outcome, flaky, attempts, durationMs, message),
                    fields.line());
        }
        if (partCount == null || partCount < parts.size() || partCount > Integer.MAX_VALUE) {
            throw fields.bad(PART_COUNT);
        }
        try {
            return new ResultLine(caseId, new TestCaseResult(outcome, flaky, attempts, durationMs, message,
                    partCount.intValue(), parts), fields.line());
        } catch (IllegalArgumentException contradiction) {
            // no part, a part given twice, or a part that is graver than the result of the case
            throw fields.bad(PARTS);
        }
    }

    /** The fields of one object of a line; every refusal names the line and the field. */
    private record Fields(Map<String, @Nullable Object> values, long line) {

        IngestFormatException bad(String name) {
            return new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }

        @Nullable String text(String name) {
            Object value = values.get(name);
            if (value == null || value instanceof String) {
                return (String) value;
            }
            throw bad(name);
        }

        boolean flag(String name) {
            Object value = values.get(name);
            if (value == null || value instanceof Boolean) {
                return Boolean.TRUE.equals(value);
            }
            throw bad(name);
        }

        @Nullable Long number(String name) {
            Object value = values.get(name);
            if (value == null || value instanceof Long) {
                return (Long) value;
            }
            throw bad(name);
        }

        /** The items of an array; none when the field is not there. */
        List<?> items(String name) {
            Object value = values.get(name);
            if (value == null) {
                return List.of();
            }
            if (value instanceof List<?> list) {
                return list;
            }
            throw bad(name);
        }

        /** A required short token (a kind or an outcome): present, not blank and at most {@link #MAX_TOKEN} chars. */
        String token(String name) {
            String value = text(name);
            if (value == null || value.isBlank() || value.length() > MAX_TOKEN) {
                throw bad(name);
            }
            return value;
        }

        /** An optional text of the header: masked of ledger ids and refused when longer than {@link #MAX_TOOL} code points. */
        @Nullable String toolText(String name) {
            String value = text(name);
            if (value == null || value.isBlank()) {
                return null;
            }
            String masked = Objects.requireNonNull(TestCaseKey.withoutLedgerIds(value.strip()));
            if (masked.codePointCount(0, masked.length()) > MAX_TOOL) {
                throw bad(name);
            }
            return masked;
        }

        /** The name of a suite or of a variant; null when the field is not there. */
        @Nullable String label(String name) {
            String value = text(name);
            if (value != null && TestNames.isInvalidLabel(value)) {
                throw bad(name);
            }
            return value;
        }

        /** The name of a test or of a part, as the producers clean it; null when the field is not there. */
        @Nullable String name() {
            String value = text(NAME);
            if (value != null && !TestNames.isClean(value)) {
                throw bad(NAME);
            }
            return value;
        }

        String caseKind() {
            String value = text(CASE_KIND);
            if (value == null || !TestCaseText.KIND_CODE_PATTERN.matcher(value).matches()) {
                throw bad(CASE_KIND);
            }
            return value;
        }

        List<String> caseIds() {
            List<?> items = items(CASE_IDS);
            if (items.size() > MAX_CASE_IDS) {
                throw bad(CASE_IDS);
            }
            List<String> out = new ArrayList<>(items.size());
            for (Object item : items) {
                if (!(item instanceof String caseId) || !TestCaseId.isValid(caseId)) {
                    throw new IngestFormatException(IngestProblem.BAD_KEY, line, CASE_IDS);
                }
                out.add(caseId);
            }
            return out;
        }

        /**
         * An optional text of one line, held to the rule of the sync ({@link TestCaseText#optionalSingleLine}) as it is
         * read: a character the field may not hold is refused wherever it stands, an edge included, and the length is that of
         * the text once its ledger ids are masked.
         */
        @Nullable String singleLine(String name, int max) {
            String raw = text(name);
            try {
                return TestCaseText.optionalSingleLine(TestCaseKey.withoutLedgerIds(raw), name, max);
            } catch (ValidationException refused) {
                throw bad(name);
            }
        }

        TestOutcome outcome() {
            String value = token(OUTCOME);
            for (TestOutcome outcome : TestOutcome.values()) {
                if (Objects.equals(outcome.name(), value)) {
                    return outcome;
                }
            }
            throw bad(OUTCOME);
        }

        boolean flaky(TestOutcome outcome) {
            boolean flaky = flag(FLAKY);
            if (flaky && outcome != TestOutcome.PASS) {
                throw bad(FLAKY);
            }
            return flaky;
        }

        /** How many attempts there were: at least two for a flaky pass, which is also what such a line means without the field. */
        int attempts(boolean flaky) {
            int least = flaky ? 2 : 1;
            Long attempts = number(ATTEMPTS);
            if (attempts == null) {
                return least;
            }
            if (attempts < least || attempts > TestCaseResult.MAX_ATTEMPTS) {
                throw bad(ATTEMPTS);
            }
            return attempts.intValue();
        }

        @Nullable Long durationMs() {
            Long duration = number(DURATION_MS);
            if (duration != null && duration < 0) {
                throw bad(DURATION_MS);
            }
            return duration;
        }

        /** The parts of a result, each in the environment it names, or else in that of the file. */
        List<TestResultPart> parts(@Nullable String variant) {
            List<?> items = items(PARTS);
            if (items.size() > TestCaseResult.MAX_PARTS) {
                throw bad(PARTS);
            }
            List<TestResultPart> out = new ArrayList<>(items.size());
            for (Object item : items) {
                if (!(item instanceof Fields part)) {
                    throw bad(PARTS);
                }
                TestOutcome outcome = part.outcome();
                String own = part.label(VARIANT);
                out.add(new TestResultPart(own == null ? variant : own, part.name(), outcome, part.flaky(outcome),
                        part.durationMs(), ResultMessage.of(part.text(MESSAGE), ResultMessage.MAX_PART_CHARS)));
            }
            return out;
        }
    }

    private static Map<String, @Nullable Object> topLevel(String text, long line) {
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            Map<String, @Nullable Object> fields = object(parser, line);
            for (String name : fields.keySet()) {
                if (PROJECT_FIELDS.contains(name)) {
                    throw new IngestFormatException(IngestProblem.PROJECT_FIELD, line, name);
                }
            }
            if (parser.nextToken() != null) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            return fields;
        } catch (StreamConstraintsException tooDeep) {
            throw new IngestFormatException(IngestProblem.JSON_LIMIT, line);
        } catch (JacksonException bad) {
            throw new IngestFormatException(IngestProblem.BAD_JSON, line);
        }
    }

    /** The fields of the object that the parser stands at the start of; the parser ends at its end. */
    private static Map<String, @Nullable Object> object(JsonParser parser, long line) {
        Map<String, @Nullable Object> fields = new HashMap<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.PROPERTY_NAME) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            String name = parser.currentName();
            if (fields.containsKey(name)) {
                throw new IngestFormatException(IngestProblem.DUPLICATE_FIELD, line, name);
            }
            parser.nextToken();
            fields.put(name, value(parser, line));
        }
        return fields;
    }

    private static @Nullable Object value(JsonParser parser, long line) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_STRING) {
            return parser.getString();
        }
        if (token == JsonToken.VALUE_NUMBER_INT) {
            Number num = parser.getNumberValue();
            if (num instanceof Integer || num instanceof Long) {
                return num.longValue();
            }
            return num;
        }
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_ARRAY) {
            List<@Nullable Object> items = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                items.add(value(parser, line));
            }
            return items;
        }
        if (token == JsonToken.START_OBJECT) {
            return new Fields(object(parser, line), line);
        }
        if (token == JsonToken.VALUE_NUMBER_FLOAT) {
            return parser.getDoubleValue();
        }
        throw new IngestFormatException(IngestProblem.BAD_JSON, line);
    }

    /** Reads UTF-8 lines bounded to {@link IngestLimits#MAX_LINE_BYTES} bytes, refusing malformed UTF-8. */
    private static final class Lines {

        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        private long number;
        private boolean eof;

        Lines(InputStream in) {
            this.in = in;
        }

        long number() {
            return number;
        }

        @Nullable String next() throws IOException {
            if (eof) {
                return null;
            }
            buffer.reset();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    number++;
                    return decode(stripCr(buffer.toByteArray()));
                }
                if (buffer.size() >= IngestLimits.MAX_LINE_BYTES) {
                    throw new IngestFormatException(IngestProblem.LINE_TOO_LONG, number + 1);
                }
                buffer.write(b);
            }
            eof = true;
            if (buffer.size() == 0) {
                return null;
            }
            number++;
            return decode(stripCr(buffer.toByteArray()));
        }

        private byte[] stripCr(byte[] bytes) {
            if (bytes.length > 0 && bytes[bytes.length - 1] == '\r') {
                byte[] trimmed = new byte[bytes.length - 1];
                System.arraycopy(bytes, 0, trimmed, 0, trimmed.length);
                return trimmed;
            }
            return bytes;
        }

        private String decode(byte[] bytes) {
            try {
                utf8.reset();
                String decoded = utf8.decode(ByteBuffer.wrap(bytes)).toString();
                if (number == 1 && !decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
                    return decoded.substring(1);
                }
                return decoded;
            } catch (CharacterCodingException bad) {
                throw new IngestFormatException(IngestProblem.BAD_ENCODING, number);
            }
        }
    }
}
