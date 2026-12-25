// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** What the programs of an installation wrote: the logs of the servers and the output of each command and hook. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ProgramLogs {

    private static final Pattern STACK_TRACE = Pattern.compile(
            "(?m)^\\s+at [A-Za-z_$][\\w$.<>]*\\(.*\\)\\s*$|^Caused by: |Exception in thread ");

    /**
     * Checks that nothing which the programs wrote below the folder holds one of the secrets or a stack trace: what the tests
     * have refused are expected errors.
     */
    static void assertClean(Path folder, List<String> secrets) throws IOException {
        List<Path> logs;
        try (Stream<Path> files = Files.walk(folder)) {
            logs = files.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".log")
                    || file.toString().endsWith(".out")).toList();
        }
        assertThat(logs).as("the logs of the run").isNotEmpty();
        List<String> withSecret = new ArrayList<>();
        List<String> withTrace = new ArrayList<>();
        for (Path log : logs) {
            String content = JavaProcess.text(log);
            if (secrets.stream().anyMatch(content::contains)) {
                withSecret.add(folder.relativize(log).toString());
            }
            Matcher found = STACK_TRACE.matcher(content);
            if (found.find()) {
                withTrace.add(folder.relativize(log) + ": " + found.group().strip());
            }
        }
        // the paths (and for a trace its first line): a secret is never part of a message
        assertThat(withSecret).as("logs that hold a token or a password").isEmpty();
        assertThat(withTrace).as("logs that hold a stack trace").isEmpty();
    }
}
