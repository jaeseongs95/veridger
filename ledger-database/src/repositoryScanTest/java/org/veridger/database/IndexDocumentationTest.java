// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/** The table of the indexes in the documentation says what the schema files leave. */
@VeridgerKind("UNIT")
class IndexDocumentationTest {

    private static final Path REPOSITORY = Path.of("src/main/java/org/veridger/database/repository");
    private static final Pattern COMMENT = Pattern.compile("--[^\\n]*");
    /** An index that is made, or an index or a table that is dropped. */
    private static final Pattern CHANGE = Pattern.compile("CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+(?<made>\\w+)\\s+ON\\s+(?<table>\\w+)"
            + "\\s*\\((?<columns>[^)]*)\\)|DROP\\s+INDEX\\s+(?<index>\\w+)|DROP\\s+TABLE\\s+(?<gone>\\w+)");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");

    private record Index(String table, List<String> columns) {
    }

    /** The ordinary indexes that the shipped schema files leave, by name: an index goes with its table. */
    private static Map<String, Index> indexes() {
        Map<String, Index> indexes = new TreeMap<>();
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            Matcher change = CHANGE.matcher(COMMENT.matcher(file.text()).replaceAll(""));
            while (change.find()) {
                String made = change.group("made");
                String table = change.group("gone");
                if (made != null) {
                    indexes.put(made, new Index(change.group("table"), Arrays.stream(change.group("columns").split(","))
                            .map(column -> column.strip().split("\\s+")[0]).toList()));
                } else if (table != null) {
                    indexes.values().removeIf(index -> Objects.equals(index.table(), table));
                } else {
                    indexes.remove(change.group("index"));
                }
            }
        }
        return indexes;
    }

    private static List<String> names(String cell) {
        return CODE.matcher(cell).results().map(name -> name.group(1)).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7552")
    @ParameterizedTest
    @ValueSource(strings = {"database-indexes.md", "database-indexes.ko.md"})
    @DisplayName("each ordinary index of the schema has one row in the documentation, with its table, a purpose, queries that exist and columns that the index has, and no other index has one")
    void eachIndexIsDocumented(String document) throws IOException {
        Map<String, Index> indexes = indexes();
        List<String[]> rows = Files.readAllLines(Path.of("..", "docs").resolve(document)).stream()
                .filter(line -> line.startsWith("| `")).map(line -> line.split("\\s*\\|\\s*")).toList();

        assertThat(rows.stream().map(row -> names(row[2]).getFirst())).containsExactlyInAnyOrderElementsOf(indexes.keySet());
        for (String[] row : rows) {
            String name = names(row[2]).getFirst();
            Index index = Objects.requireNonNull(indexes.get(name));
            assertThat(names(row[1])).as(name).containsExactly(index.table());
            assertThat(row[3]).as("the purpose of %s", name).isNotBlank();
            assertThat(index.columns()).as("the columns of %s", name).containsAll(names(row[5])).containsAll(names(row[6]));
            assertThat(names(row[4])).as("the queries of %s", name).isNotEmpty().allSatisfy(IndexDocumentationTest::requireQuery);
        }
    }

    /** The repository exists, and declares or overloads the method when one is named. */
    private static void requireQuery(String query) throws IOException {
        String[] parts = query.split("\\.");
        String source = Files.readString(REPOSITORY.resolve(parts[0] + ".java"));
        if (parts.length > 1) {
            assertThat(Pattern.compile("[\\w>] " + parts[1] + "\\(").matcher(source).results().map(MatchResult::group)
                    .collect(Collectors.toSet())).as(query).isNotEmpty();
        }
    }
}
