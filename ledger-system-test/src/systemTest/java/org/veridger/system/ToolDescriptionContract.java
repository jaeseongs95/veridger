// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * what the descriptions of the tools of a running server claim, read from its {@code tools/list} and set against what
 * the server does. This class reads and parses the descriptions (the numbers they quote, the command lines of
 * {@code ledger-cli} they tell to run, the field names they use); the tests of {@link AttachmentTransferSystemTest} run the packaged
 * server and the packaged CLI and compare. The first target is the six attachment tools, and the structure takes another group of
 * tools by giving their names.
 *
 * <p>An older text can be put in place of the served one for the checks ({@link #INJECTED}): a properties file in the format of
 * {@code messages/mcp.properties} (for example {@code git show v11.0.0:ledger-mcp-server/src/main/resources/messages/mcp.properties}).
 * The checks then run against that text and the current behavior, which is how a description that was left behind by a change of
 * behavior is shown to fail. It is a path of the test only: the server is never given another text.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ToolDescriptionContract {

    /** The tools of the first group: the attachment tools. */
    static final List<String> ATTACHMENT_TOOLS = List.of("artifact_begin", "artifact_chunk", "artifact_finish", "artifact_status",
            "artifact_read", "artifact_download_chunk");

    /** The input properties whose descriptions state a limit, with the key of their text in the message bundle. */
    static final Map<String, String> PROPERTY_KEYS = Map.of("artifact_chunk.data", "param.artifact_data",
            "artifact_download_chunk.maxBytes", "param.artifact_max_bytes");

    /** The system property that names a bundle with the texts to check in place of the served ones. */
    static final String INJECTED = "ledger.system.tool-descriptions";

    private static final Pattern MARKER = Pattern.compile("^\\[Veridger ([^]]+)] ");
    private static final Pattern BIG_NUMBER = Pattern.compile("(?<!\\w)(\\d{4,})(?!\\w)");
    private static final Pattern MEBIBYTES = Pattern.compile("(\\d+) MiB");
    private static final Pattern MINUTES = Pattern.compile("(?:(\\d+)|(five|ten))[ -]minutes?");
    private static final Pattern FIELD_NAME = Pattern.compile("\\b[a-z]+(?:[A-Z][a-z0-9]*)+\\b");
    private static final Pattern ERROR_CODE = Pattern.compile("\\bARTIFACT_[A-Z_]+\\b");
    private static final Pattern OPTION = Pattern.compile("--[a-z][a-z-]*");

    /** The descriptions of tools and of some of their input properties, by tool name and by {@code tool.property}. */
    record Texts(Map<String, String> tools, Map<String, String> properties) {

        Texts {
            tools = Map.copyOf(tools);
            properties = Map.copyOf(properties);
        }

        String tool(String name) {
            String text = tools.get(name);
            assertThat(text).as("the description of %s in tools/list", name).isNotNull();
            return text;
        }

        /** Every text of the group, the description of a tool before the descriptions of its properties. */
        Stream<String> all() {
            return Stream.concat(tools.values().stream(), properties.values().stream());
        }
    }

    /** The descriptions that {@code tools/list} of the server gives for the tools of the first group. */
    static Texts read(McpSyncClient client) {
        Map<String, String> tools = new LinkedHashMap<>();
        Map<String, String> properties = new LinkedHashMap<>();
        for (Tool tool : client.listTools().tools()) {
            if (ATTACHMENT_TOOLS.contains(tool.name())) {
                tools.put(tool.name(), tool.description());
                for (String key : PROPERTY_KEYS.keySet()) {
                    if (key.startsWith(tool.name() + ".")) {
                        properties.put(key, propertyDescription(tool, key.substring(tool.name().length() + 1)));
                    }
                }
            }
        }
        assertThat(tools.keySet()).as("tools/list names the tools of the group").containsExactlyInAnyOrderElementsOf(ATTACHMENT_TOOLS);
        return new Texts(tools, properties);
    }

    private static String propertyDescription(Tool tool, String property) {
        Object properties = tool.inputSchema().get("properties");
        assertThat(properties).as("input properties of %s", tool.name()).isInstanceOf(Map.class);
        Object described = ((Map<?, ?>) properties).get(property);
        assertThat(described).as("input property %s of %s", property, tool.name()).isInstanceOf(Map.class);
        return String.valueOf(((Map<?, ?>) described).get("description"));
    }

    /** The bundle that is named by {@link #INJECTED}, when the run is one of an older text. */
    static Optional<Path> injected() {
        return Optional.ofNullable(System.getProperty(INJECTED)).filter(path -> !path.isBlank()).map(Path::of);
    }

    /** The texts to check: the served ones, or the ones of the bundle that was named by {@link #INJECTED}. */
    static Texts contract(Texts served) {
        return injected().map(path -> replaced(served, path)).orElse(served);
    }

    static Texts replaced(Texts served, Path bundle) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(bundle, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException unreadable) {
            throw new IllegalStateException("the bundle " + bundle + " cannot be read", unreadable);
        }
        Map<String, String> tools = new LinkedHashMap<>();
        served.tools().forEach((name, text) -> tools.put(name, properties.getProperty("tool." + name, text)));
        Map<String, String> described = new LinkedHashMap<>();
        served.properties().forEach((key, text) -> described.put(key, properties.getProperty(PROPERTY_KEYS.get(key), text)));
        return new Texts(tools, described);
    }

    // ---- the marker of the version -------------------------------------------------------------------------------

    /** The version in the marker {@code [Veridger <version>]} that starts a description, or empty without a marker. */
    static Optional<String> markerVersion(String description) {
        Matcher marker = MARKER.matcher(description);
        return marker.find() ? Optional.of(marker.group(1)) : Optional.empty();
    }

    // ---- the numbers that a description quotes ------------------------------------------------------------------

    /** The numbers of four digits or more (the byte and character limits) of a text. */
    static Set<Long> bigNumbers(String text) {
        Set<Long> numbers = new TreeSet<>();
        BIG_NUMBER.matcher(text).results().forEach(found -> numbers.add(Long.parseLong(found.group(1))));
        return numbers;
    }

    /** The sizes in MiB and the times in minutes that a text quotes, as {@code "64 MiB"} and {@code "10 minutes"}. */
    static Set<String> quantities(String text) {
        Set<String> found = new TreeSet<>();
        MEBIBYTES.matcher(text).results().forEach(match -> found.add(match.group(1) + " MiB"));
        MINUTES.matcher(text).results().forEach(match -> found.add(
                (match.group(1) != null ? Integer.parseInt(match.group(1)) : "five".equals(match.group(2)) ? 5 : 10) + " minutes"));
        return found;
    }

    /** The error codes of the attachment tools that a text names. */
    static Set<String> errorCodes(String text) {
        Set<String> codes = new TreeSet<>();
        ERROR_CODE.matcher(text).results().forEach(match -> codes.add(match.group()));
        return codes;
    }

    /** The field names (lower camel case, such as {@code uploadTicket}) that a text uses. */
    static Set<String> fieldNames(String text) {
        Set<String> names = new TreeSet<>();
        FIELD_NAME.matcher(text).results().forEach(match -> names.add(match.group()));
        return names;
    }

    /** Every property name of the schemas of the tools of the group, input and output, at any depth. */
    static Set<String> schemaNames(McpSyncClient client) {
        Set<String> names = new LinkedHashSet<>();
        for (Tool tool : client.listTools().tools()) {
            if (ATTACHMENT_TOOLS.contains(tool.name())) {
                collectPropertyNames(tool.inputSchema(), names);
                collectPropertyNames(tool.outputSchema(), names);
            }
        }
        return names;
    }

    private static void collectPropertyNames(Object schema, Set<String> names) {
        if (schema instanceof Map<?, ?> map) {
            Object properties = map.get("properties");
            if (properties instanceof Map<?, ?> named) {
                named.keySet().forEach(key -> names.add(String.valueOf(key)));
            }
            map.values().forEach(value -> collectPropertyNames(value, names));
        } else if (schema instanceof Iterable<?> list) {
            list.forEach(value -> collectPropertyNames(value, names));
        }
    }

    // ---- the command lines of ledger-cli that a description tells to run ---------------------------------------------

    /**
     * The options of one {@code ledger-cli} command as a description writes it ({@code --file-list=<paths file>}), and whether the
     * description names the option {@code --url=<server address>} for this command, for a server that is not on this machine.
     */
    record CliCall(String command, List<String> options, boolean namesUrl) {

        /** The arguments of the command with the value of each option from {@code values} (by option name, e.g. {@code --out}). */
        List<String> arguments(Map<String, String> values) {
            List<String> arguments = new ArrayList<>(List.of(command.split(" ")));
            for (String option : options) {
                assertThat(values).as("the value that the description needs for %s of ledger-cli %s", option, command)
                        .containsKey(option);
                arguments.add(option + "=" + values.get(option));
            }
            if (namesUrl) {
                assertThat(values).as("the server address for --url").containsKey("--url");
                arguments.add("--url=" + values.get("--url"));
            }
            return arguments;
        }
    }

    /**
     * The command line of {@code ledger-cli <command>} that the description gives: the options written right after the command as
     * {@code --name=<placeholder>}. A description that gives no such line fails the check, so a command that a description names without
     * the options that make it run is found.
     */
    static CliCall cliCall(String toolName, String description, String command) {
        Pattern line = Pattern.compile("ledger-cli " + Pattern.quote(command) + "((?: --[a-z][a-z-]*=<[^>]*>)+)");
        Matcher found = line.matcher(description);
        assertThat(found.find()).as("the description of %s gives the command line of ledger-cli %s with its options: %s", toolName,
                command, description).isTrue();
        List<String> options = OPTION.matcher(found.group(1)).results().map(MatchResult::group).toList();
        // the option --url counts for this command when it stands between this line and the next command line of the text
        String after = description.substring(found.end());
        int next = after.indexOf("ledger-cli ");
        return new CliCall(command, options, (next < 0 ? after : after.substring(0, next)).contains("--url=<server address>"));
    }

    /** The options that the usage line of a command of the packaged CLI names. */
    static Set<String> usageOptions(String help, String command) {
        String usage = help.lines().filter(line -> line.startsWith(command + " ")).findFirst().orElse("");
        assertThat(usage).as("the usage line of ledger-cli %s in the help of the packaged CLI", command).isNotBlank();
        Set<String> options = new TreeSet<>();
        OPTION.matcher(usage).results().forEach(match -> options.add(match.group()));
        return options;
    }
}
