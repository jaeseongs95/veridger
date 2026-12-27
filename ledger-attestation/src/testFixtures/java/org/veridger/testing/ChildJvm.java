// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * A second JVM that a test starts to run a main method as the program runs it: in a process of its own, so that what the main
 * method prints and the exit code it ends with are the ones a user sees. The JVM has the class path of the test JVM (in an
 * argument file: the class path of a module is longer than a command line of Windows may be), none of the options that the
 * environment hands to every JVM ({@link ChildEnvironment#JVM_OPTION_VARIABLES}), and the coverage agent of the test JVM when it
 * has one, so that the code the second JVM runs counts for the coverage of the module (the agent appends to the same file).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ChildJvm {

    /** The paths in the option of the coverage agent: its jar and the file that it appends to. */
    private static final Pattern AGENT_PATHS = Pattern.compile("(?<=^-javaagent:|[=,]destfile=)[^=,]+");

    /**
     * The process of a JVM that runs the main method of {@code main} with {@code arguments}; its argument file is written in
     * {@code directory}. {@code options} go to the JVM before the class path (system properties, for one).
     */
    public static ProcessBuilder of(Path directory, Class<?> main, List<String> options, String... arguments) throws IOException {
        List<String> lines = new ArrayList<>();
        coverageAgent().map(ChildJvm::quoted).ifPresent(lines::add);
        options.stream().map(ChildJvm::quoted).forEach(lines::add);
        lines.add("-cp");
        lines.add(quoted(System.getProperty("java.class.path")));
        lines.add(main.getName());
        Path file = Files.createTempFile(directory, "jvm", ".args");
        // the launcher reads an argument file in the native encoding
        Files.write(file, lines, Charset.forName(System.getProperty("native.encoding")));
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "@" + file));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command);
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        return builder;
    }

    /**
     * The option of the JaCoCo agent of the test JVM, if it has one, for a JVM that is started in any folder: Gradle names the files of
     * the agent from the folder of the module.
     */
    public static Optional<String> coverageAgent() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(option -> option.startsWith("-javaagent:") && option.contains("jacocoagent")).findFirst()
                .map(option -> AGENT_PATHS.matcher(option).replaceAll(path ->
                        Matcher.quoteReplacement(Path.of(path.group()).toAbsolutePath().toString())));
    }

    /** One argument of an argument file: in double quotes, a backslash written twice. */
    static String quoted(String argument) {
        return "\"" + argument.replace("\\", "\\\\") + "\"";
    }
}
