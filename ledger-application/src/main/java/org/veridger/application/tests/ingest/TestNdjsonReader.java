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
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.write.TestResultsOperation;
import org.veridger.application.write.TestSyncOperation;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseKey;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;

/**
 * Reads a file of the Veridger test manifest v1: newline-delimited JSON objects, each with {@code format_version} 1 and a
 * {@code kind}: first one {@code header}, then {@code case} and {@code result} lines. Each line is read on its own with a strict
 * UTF-8 decoder and a JSON parser bounded to {@link IngestLimits#MAX_JSON_DEPTH} levels and
 * {@link IngestLimits#MAX_JSON_STRING} characters a string; an object that names a field twice, a line of a missing or unknown
 * format version, a field that names a project and a key listed twice are refused. A field the version does not know is
 * skipped, so a later minor addition still reads. A refusal names the line, never its text.
 */
public final class TestNdjsonReader {

    /** The one format version this reader knows. */
    public static final int FORMAT_VERSION = 1;

    static final String FORMAT_VERSION_FIELD = "format_version";
    static final String KIND = "kind";
    static final String TOOL = "tool";
    static final String TOOL_VERSION = "tool_version";
    static final String KEY = "key";
    static final String FRAMEWORK = "framework";
    static final String NAME = "name";
    static final String PATH = "path";
    static final String TAGS = "tags";
    static final String DISABLED = "disabled";
    static final String OUTCOME = "outcome";
    static final String FLAKY = "flaky";
    static final String ATTEMPTS = "attempts";
    static final String DURATION_MS = "duration_ms";
    static final String MESSAGE = "message";

    static final String HEADER = "header";
    static final String CASE = "case";
    static final String RESULT = "result";

    private static final int MAX_TOOL = 100;
    private static final int MAX_TAG_COUNT = 100;

