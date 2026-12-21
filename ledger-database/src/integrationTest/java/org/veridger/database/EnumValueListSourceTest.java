// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.Counter;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.Token;

/**
 * The value lists of the enumerated columns have one source, the Java enums: no CHECK of the latest schema lists exactly the
 * constant names or the tokens of an enum of the domain or of this module (V58 dropped those that did). A CHECK that states a
 * rule (a subset of an enum, a list that no enum holds, a rule over more than one column) is not a copy of an enum and may stay,
 * and the rule it states is held to the enum it is a subset of. The table schema_history is left out: the migration runners
 * coordinate on it, and altering it inside a migration deadlocks two runners that migrate at the same time (SCH-009).
 */
@DatabaseTest
class EnumValueListSourceTest {

    private static final Pattern LITERAL = Pattern.compile("'([^']*)'");

    /**
     * A list of one column as PostgreSQL gives it back: {@code CHECK (((c)::text = ANY ((ARRAY['a'::character varying, ...])::text[])))},
     * optionally after {@code (c IS NULL) OR}. A rule over more columns (an action with the columns it needs) is not such a list.
     */
    private static final Pattern ONE_COLUMN_LIST = Pattern.compile(
            "CHECK \\(+(?:\\(?\\w+ IS NULL\\)? OR \\(+)?\\(?\\w+\\)?::text = ANY \\(\\(ARRAY\\[[^]]*]\\)::text\\[]\\)\\)+");

    @Test
    @DisplayName("no CHECK of the latest schema repeats the constant names or the tokens of a Java enum of the domain or of the database module, and the scope list of a grant preset is the assignable scopes")
    void noCheckRepeatsTheConstantsOfAnEnum(LedgerTestContext context) throws IOException, URISyntaxException, ClassNotFoundException {
        Map<Set<String>, List<String>> enums = enumConstants();
        assertThat(enums).as("the enums were found").containsKey(constantsOf(OwnerAction.class));
        assertThat(enums).as("the tokens of the enums were found").containsKey(tokensOf(Scope.class));

        Map<String, Set<String>> checks = new TreeMap<>();
        JdbcClient.create(context.pool())
                // schema_history is left out: the runners coordinate on it, and a migration that altered it deadlocks two of them
                .sql("SELECT c.conname, pg_get_constraintdef(c.oid) AS definition FROM pg_constraint c "
                        + "JOIN pg_class t ON t.oid = c.conrelid WHERE c.contype = 'c' AND t.relname <> 'schema_history' "
                        + "AND c.connamespace = (SELECT oid FROM pg_namespace WHERE nspname = current_schema())")
                .query((row, _) -> Map.entry(row.getString("conname"), row.getString("definition"))).list().stream()
                .filter(check -> ONE_COLUMN_LIST.matcher(check.getValue()).matches())
                .forEach(check -> checks.put(check.getKey(), literals(check.getValue())));
        assertThat(checks).as("the schema still has one-column lists that state a rule (a subset of an enum)")
                .containsKey("ck_grant_preset_scope");
        assertThat(checks.get("ck_grant_preset_scope")).as("a preset holds exactly the scopes that can be assigned")
                .isEqualTo(Scope.assignable().stream().map(Enum::name).collect(Collectors.toCollection(TreeSet::new)));

        List<String> copies = new ArrayList<>();
        checks.forEach((name, values) -> {
            List<String> same = enums.get(values);
            if (values.size() > 1 && same != null) {
                copies.add(name + " = " + same);
            }
        });
        assertThat(copies).as("checks whose values are exactly the constants of an enum").isEmpty();
    }

    private static Set<String> literals(String definition) {
        Set<String> values = new TreeSet<>();
        Matcher matcher = LITERAL.matcher(definition);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    /**
     * The constant names of every enum of the domain and of this module, read without initialising the classes, and the tokens of
     * those that are {@link Token}s (which initialises them).
     */
    private static Map<Set<String>, List<String>> enumConstants()
            throws IOException, URISyntaxException, ClassNotFoundException {
        Map<Set<String>, List<String>> found = new HashMap<>();
        for (Class<?> anchor : List.of(OwnerAction.class, Counter.class)) {
            Path location = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(location)) {
                collect(location, anchor.getClassLoader(), found);
            } else {
                try (FileSystem jar = FileSystems.newFileSystem(location)) {
                    collect(jar.getPath("/"), anchor.getClassLoader(), found);
                }
            }
        }
        return found;
    }

    private static void collect(Path root, ClassLoader loader, Map<Set<String>, List<String>> found)
            throws IOException, ClassNotFoundException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                String relative = root.relativize(file).toString();
                String name = relative.substring(0, relative.length() - ".class".length()).replace(file.getFileSystem()
                        .getSeparator(), ".");
                if (!name.startsWith("org.veridger.")) {
                    continue;
                }
                Class<?> type = Class.forName(name, false, loader);
                if (type.isEnum()) {
                    found.computeIfAbsent(constantsOf(type), _ -> new ArrayList<>()).add(type.getName());
                    if (Token.class.isAssignableFrom(type)) {
                        found.computeIfAbsent(tokensOf(type), _ -> new ArrayList<>()).add(type.getName() + " (tokens)");
                    }
                }
            }
        }
    }

    private static Set<String> constantsOf(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields()).filter(Field::isEnumConstant).map(Field::getName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> tokensOf(Class<?> type) {
        return Arrays.stream(type.getEnumConstants()).map(constant -> ((Token) constant).token())
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
