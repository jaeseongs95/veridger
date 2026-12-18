// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/** The target of what a command prints: a notice goes to the standard error where the output has one, and to the output otherwise. */
@Isolated("replaces System.out and System.err of the JVM")
class CliOutputTest {

    @Test
    @DisplayName("an output that has no channel of its own for notices prints them as it prints the rest")
    void aNoticeIsPrintedAsInfoByDefault() {
        List<String> printed = new ArrayList<>();
        CliOutput output = printed::add;

        output.info("done");
        output.warn("went on without the cache");

        assertThat(printed).containsExactly("done", "went on without the cache");
    }

    @Test
    @DisplayName("the stream output prints what a command did to the standard output and a notice to the standard error, so a script reads only the first")
    void theStreamOutputSeparatesNoticesFromTheResult() {
        PrintStream out = System.out;
        PrintStream err = System.err;
        ByteArrayOutputStream standard = new ByteArrayOutputStream();
        ByteArrayOutputStream error = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(standard, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(error, true, StandardCharsets.UTF_8));
            StreamCliOutput output = new StreamCliOutput();

            output.info("result");
            output.warn("notice");
            StreamCliOutput.hostUpdatePlan("plan");
            StreamCliOutput.hostUpdateFailure("failure");
        } finally {
            System.setOut(out);
            System.setErr(err);
        }

        assertThat(standard.toString(StandardCharsets.UTF_8)).contains("result").contains("plan")
                .doesNotContain("notice").doesNotContain("failure");
        assertThat(error.toString(StandardCharsets.UTF_8)).contains("notice").contains("failure")
                .doesNotContain("result").doesNotContain("plan");
    }
}