    /** The fields that would name a project: the project is the argument of the call, never a field of the file. */
    private static final Set<String> PROJECT_FIELDS = Set.of("project", "project_id", "projectId", "projectID");

    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(IngestLimits.MAX_JSON_DEPTH)
                    .maxStringLength(IngestLimits.MAX_JSON_STRING).maxNameLength(256).maxNumberLength(40).build())
            .build();

    private TestNdjsonReader() {
    }

    /**
     * Reads every line of {@code content} into {@code sink}, in the order of the file; returns how many case and result lines
     * there were.
     */
    public static int read(InputStream content, Consumer<TestRecord> sink) throws IOException {
        Lines lines = new Lines(content);
        Set<String> caseKeys = new HashSet<>();
        Set<String> resultKeys = new HashSet<>();
        boolean header = false;
        int records = 0;
        for (String text = lines.next(); text != null; text = lines.next()) {
            if (text.isBlank()) {
                continue;
            }
            long line = lines.number();
            Map<String, Object> fields = object(text, line);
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
                String key = record instanceof CaseLine c ? c.key().value() : ((ResultLine) record).key().value();
                if (!(record instanceof CaseLine ? caseKeys : resultKeys).add(key)) {
                    throw new IngestFormatException(IngestProblem.KEY_TWICE, line, KEY);
                }
            }
            sink.accept(record);
        }
        if (!header) {
            throw new IngestFormatException(IngestProblem.NO_HEADER, lines.number());
        }
        return records;
    }

    private static TestRecord record(Map<String, Object> fields, long line) {
        Object version = fields.get(FORMAT_VERSION_FIELD);
        if (version == null) {
            throw new IngestFormatException(IngestProblem.NO_FORMAT_VERSION, line);
        }
        if (!(version instanceof Long number) || number != FORMAT_VERSION) {
            throw new IngestFormatException(IngestProblem.UNKNOWN_FORMAT_VERSION, line);
        }
        String kind = text(fields, KIND, line, 16);
        if (HEADER.equals(kind)) {
            return new Header(free(fields, TOOL, line, MAX_TOOL), free(fields, TOOL_VERSION, line, MAX_TOOL), line);
        }
        if (CASE.equals(kind)) {
            return new CaseLine(key(fields, line), free(fields, FRAMEWORK, line, TestSyncOperation.MAX_FRAMEWORK),
                    free(fields, NAME, line, TestSyncOperation.MAX_NAME), free(fields, PATH, line, TestSyncOperation.MAX_PATH),
                    tags(fields, line), flag(fields, DISABLED, line), line);
        }
        if (RESULT.equals(kind)) {
            return result(fields, line);
        }
        throw new IngestFormatException(IngestProblem.UNKNOWN_KIND, line, KIND);
    }

    private static ResultLine result(Map<String, Object> fields, long line) {
        TestOutcome outcome = outcome(text(fields, OUTCOME, line, 16), line);
        boolean flaky = flag(fields, FLAKY, line);
        if (flaky && outcome != TestOutcome.PASS) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, FLAKY);
        }
        Long attempts = number(fields, ATTEMPTS, line);
        int tries = attempts == null ? (flaky ? 2 : 1) : (int) Math.max(0, Math.min(attempts, 1000));
        if (tries < (flaky ? 2 : 1) || tries > 100) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, ATTEMPTS);
        }
        Long duration = number(fields, DURATION_MS, line);
        if (duration != null && duration < 0) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, DURATION_MS);
        }
        return new ResultLine(key(fields, line), outcome, flaky, tries, duration,
                JUnitXmlReader.clipped(TestCaseKey.withoutLedgerIds(optionalText(fields, MESSAGE, line)),
                        TestResultsOperation.MAX_MESSAGE), line);
    }

    private static TestOutcome outcome(String value, long line) {
        for (TestOutcome outcome : TestOutcome.values()) {
            if (Objects.equals(outcome.name(), value)) {
                return outcome;
            }
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, OUTCOME);
    }

    private static TestCaseKey key(Map<String, Object> fields, long line) {
        String raw = optionalText(fields, KEY, line);
        try {
            return TestCaseKey.of(raw, KEY);
        } catch (ValidationException | IllegalArgumentException refused) {
            throw new IngestFormatException(IngestProblem.BAD_KEY, line, KEY);
        }
    }

    private static List<String> tags(Map<String, Object> fields, long line) {
        Object value = fields.get(TAGS);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list) || list.size() > MAX_TAG_COUNT) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
        }
        List<String> tags = new ArrayList<>(list.size());
        for (Object tag : list) {
            if (!(tag instanceof String text)) {
                throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
            }
            try {
                tags.add(TestCaseKey.check(text, TAGS));
            } catch (ValidationException refused) {
                throw new IngestFormatException(IngestProblem.BAD_FIELD, line, TAGS);
            }
        }
        return tags;
    }

    private static String text(Map<String, Object> fields, String name, long line, int max) {
        String value = optionalText(fields, name, line);
        if (value == null || value.isBlank() || value.length() > max) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
        return value;
    }

    /** An optional free text: masked of ledger ids and refused when longer than {@code max} code points. */
    private static String free(Map<String, Object> fields, String name, long line, int max) {
        String value = optionalText(fields, name, line);
        if (value == null || value.isBlank()) {
            return null;
        }
        String masked = TestCaseKey.withoutLedgerIds(value.strip());
        if (masked.codePointCount(0, masked.length()) > max) {
            throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
        }
        return masked;
    }

    private static String optionalText(Map<String, Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    private static boolean flag(Map<String, Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof Boolean) {
            return Boolean.TRUE.equals(value);
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    private static Long number(Map<String, Object> fields, String name, long line) {
        Object value = fields.get(name);
        if (value == null || value instanceof Long) {
            return (Long) value;
        }
        throw new IngestFormatException(IngestProblem.BAD_FIELD, line, name);
    }

    /**
     * The fields of one line: strings, whole numbers, booleans and lists of strings are kept; any other value (an object, a
     * fraction, a list of other values) is walked for its limits and duplicates and kept as a marker that no field accepts.
     */
    private static Map<String, Object> object(String text, long line) {
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            Map<String, Object> fields = new HashMap<>();
            for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT; token = parser.nextToken()) {
                String name = parser.currentName();
                if (PROJECT_FIELDS.contains(name)) {
                    throw new IngestFormatException(IngestProblem.PROJECT_FIELD, line);
                }
                if (fields.containsKey(name)) {
                    throw new IngestFormatException(IngestProblem.DUPLICATE_FIELD, line);
                }
                fields.put(name, value(parser, parser.nextToken(), line));
            }
            if (parser.nextToken() != null) {
                throw new IngestFormatException(IngestProblem.BAD_JSON, line);
            }
            return fields;
        } catch (StreamConstraintsException limit) {
            throw new IngestFormatException(IngestProblem.JSON_LIMIT, line);
        } catch (JacksonException broken) {
            throw new IngestFormatException(IngestProblem.BAD_JSON, line);
        }
    }

    private static final Object OTHER = new Object();

    private static Object value(JsonParser parser, JsonToken token, long line) {
        return switch (token) {
            case VALUE_STRING -> parser.getString();
            case VALUE_NUMBER_INT -> parser.getNumberType() == JsonParser.NumberType.INT
                    || parser.getNumberType() == JsonParser.NumberType.LONG ? (Object) parser.getLongValue() : OTHER;
            case VALUE_TRUE -> Boolean.TRUE;
            case VALUE_FALSE -> Boolean.FALSE;
            case VALUE_NULL -> null;
            case START_ARRAY -> array(parser, line);
            case START_OBJECT -> {
                skipObject(parser, line);
                yield OTHER;
            }
            default -> OTHER;
        };
    }

    private static Object array(JsonParser parser, long line) {
        List<String> strings = new ArrayList<>();
        boolean onlyStrings = true;
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_ARRAY; token = parser.nextToken()) {
            Object item = value(parser, token, line);
            if (item instanceof String s) {
                strings.add(s);
            } else {
                onlyStrings = false;
            }
        }
        return onlyStrings ? strings : OTHER;
    }

    /** Walks a nested object to its end, refusing a field named twice in it. */
    private static void skipObject(JsonParser parser, long line) {
        Set<String> names = new HashSet<>();
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT; token = parser.nextToken()) {
            if (!names.add(parser.currentName())) {
                throw new IngestFormatException(IngestProblem.DUPLICATE_FIELD, line);
            }
            value(parser, parser.nextToken(), line);
        }
    }

    /** The lines of a stream, each decoded as strict UTF-8 and at most {@link IngestLimits#MAX_LINE_BYTES} long. */
    private static final class Lines {

        private final InputStream in;
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private long number;
        private boolean ended;

        Lines(InputStream in) {
            this.in = in;
        }

        long number() {
            return number;
        }

        String next() throws IOException {
            if (ended) {
                return null;
            }
            buffer.reset();
            for (int b = in.read(); ; b = in.read()) {
                if (b < 0) {
                    ended = true;
                    if (buffer.size() == 0) {
                        return null;
                    }
                    break;
                }
                if (b == '\n') {
                    break;
                }
                if (buffer.size() >= IngestLimits.MAX_LINE_BYTES) {
                    throw new IngestFormatException(IngestProblem.LINE_TOO_LONG, number + 1);
                }
                buffer.write(b);
            }
            number++;
            byte[] bytes = buffer.toByteArray();
            int start = number == 1 && bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                    && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
            int end = bytes.length > start && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
            try {
                return decoder.reset().decode(ByteBuffer.wrap(bytes, start, end - start)).toString();
            } catch (CharacterCodingException malformed) {
                throw new IngestFormatException(IngestProblem.BAD_ENCODING, number);
            }
        }
    }
}
