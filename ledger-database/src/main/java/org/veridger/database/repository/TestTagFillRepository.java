// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TestCaseText;

/**
 * Moves the tags of the test cases from the one text of each case to the tables of {@code V64__test_tags.sql}. The file drops that
 * text, so its tags are read before the file ({@link #readBefore}) and written after it ({@link #writeAfter}).
 *
 * <p>Every different name of a project becomes one tag, which keeps the name as it was written. The code is the name in upper case
 * with an underscore for each character that is no ASCII letter or digit. The names whose code would not have the form of a code, or
 * would be the same as the code of another name of the project, get {@code TAG_1}, {@code TAG_2} and so on in the order of the
 * names. A selector gets the code of the name it held, and a name that only a selector holds becomes a tag too, so a scope selects
 * the same cases as before.
 */
@Repository
public class TestTagFillRepository {

    private static final String FILE = "V64__test_tags.sql";
    private static final String NUMBERED = "TAG_";
    private static final int BATCH = 1000;

    /** A tag of a case by its name. */
    private record Tagged(String project, String caseId, String name) {
    }

    /** A TAG selector of a scope by the name that it selects. */
    private record Selecting(String project, String ownerEntity, String ownerId, int selectorNo, String name) {
    }

    /** The tags as the ledger had them before the file; empty for every other file. */
    public static final class Names {

        private static final Names NONE = new Names(List.of(), List.of());

        private final List<Tagged> cases;
        private final List<Selecting> selectors;

        private Names(List<Tagged> cases, List<Selecting> selectors) {
            this.cases = cases;
            this.selectors = selectors;
        }
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    public TestTagFillRepository(JdbcClient jdbc, JdbcTemplate batchJdbc) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
    }

    /** The tags of the cases and of the selectors when {@code fileName} is the file that moves them; nothing for any other. */
    public Names readBefore(String fileName) {
        if (!FILE.equals(fileName)) {
            return Names.NONE;
        }
        List<Tagged> cases = new ArrayList<>();
        jdbc.sql("SELECT project_id, id, case_tags FROM test_case WHERE case_tags IS NOT NULL").query(rs -> {
            String project = rs.getString(1);
            String caseId = rs.getString(2);
            for (String name : new TreeSet<>(List.of(rs.getString(3).split(",")))) {
                if (!name.isEmpty()) {
                    cases.add(new Tagged(project, caseId, name));
                }
            }
        });
        List<Selecting> selectors = jdbc.sql("SELECT project_id, owner_entity, owner_id, selector_no, pattern FROM test_selector "
                + "WHERE pattern_kind = :kind").param("kind", TestPatternKind.TAG.name())
                .query((rs, _) -> new Selecting(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5))).list();
        return new Names(cases, selectors);
    }

    /** Writes the tags that {@link #readBefore} gave into the tables that the file made; they are made by the owner at {@code now}. */
    public void writeAfter(Names names, Instant now) {
        Map<String, SortedSet<String>> namesOf = new TreeMap<>();
        names.cases.forEach(t -> namesOf.computeIfAbsent(t.project(), _ -> new TreeSet<>()).add(t.name()));
        names.selectors.forEach(s -> namesOf.computeIfAbsent(s.project(), _ -> new TreeSet<>()).add(s.name()));
        Map<String, Map<String, String>> codesOf = new HashMap<>();
        namesOf.forEach((project, of) -> {
            Map<String, String> codes = codes(of);
            codesOf.put(project, codes);
            batchJdbc.batchUpdate("INSERT INTO test_tag (project_id, tag_code, name, state, version, created_by, created_at) "
                    + "VALUES (?, ?, ?, ?, 0, ?, ?)", codes.entrySet(), BATCH, (ps, tag) -> {
                        ps.setString(1, project);
                        ps.setString(2, tag.getValue());
                        ps.setString(3, tag.getKey());
                        ps.setString(4, TestTagState.ACTIVE.token());
                        ps.setString(5, AuthorId.OWNER.value());
                        ps.setObject(6, UtcTime.toDb(now));
                    });
        });
        batchJdbc.batchUpdate("INSERT INTO test_case_tag (project_id, case_id, tag_code) VALUES (?, ?, ?)", names.cases, BATCH,
                (ps, tagged) -> {
                    ps.setString(1, tagged.project());
                    ps.setString(2, tagged.caseId());
                    ps.setString(3, codesOf.get(tagged.project()).get(tagged.name()));
                });
        batchJdbc.batchUpdate("UPDATE test_selector SET pattern = ? WHERE owner_entity = ? AND owner_id = ? AND selector_no = ?",
                names.selectors, BATCH, (ps, selecting) -> {
                    ps.setString(1, codesOf.get(selecting.project()).get(selecting.name()));
                    ps.setString(2, selecting.ownerEntity());
                    ps.setString(3, selecting.ownerId());
                    ps.setInt(4, selecting.selectorNo());
                });
    }

    /** The code of each of the names of one project, by name. */
    private static Map<String, String> codes(SortedSet<String> names) {
        Map<String, Integer> uses = new HashMap<>();
        names.forEach(name -> uses.merge(upperCased(name), 1, Integer::sum));
        Map<String, String> codes = new TreeMap<>();
        for (String name : names) {
            String code = upperCased(name);
            if (uses.get(code) == 1 && TestCaseText.KIND_CODE_PATTERN.matcher(code).matches()) {
                codes.put(name, code);
            }
        }
        Set<String> taken = new HashSet<>(codes.values());
        int number = 0;
        for (String name : names) {
            if (!codes.containsKey(name)) {
                String code;
                do {
                    number++;
                    code = NUMBERED + number;
                } while (taken.contains(code));
                codes.put(name, code);
            }
        }
        return codes;
    }

    private static String upperCased(String name) {
        StringBuilder code = new StringBuilder(name.length());
        name.toUpperCase(Locale.ROOT).codePoints()
                .forEach(c -> code.append(c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' ? (char) c : '_'));
        return code.toString();
    }
}
