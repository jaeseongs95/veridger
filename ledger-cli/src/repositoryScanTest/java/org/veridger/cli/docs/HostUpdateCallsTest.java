// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.cli.CliCommand;

/**
 * The installers and the updaters call {@code host-update} of ledger-cli.jar with the named options of the operation, as the
 * usage line of {@code host-update} (the source) lists them, and never with the positional words of the earlier releases. The
 * scripts are read as text; running them needs root or an elevated prompt (the process tests run their parts).
 */
class HostUpdateCallsTest {

    /** A call: the operation and the rest of the line. */
    private static final Pattern CALL = Pattern.compile("host-update (provision|plan|backup|migrate|init-attachment-key|apply)\\b(.*)");
    /** The name of an option written {@code --name=}, in any quoting of the four scripts. */
    private static final Pattern OPTION = Pattern.compile("--([a-z][a-z-]*)=");
    /**
     * A word right after the operation that is a value and no option: a variable or a quoted variable of sh and cmd, or a
     * variable that PowerShell quotes into the argument string.
     */
    private static final Pattern POSITIONAL = Pattern.compile("host-update (provision|plan|backup|migrate|init-attachment-key|apply)"
            + " +(\"[$%]|\\$[A-Za-z]|%[A-Za-z]|' *\\+ *\\(& \\$quote \\$)");

    /** The required options of each operation, read from the usage line of host-update in the English bundle. */
    private static Map<String, Set<String>> operations() {
        Properties bundle = new Properties();
        try (InputStream stream = new ClassPathResource("messages.properties").getInputStream()) {
            bundle.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("messages.properties cannot be read", e);
        }
        String usage = bundle.getProperty(CliCommand.HOST_UPDATE.usageKey());
        String syntax = usage.substring("host-update ".length(), usage.indexOf("   "));
        Map<String, Set<String>> operations = new LinkedHashMap<>();
        for (String form : syntax.split(" \\| ")) {
            String operation = form.substring(0, form.indexOf(' '));
            Set<String> required = new TreeSet<>();
            Matcher option = Pattern.compile("(?<!\\[)--([a-z][a-z-]*)=").matcher(form);
            while (option.find()) {
                required.add(option.group(1));
            }
            operations.put(operation, required);
        }
        assertThat(operations).as("operations of the usage line").containsOnlyKeys("provision", "plan", "backup", "migrate",
                "init-attachment-key", "apply");
        return operations;
    }

    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.sh", "deploy/install.cmd", "deploy/veridger-updater.sh", "deploy/veridger-updater.cmd"})
    @DisplayName("every host-update call of the installers and updaters gives exactly the named options its operation requires (and at most --stdin besides), and no positional value")
    void everyCallGivesTheNamedOptionsOfItsOperation(String script) {
        Map<String, Set<String>> operations = operations();
        List<String> calls = new ArrayList<>();
        for (String line : Repository.read(script).lines().toList()) {
            Matcher call = CALL.matcher(line);
            if (!call.find()) {
                continue;
            }
            calls.add(line);
            assertThat(POSITIONAL.matcher(line).find()).as("positional value in %s: %s", script, line).isFalse();
            Set<String> given = new TreeSet<>();
            Matcher option = OPTION.matcher(call.group(2));
            while (option.find()) {
                given.add(option.group(1));
            }
            assertThat(given).as("options of %s in %s", call.group(1), line).isEqualTo(operations.get(call.group(1)));
            boolean stdin = Stream.of("--stdin", "$STDIN", "%STDIN%").anyMatch(call.group(2)::contains);
            assertThat(stdin && !"provision".equals(call.group(1))).as("--stdin outside provision: %s", line).isFalse();
        }
        assertThat(calls).as("host-update calls of %s", script).isNotEmpty();
    }

    @Test
    @DisplayName("the Linux updater runs the backup and the migration of the installed ledger-cli.jar under a time limit of its own (timeout), a quarter of an hour above the limit of the database command: 4 h 15 min and 2 h 15 min")
    void theLinuxUpdaterLimitsTheBackupAndTheMigration() {
        List<String> calls = Repository.read("deploy/veridger-updater.sh").lines()
                .filter(line -> line.contains("host-update backup") || line.contains("host-update migrate"))
                .map(String::strip).toList();
        assertThat(calls).hasSize(2);
        assertThat(calls).anyMatch(line -> line.startsWith("if ! timeout --kill-after=30 15300 \"$JAVA\" -jar ") && line.contains("host-update backup"))
                .anyMatch(line -> line.startsWith("timeout --kill-after=30 8100 \"$JAVA\" -jar ") && line.contains("host-update migrate"));
    }
}
