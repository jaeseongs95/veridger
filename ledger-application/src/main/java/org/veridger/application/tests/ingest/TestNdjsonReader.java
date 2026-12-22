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
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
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
 * Reads a file of the Veridger test manifest v2: newline-delimited JSON objects, each with {@code format_version} 2 and
 * a {@code kind}: first one {@code header}, then {@code case} or {@code result} lines. Unknown fields are skipped for
 * forward compatibility; duplicate fields, project fields, duplicate case refs, and format versions other than 2 are
 * refused. A refusal names the line, never its text.
 */
public final class TestNdjsonReader {

    /** The one format version this v17 reader accepts. */
    public static final int FORMAT_VERSION = 2;

    static final String FORMAT_VERSION_FIELD = "format_version";
    static final String KIND = "kind";
    static final String TOOL = "tool";
    static final String TOOL_VERSION = "tool_version";
    static final String CASE_KIND = "case_kind";
    static final String TEST_REF = "test_ref";
    static final String CASE_ID = "case_id";
    static final String TITLE = "title";
    static final String PURPOSE = "purpose";
    static final String PRECONDITIONS = "preconditions";
    static final String STEPS = "steps";
    static final String EXPECTED_RESULT = "expected_result";
    static final String PRIORITY = "priority";
    static final String FRAMEWORK = "framework";
    static final String PATH = "path";
    static final String TAGS = "tags";
    static final String DISABLED = "disabled";
    static final String OUTCOME = "outcome";
    static final String FLAKY = "flaky";
    static final String ATTEMPTS = "attempts";
    static final String DURATION_MS = "duration_ms";
    static final String MESSAGE = "message";

