// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** RUN-030: a scan of the main sources of every module: the encoding of the database is proved by a probe, not read from a list of names. */
@VeridgerKind("UNIT")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SchemaSettingsSourceTest {

    /** The standard view of the character sets of the database, and the method that read it (the encoding is proved by a probe now, RUN-030). */
    private static final Pattern CHARACTER_SET_VIEW = Pattern.compile("(?i)character_sets|\\bcharacterSets\\b");
    /** A name of a character set written as a literal, or a name folded in Java to compare it. */
    private static final Pattern CHARACTER_SET_NAME_COMPARISON = Pattern.compile(
            "(?i)\"utf-?8|toUpperCase|toLowerCase|equalsIgnoreCase|replaceAll");
    /** The words of the probe queries that only the dialect of SqlBuilder writes (a length of a cast bind value, the character sets of the schema and the server). */
    private static final Pattern PROBE_QUERY_TEXT = Pattern.compile(
            "(?i)(LENGTH|LEN)\\s*\\(\\s*CAST\\s*\\(\\s*\\?|SYSDUMMY1|DEFAULT_CHARACTER_SET_NAME|character_set_server");
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of("build", ".git", ".gradle", ".idea", "node_modules", "out");
    private static final Set<String> TEXT_FILES = Set.of("java", "properties", "yaml", "yml", "md", "kts", "sql", "sh", "cmd",
            "xml", "json", "txt", "toml");

    /** The text files of the main sources of every module, by their path in the repository (with '/'). */
    private final Map<String, String> texts = new LinkedHashMap<>();

    private static boolean isText(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot >= 0 && TEXT_FILES.contains(name.substring(dot + 1));
    }

    @BeforeAll
    void readTheRepository() throws IOException {
        // a Gradle test runs in the directory of its module; the repository is its parent
        Path root = Path.of("").toAbsolutePath().getParent();
        assumeTrue(Files.exists(root.resolve("settings.gradle.kts")), "run from a module of the repository: " + root);

        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                return SKIPPED_DIRECTORIES.contains(dir.getFileName().toString()) ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String path = root.relativize(file).toString().replace('\\', '/');
                if (path.contains("/src/main/") && isText(file)) {
                    texts.put(path, StandardCharsets.UTF_8.decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString());
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** The files of interest whose text matches {@code pattern}. A search that has no file to look into fails. */
    private List<String> filesMatching(Pattern pattern, Predicate<String> ofInterest) {
        List<String> searched = texts.keySet().stream().filter(ofInterest).toList();
        assertThat(searched).as("the files that are searched for %s", pattern).isNotEmpty();
        return searched.stream().filter(file -> pattern.matcher(texts.get(file)).find()).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6485")
    @Test
    @DisplayName("RUN-030 the encoding is proved by the probe of the dialect: no main source reads the character set view or compares a character set name, and the probe queries are in SqlBuilder only")
    void run030_theEncodingIsProvedByTheProbeOfTheDialect() {
        assertThat(filesMatching(CHARACTER_SET_VIEW, _ -> true)).as("main sources that read the list of character sets").isEmpty();
        assertThat(filesMatching(CHARACTER_SET_NAME_COMPARISON, file -> file.endsWith("/database/schema/DatabaseEncoding.java")))
                .as("a comparison of a character set name in the judgement").isEmpty();
        assertThat(filesMatching(PROBE_QUERY_TEXT, file -> file.endsWith(".java")))
                .as("the text of the probe queries is the builder's alone")
                .containsExactly("ledger-database/src/main/java/org/veridger/database/repository/SqlBuilder.java");
    }
}
