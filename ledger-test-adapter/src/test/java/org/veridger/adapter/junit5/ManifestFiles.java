// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.tests.ingest.TestFileInput;
import org.veridger.application.tests.ingest.TestFileSyntax;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestNdjsonWriter;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.application.tests.ingest.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;

/** The files that the adapter writes, read by the reader of the server. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ManifestFiles {

    /** The header line that a hand-written file of a test starts with. */
    static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"suite\":\"backend\"}\n";

    static List<TestRecord> read(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        List<TestRecord> records = new ArrayList<>();
        try (InputStream raw = new ByteArrayInputStream(bytes);
                TestFileInput.Opened opened = TestFileInput.open(raw, bytes.length)) {
            assertThat(opened.syntax()).isEqualTo(TestFileSyntax.NDJSON);
            TestNdjsonReader.read(opened.content(), records::add);
        }
        return records;
    }

    static Header header(Path file) throws IOException {
        return (Header) read(file).getFirst();
    }

    /** The tests of a file by name, in its order. */
    static Map<String, TestLine> tests(Path file) throws IOException {
        Map<String, TestLine> byName = new LinkedHashMap<>();
        linesOf(file, TestLine.class).forEach(test -> byName.put(test.name(), test));
        return byName;
    }

    /** The results of a file by the number of the test case, in its order. */
    static Map<String, TestCaseResult> results(Path file) throws IOException {
        Map<String, TestCaseResult> byCase = new LinkedHashMap<>();
        linesOf(file, ResultLine.class).forEach(result -> byCase.put(result.caseId(), result.result()));
        return byCase;
    }

    private static <T extends TestRecord> Stream<T> linesOf(Path file, Class<T> type) throws IOException {
        return read(file).stream().filter(type::isInstance).map(type::cast);
    }

    /** The records as the writer of the server writes them. */
    static String written(List<TestRecord> records) throws IOException {
        StringWriter out = new StringWriter();
        TestNdjsonWriter writer = new TestNdjsonWriter(out);
        for (TestRecord record : records) {
            writer.write(record);
        }
        return out.toString();
    }

    static Path write(Path file, String... lines) throws IOException {
        return Files.writeString(file, HEADER + String.join("", lines), StandardCharsets.UTF_8);
    }
}