    private static final int MAX_TOOL = 100;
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
     * Reads every line of {@code content} into {@code sink}, in the order of the file; returns how many case and result
     * lines there were.
     */
    public static int read(InputStream content, Consumer<TestRecord> sink) throws IOException {
        Lines lines = new Lines(content);
        Set<String> caseRefs = new HashSet<>();
        Set<String> resultRefs = new HashSet<>();
        boolean header = false;
        int records = 0;
        for (String text = lines.next(); text != null; text = lines.next()) {
            if (text.isBlank()) {
                continue;
            }
            long line = lines.number();
            Map<String, @Nullable Object> fields = object(text, line);
            TestRecord record = record(fields, line);
            if (record instanceof Header) {
                if (header) {
                    throw new IngestFormatException(IngestProblem.HEADER_TWICE, line);
                }
                header = true;
            } else {
                if (!header) {
                    throw new IngestFormatException(IngestProblem.NO_HEADER, line);
                }
                if (++records > IngestLimits.MAX_CASES) {
                    throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, line);
                }
                if (record instanceof CaseLine c) {
                    if (!caseRefs.add(c.testRef().value())) {
                        throw new IngestFormatException(IngestProblem.KEY_TWICE, line, TEST_REF);
                    }
                } else {
                    ResultLine r = (ResultLine) record;
                    if (!resultRefs.add(r.refKey())) {
                        throw new IngestFormatException(IngestProblem.KEY_TWICE, line,
                                r.caseId() != null ? CASE_ID : TEST_REF);
                    }
                }
            }
            sink.accept(record);
        }
        if (!header) {
            throw new IngestFormatException(IngestProblem.NO_HEADER, lines.number());
        }
        return records;
    }

    private static TestRecord record(Map<String, @Nullable Object> fields, long line) {
        Object version = fields.get(FORMAT_VERSION_FIELD);
        if (version == null) {
            throw new IngestFormatException(IngestProblem.NO_FORMAT_VERSION, line);
        }
        if (!(version instanceof Long number) || number != FORMAT_VERSION) {
            throw new IngestFormatException(IngestProblem.UNKNOWN_FORMAT_VERSION, line);
        }
        LineKind kind = LineKind.ofToken(token(fields, KIND, line))
                .orElseThrow(() -> new IngestFormatException(IngestProblem.UNKNOWN_KIND, line, KIND));
        return switch (kind) {
            case HEADER -> new Header(toolText(fields, TOOL, line), toolText(fields, TOOL_VERSION, line), line);
            case CASE -> caseLine(fields, line);
            case RESULT -> result(fields, line);
        };
    }

    private static CaseLine caseLine(Map<String, @Nullable Object> fields, long line) {
        String caseKind = caseKind(fields, line);
        TestCaseKey ref = testRef(fields, line);
        String title = title(fields, line);
        String purpose = purpose(fields, line);
        String preconditions = optionalQaProse(fields, PRECONDITIONS, TestCaseText.MAX_PRECONDITIONS, line);
        String steps = optionalQaProse(fields, STEPS, TestCaseText.MAX_STEPS, line);
        String expectedResult = optionalQaProse(fields, EXPECTED_RESULT, TestCaseText.MAX_EXPECTED_RESULT, line);
        TestCasePriority priority = priority(fields, line);
        return new CaseLine(caseKind, ref, title, purpose, preconditions, steps, expectedResult, priority,
                singleLine(fields, FRAMEWORK, TestCaseText.MAX_FRAMEWORK, line),
                singleLine(fields, PATH, TestCaseText.MAX_PATH, line),
                tags(fields, line), flag(fields, DISABLED, line), line);
    }

    private static ResultLine result(Map<String, @Nullable Object> fields, long line) {
        String rawRef = optionalText(fields, TEST_REF, line);
        String rawCaseId = optionalText(fields, CASE_ID, line);
        boolean hasRef = rawRef != null && !rawRef.isBlank();
        boolean hasCaseId = rawCaseId != null && !rawCaseId.isBlank();
        if (hasRef == hasCaseId) {
            throw new IngestFormatException(IngestProblem.BAD_KEY, line, hasCaseId ? CASE_ID : TEST_REF);
        }
        TestCaseKey ref = null;
        String caseId = null;
        if (hasRef) {
            try {
                ref = TestCaseKey.of(rawRef, TEST_REF);
            } catch (ValidationException | IllegalArgumentException refused) {
                throw new IngestFormatException(IngestProblem.BAD_KEY, line, TEST_REF);
            }
        } else {
            try {
                caseId = TestCaseId.of(Objects.requireNonNull(rawCaseId).strip()).value();
            } catch (ValidationException | IllegalArgumentException refused) {
                throw new IngestFormatException(IngestProblem.BAD_KEY, line, CASE_ID);
            }
        }
        TestOutcome outcome = outcome(token(fields, OUTCOME, line), line);
        boolean flaky = flag(fields, FLAKY, line);
        if (flaky && outcome != TestOutcome.PASS) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, FLAKY);
        }
        Long attempts = number(fields, ATTEMPTS, line);
        int tries = attempts == null ? (flaky ? 2 : 1) : Math.clamp(attempts, 0, 1000);
        if (tries < (flaky ? 2 : 1) || tries > 100) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, ATTEMPTS);
        }
        Long duration = number(fields, DURATION_MS, line);
        if (duration != null && duration < 0) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, DURATION_MS);
        }
        return new ResultLine(ref, caseId, outcome, flaky, tries, duration,
                ResultMessage.of(optionalText(fields, MESSAGE, line)), line);
    }

    private static String caseKind(Map<String, @Nullable Object> fields, long line) {
        String raw = optionalText(fields, CASE_KIND, line);
        try {
            return TestCaseText.requiredKindCode(raw, CASE_KIND);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, CASE_KIND);
        }
    }

    private static @Nullable TestCasePriority priority(Map<String, @Nullable Object> fields, long line) {
        String raw = optionalText(fields, PRIORITY, line);
        try {
            return TestCaseText.optionalPriority(raw, PRIORITY);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, PRIORITY);
        }
    }

    private static String title(Map<String, @Nullable Object> fields, long line) {
        String raw = optionalText(fields, TITLE, line);
        try {
            return TestCaseText.requiredTitle(raw, TITLE);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TITLE);
        }
    }

    private static String purpose(Map<String, @Nullable Object> fields, long line) {
        String raw = optionalText(fields, PURPOSE, line);
        try {
            return TestCaseText.requiredPurpose(raw, PURPOSE);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, PURPOSE);
        }
    }

    private static @Nullable String optionalQaProse(Map<String, @Nullable Object> fields, String name, int max, long line) {
        String raw = optionalText(fields, name, line);
        try {
            return TestCaseText.optionalMultiLine(raw, name, max);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
    }

    /**
     * An optional text of one line of a case, held to the rule of the sync ({@link TestCaseText#optionalSingleLine}) as it is
     * read: a character the field may not hold is refused wherever it stands, an edge included, and the length is that of the
     * text once its ledger ids are masked.
     */
    private static @Nullable String singleLine(Map<String, @Nullable Object> fields, String name, int max, long line) {
        String raw = optionalText(fields, name, line);
        try {
            return TestCaseText.optionalSingleLine(TestCaseKey.withoutLedgerIds(raw), name, max);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
    }

    private static TestOutcome outcome(String value, long line) {
        for (TestOutcome outcome : TestOutcome.values()) {
            if (Objects.equals(outcome.name(), value)) {
                return outcome;
            }
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, OUTCOME);
    }

    private static TestCaseKey testRef(Map<String, @Nullable Object> fields, long line) {
        String raw = optionalText(fields, TEST_REF, line);
        try {
            return TestCaseKey.of(raw, TEST_REF);
        } catch (ValidationException | IllegalArgumentException refused) {
            throw new IngestFormatException(IngestProblem.BAD_KEY, line, TEST_REF);
        }
    }

    /**
     * The tags of a line, held to the one rule of the tags of a case ({@link TestCaseText#tags}) as they are read: null when the
     * line gives none (a case keeps the tags it has), empty when it gives an empty array (a case loses its tags).
     */
    private static @Nullable List<String> tags(Map<String, @Nullable Object> fields, long line) {
        Object value = fields.get(TAGS);
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> list)) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
        }
        List<String> tags = new ArrayList<>(list.size());
        for (Object tag : list) {
            if (!(tag instanceof String text)) {
                throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
            }
            tags.add(text);
        }
        try {
            return TestCaseText.tags(TAGS, tags);
        } catch (ValidationException refused) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
        }
    }

    /** A required short token (a kind or an outcome): present, not blank and at most {@link #MAX_TOKEN} chars. */
    private static String token(Map<String, @Nullable Object> fields, String name, long line) {
        String value = optionalText(fields, name, line);
        if (value == null || value.isBlank() || value.length() > MAX_TOKEN) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
        return value;
    }

    /** An optional text of the header: masked of ledger ids and refused when longer than {@link #MAX_TOOL} code points. */
    private static @Nullable String toolText(Map<String, @Nullable Object> fields, String name, long line) {
        String value = optionalText(fields, name, line);
        if (value == null || value.isBlank()) {
            return null;
        }
        String masked = Objects.requireNonNull(TestCaseKey.withoutLedgerIds(value.strip()));
        if (masked.codePointCount(0, masked.length()) > MAX_TOOL) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
        return masked;
    }

    private static @Nullable String optionalText(Map<String, @Nullable Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    private static boolean flag(Map<String, @Nullable Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof Boolean) {
            return Boolean.TRUE.equals(value);
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    private static @Nullable Long number(Map<String, @Nullable Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof Long) {
            return (Long) value;
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    private static Map<String, @Nullable Object> object(String text, long line) {
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            Map<String, @Nullable Object> fields = new HashMap<>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.PROPERTY_NAME) {
                    throw new IngestFormatException(IngestProblem.BAD_JSON, line);
                }
                String name = parser.currentName();
                if (PROJECT_FIELDS.contains(name)) {
                    throw new IngestFormatException(IngestProblem.PROJECT_FIELD, line, name);
                }
                parser.nextToken();
                Object value = value(parser, line);
                if (fields.containsKey(name)) {
                    throw new IngestFormatException(IngestProblem.DUPLICATE_FIELD, line, name);
                }
                fields.put(name, value);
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
            skipObject(parser, line);
            return Map.of();
        }
        if (token == JsonToken.VALUE_NUMBER_FLOAT) {
            return parser.getDoubleValue();
        }
        throw new IngestFormatException(IngestProblem.BAD_JSON, line);
    }

    private static void skipObject(JsonParser parser, long line) {
        Set<String> seen = new HashSet<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() == JsonToken.PROPERTY_NAME) {
                String name = parser.currentName();
                if (!seen.add(name)) {
                    throw new IngestFormatException(IngestProblem.DUPLICATE_FIELD, line, name);
                }
                parser.nextToken();
                skipValue(parser, line);
            }
        }
    }

    private static void skipValue(JsonParser parser, long line) {
        if (parser.currentToken() == JsonToken.START_OBJECT) {
            skipObject(parser, line);
        } else if (parser.currentToken() == JsonToken.START_ARRAY) {
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                skipValue(parser, line);
            }
        }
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
