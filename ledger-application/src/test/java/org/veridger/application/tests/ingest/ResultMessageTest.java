// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;

/** The one rule of the message of a result: ledger ids masked, at most 2000 characters, never half a mask or half a character. */
class ResultMessageTest {

    private static final String ID = "ACME-I-0001";

    @Test
    @DisplayName("A message is cut after its ids are masked, at whole characters, and a mask at the cut is dropped whole")
    void theCutKeepsWholeMasksAndCharacters() {
        assertThat(ResultMessage.of(null)).isNull();
        assertThat(ResultMessage.of(" \n ")).isNull();
        assertThat(ResultMessage.of("  see " + ID + "  ")).isEqualTo("see [id]");

        String faces = "\uD83D\uDE00".repeat(ResultMessage.MAX_CHARS);
        assertThat(ResultMessage.of(faces)).isEqualTo(faces);
        assertThat(ResultMessage.of(faces + "x")).isEqualTo(faces);

        String fits = "x".repeat(ResultMessage.MAX_CHARS - 5) + " ";
        assertThat(ResultMessage.of(fits + ID)).as("longer than the limit until the id is masked").isEqualTo(fits + "[id]");
        assertThat(ResultMessage.of(fits + ID + " and more")).isEqualTo(fits + "[id]");
        for (int kept = 1; kept <= 3; kept++) {
            String before = "x".repeat(ResultMessage.MAX_CHARS - kept - 1);
            assertThat(ResultMessage.of(before + " " + ID)).as("%d characters of the mask fit", kept).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("A character the database cannot store is replaced and the rest of the message is kept")
    void unstorableCharactersAreReplaced() {
        assertThat(ResultMessage.of("a\u0000b\uD800c\uDC00d")).isEqualTo("a\uFFFDb\uFFFDc\uFFFDd");
    }

    @Test
    @DisplayName("A line of a result file and a case of a JUnit file keep the same message")
    void bothFilesKeepTheSameMessage() throws IOException {
        for (String raw : List.of("see " + ID, "x".repeat(ResultMessage.MAX_CHARS - 3) + " " + ID,
                "x".repeat(ResultMessage.MAX_CHARS + 1), "\uD83D\uDE00".repeat(ResultMessage.MAX_CHARS + 1))) {
            List<TestRecord> lines = new ArrayList<>();
            TestNdjsonReader.read(stream("{\"format_version\":2,\"kind\":\"header\"}\n{\"format_version\":2,\"kind\":\"result\","
                    + "\"test_ref\":\"pkg.A.one\",\"outcome\":\"FAIL\",\"message\":\"" + raw + "\"}\n"), lines::add);
            List<XmlCase> cases = new ArrayList<>();
            JUnitXmlReader.read(stream("<testsuite><testcase classname=\"pkg.A\" name=\"one\"><failure message=\"" + raw
                    + "\"/></testcase></testsuite>"), cases::add);

            assertThat(((ResultLine) lines.getLast()).message()).isEqualTo(ResultMessage.of(raw));
            assertThat(cases).singleElement().extracting(XmlCase::message).isEqualTo(ResultMessage.of(raw));
        }
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
