// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Source-text rules of the catalogue that bytecode cannot express. Each returns the problems found. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SourceRules {

    private static final Pattern VENDOR = Pattern
            .compile("(?i)\\b(google|cloudflare|claude|codex|gemini|antigravity)\\b");

    private static final List<String> OS_TOKENS = List.of("os.name", "os.arch", "separatorChar", "File.separator",
            "EnabledOnOs", "DisabledOnOs", "EnabledIf(\"os", "condition.OS", "SystemUtils.IS_OS", "/proc/",
            "OperatingSystem.current(");
    private static final Pattern OS_HELPER_CALL = Pattern
            .compile("\\b(?:isWindows|isLinux|isMac|isMacOs|isPosix|isUnix|windowsPaths)\\s*\\(");
    private static final Pattern PATH_SEPARATOR_SNIFF = Pattern.compile(
            "pathSeparator(?:Char)?\\s*(?:==|!=|\\.equals)|[\"';:]\\s*(?:==|!=|\\.equals\\s*\\()\\s*(?:java\\.io\\.)?File\\.pathSeparator");

    private static final Pattern INJECTION = Pattern.compile("@(?:.*\\.)?(?:Autowired|Inject)");

    public static List<Path> javaFiles(Path root) {
        return filesEndingWith(root, ".java");
    }

    /** The files under {@code root}, or {@code root} itself, whose names end with one of the endings. */
    private static List<Path> filesEndingWith(Path root, String... endings) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> Stream.of(endings).anyMatch(p.toString()::endsWith)).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** ARC-032: no vendor, provider or cloud name in code. */
    public static List<String> vendorNames(Path mainJava) {
        List<String> problems = new ArrayList<>();
        for (Path file : javaFiles(mainJava)) {
            var matcher = VENDOR.matcher(read(file));
            if (matcher.find()) {
                problems.add(file + ": vendor name '" + matcher.group() + "'");
            }
        }
        return problems;
    }

    /**
     * ARC-033: Java does not need to know the operating system. No source reads the OS name, decides by the path
     * separator, switches a test by operating system or reads /proc. Paths, {@code Files.isSameFile},
     * {@code PathMatcher}, {@code ProcessHandle} and file system capabilities
     * ({@code supportedFileAttributeViews()}) replace them. The same holds for the build scripts ({@code *.gradle.kts}): a
     * program is found by looking for it in the folders of the PATH. A root is a folder or one file.
     */
    public static List<String> operatingSystemDetection(Path... roots) {
        List<String> problems = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.exists(root)) {
                continue;
            }
            for (Path file : filesEndingWith(root, ".java", ".gradle.kts")) {
                String text = read(file);
                for (String token : OS_TOKENS) {
                    if (text.contains(token)) {
                        problems.add(file + ": operating system detection '" + token + "'");
                    }
                }
                var helper = OS_HELPER_CALL.matcher(text);
                if (helper.find()) {
                    problems.add(file + ": OS-named helper '" + helper.group().strip() + "'");
                }
                var pathSep = PATH_SEPARATOR_SNIFF.matcher(text);
                if (pathSep.find()) {
                    problems.add(file + ": pathSeparator OS sniffing '" + pathSep.group().strip() + "'");
                }
            }
        }
        return problems;
    }

    /**
     * No class is given its parts by {@code @Autowired} or {@code @Inject}, however the annotation is imported or written: a class
     * takes them through its one constructor. The words in a comment or a literal are no annotation.
     */
    public static List<String> injectionAnnotations(Path... roots) {
        List<String> problems = new ArrayList<>();
        CodeUses.in(Stream.of(roots).flatMap(root -> javaFiles(root).stream()).toList(), INJECTION)
                .forEach((file, uses) -> uses.forEach(use -> problems.add(file + ":" + use)));
        return problems;
    }

    /** ARC-002 (text part): build files carry no add-opens and no preview. */
    public static List<String> forbiddenBuildSwitches(List<Path> buildFiles) {
        List<String> problems = new ArrayList<>();
        for (Path file : buildFiles) {
            String text = read(file);
            for (String token : List.of("--add-opens", "--enable-preview")) {
                if (text.contains(token)) {
                    problems.add(file + ": contains " + token);
                }
            }
        }
        return problems;
    }
}
