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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.CliCommand;

/**
 * The thin updaters call {@code host-update apply} of {@code ledger-cli.jar} with the named options listed in the
 * usage line of {@code host-update} (never positional words), and the thin installers delegate directly to
 * {@code ledger-cli.jar install} rather than invoking {@code host-update} sub-operations directly.
 */
@VeridgerKind("UNIT")
class HostUpdateCallsTest {

    /** A call: the operation and the rest of the line. */
    private static final Pattern CALL = Pattern.compile("host-update (provision|plan|backup|migrate|init-attachment-key|apply)\\b(.*)");
    /** The name of an option written {@code --name=}, in any quoting of the four scripts. */
    private static final Pattern OPTION = Pattern.compile("--([a-z][a-z-]*)=");
    /**
     * A word right after the operation that is a value and no option: a variable or a quoted variable of sh and cmd.
     */
    private static final Pattern POSITIONAL = Pattern.compile("host-update (provision|plan|backup|migrate|init-attachment-key|apply)"
            + " +(\"[$%]|\\$[A-Za-z]|%[A-Za-z])");

    private record OperationOptions(Set<String> required, Set<String> optional) {
    }

    /** The required and optional valued options of each operation, read from usage.host-update in messages.properties. */
    private static Map<String, OperationOptions> operations() {
        Properties bundle = new Properties();
        try (InputStream stream = new ClassPathResource("messages.properties").getInputStream()) {
            bundle.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("messages.properties cannot be read", e);
        }
        String usage = bundle.getProperty(CliCommand.HOST_UPDATE.usageKey());
        String syntax = usage.substring("host-update ".length(), usage.indexOf("   "));
        Map<String, OperationOptions> operations = new LinkedHashMap<>();
        for (String form : syntax.split(" \\| ")) {
            String operation = form.substring(0, form.indexOf(' '));
            Set<String> required = new TreeSet<>();
            Set<String> optional = new TreeSet<>();
            Matcher option = Pattern.compile("(?<!\\[)--([a-z][a-z-]*)=").matcher(form);
            while (option.find()) {
                required.add(option.group(1));
            }
            Matcher opt = Pattern.compile("\\[--([a-z][a-z-]*)=").matcher(form);
            while (opt.find()) {
                optional.add(opt.group(1));
            }
            operations.put(operation, new OperationOptions(required, optional));
        }
        assertThat(operations).as("operations of the usage line").containsOnlyKeys("provision", "plan", "backup", "migrate",
                "init-attachment-key", "apply");
        return operations;
    }

    /** Collects a single logical command line, joining POSIX backslash line continuations. */
    private static List<String> logicalLines(String text) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : text.lines().toList()) {
            String stripped = line.stripTrailing();
            if (stripped.endsWith("\\")) {
                current.append(stripped, 0, stripped.length() - 1).append(' ');
            } else {
                current.append(stripped);
                result.add(current.toString());
                current.setLength(0);
            }
        }
        if (!current.isEmpty()) {
            result.add(current.toString());
        }
        return result;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7154")
    @ParameterizedTest
    @ValueSource(strings = {"deploy/veridger-updater.sh", "deploy/veridger-updater.cmd"})
    @DisplayName("every host-update call of the thin updaters invokes apply with all required named options, only known optional options, and no positional value")
    void everyUpdaterCallTargetsApplyWithValidNamedOptions(String script) {
        Map<String, OperationOptions> operations = operations();
        List<String> calls = new ArrayList<>();
        for (String line : logicalLines(Repository.read(script))) {
            String trimmed = line.strip();
            if (trimmed.startsWith("#") || trimmed.toLowerCase(java.util.Locale.ROOT).startsWith("rem ")) {
                continue;
            }
            Matcher call = CALL.matcher(line);
            if (!call.find()) {
                continue;
            }
            calls.add(line);
            assertThat(call.group(1)).as("operation in %s", script).isEqualTo("apply");
            assertThat(POSITIONAL.matcher(line).find()).as("positional value in %s: %s", script, line).isFalse();
            Set<String> given = new TreeSet<>();
            Matcher option = OPTION.matcher(call.group(2));
            while (option.find()) {
                given.add(option.group(1));
            }
            OperationOptions expected = operations.get("apply");
            Set<String> allowed = new TreeSet<>(expected.required());
            allowed.addAll(expected.optional());
            assertThat(given).as("required options of apply in %s", script).containsAll(expected.required());
            assertThat(allowed).as("allowed options of apply in %s", script).containsAll(given);
            boolean stdin = Stream.of("--stdin", "$STDIN", "%STDIN%").anyMatch(call.group(2)::contains);
            assertThat(stdin).as("--stdin passed to apply: %s", line).isFalse();
        }
        assertThat(calls).as("host-update calls of %s", script).isNotEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7155")
    @ParameterizedTest
    @ValueSource(strings = {"deploy/install.sh", "deploy/install.cmd"})
    @DisplayName("the thin installers delegate directly to ledger-cli.jar install and make no direct host-update calls")
    void installersDelegateDirectlyToInstallCommand(String script) {
        List<String> code = logicalLines(Repository.read(script)).stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")
                        && !line.toLowerCase(java.util.Locale.ROOT).startsWith("rem "))
                .toList();
        assertThat(code).noneMatch(line -> CALL.matcher(line).find());
        assertThat(code).anyMatch(line -> line.contains("ledger-cli.jar"));
        assertThat(code).anyMatch(line -> line.contains("--jars="));
        assertThat(code).anyMatch(line -> line.contains("ledger-cli.jar\" install") || line.contains("install --jars="));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7156")
    @Test
    @DisplayName("the Linux updater hands off via exec to ledger-cli.jar host-update apply with a health-ceiling option")
    void theLinuxUpdaterDelegatesViaExec() {
        List<String> calls = logicalLines(Repository.read("deploy/veridger-updater.sh")).stream()
                .map(String::strip)
                .filter(line -> line.startsWith("exec ") && line.contains("host-update apply"))
                .toList();
        assertThat(calls).hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("\"$LIB/ledger-cli.jar\"").contains("--health-ceiling="));
    }
}
