// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.tests.ingest.TestRecord.TestLine;

/** The lines of a test manifest as text, and what the reader makes of them. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ManifestText {

    /** A header of the suite {@code backend}. */
    static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"suite\":\"backend\"}\n";
    static final String CASE = "SHOP-TC-UNIT-0001";

    /** A line of a test of the kind UNIT; {@code more} is empty or further fields, each after a comma. */
    static String test(String name, String more, String... caseIds) {
        String ids = Stream.of(caseIds).map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        return "{\"format_version\":3,\"kind\":\"test\",\"name\":\"" + name + "\",\"case_kind\":\"UNIT\",\"case_ids\":[" + ids + "]"
                + more + "}\n";
    }

    /** A line of a result; {@code more} is empty or further fields, each after a comma. */
    static String result(String caseId, String outcome, String more) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"" + outcome + "\"" + more
                + "}\n";
    }

    static InputStream utf8(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    static List<TestRecord> read(String text) {
        List<TestRecord> records = new ArrayList<>();
        try {
            TestNdjsonReader.read(utf8(text), records::add);
        } catch (IOException unexpected) {
            throw new UncheckedIOException(unexpected);
        }
        return records;
    }

    /** The test on the line after {@link #HEADER}. */
    static TestLine readTest(String line) {
        return (TestLine) read(HEADER + line).get(1);
    }

    /** The result on the line after {@link #HEADER}. */
    static ResultLine readResult(String line) {
        return (ResultLine) read(HEADER + line).get(1);
    }

    static IngestFormatException refusal(String text) {
        return refusal(text.getBytes(StandardCharsets.UTF_8));
    }

    static IngestFormatException refusal(byte[] file) {
        try {
            TestNdjsonReader.read(new ByteArrayInputStream(file), _ -> {
            });
        } catch (IngestFormatException refused) {
            return refused;
        } catch (IOException unexpected) {
            throw new UncheckedIOException(unexpected);
        }
        throw new AssertionError("the manifest was not refused");
    }
}
