// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestTagState;
import org.veridger.testing.TestOwners;

/**
 * The test cases of a project, the suite whose tests check them, and the results of that suite, as their author writes them.
 * The tests tell a case by its title: {@code a::one} is a unit case with the tag {@code a} (its code is {@code A}), checked by a
 * test of the same name.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestRuns {

    private static final String SUITE = "backend";

    /** Turns the test cases of the project on, with an active {@code milestone} and the scopes that the author and the reviewer need. */
    public static void enable(Scenario s, String milestone) {
        attribute(s, "test_cases", "Y");
        s.ensureMilestone(milestone);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
    }

    /**
     * A CI job of the project with an upload token that the owner issued, which runs on {@code commit} of the branch main; the
     * results of CI count toward the standings of the cases ({@code test_ci_gate}).
     */
    public static CiCaller ci(Scenario s, String commit) {
        attribute(s, "test_ci_gate", "Y");
        CiTokenService.IssuedToken issued = s.bean(CiTokenService.class).issue(
                new CiTokenService.IssueCommand(s.projectId(), null, "pipeline", 30), TestOwners.OWNER);
        CiCaller c = s.bean(CiAuthService.class).authenticateBearer(issued.rawToken()).orElseThrow();
        return new CiCaller(c.authorId(), c.credentialId(), c.projectId(), c.milestoneId(), c.allowSync(), "job:build-1", "main",
                commit, c.oidc());
    }

    /** Sets an attribute of the project as the owner. */
    public static void attribute(Scenario s, String code, String value) {
        attributeOf(s, s.projectId(), code, value);
    }

    /** Sets an attribute of any project as the owner. */
    public static void attributeOf(Scenario s, String projectId, String code, String value) {
        s.bean(ProjectAttributeService.class).set(projectId, List.of(new ProjectAttrInput(code, List.of(value), null)),
                null, TestOwners.OWNER);
    }

    /** The code of the tag of the project with this name, in upper case; the tag is made when the project has none yet. */
    public static String tag(Scenario s, String name) {
        String code = tagCode(name);
        TestTagRepository tags = s.bean(TestTagRepository.class);
        if (tags.find(s.projectId(), code).isEmpty()) {
            s.ctx().txVoid(() -> tags.insert(new TestTagRepository.Tag(s.projectId(), code, name, TestTagState.ACTIVE, 0,
                    "user:owner", Instant.parse("2026-12-23T00:00:00Z"))));
        }
        return code;
    }

    /** The codes of the tags that a case carries, in order. */
    public static List<String> tagsOf(Scenario s, String caseId) {
        return s.bean(TestTagRepository.class).tagsOfCases(s.projectId(), List.of(caseId)).getOrDefault(caseId, List.of())
                .stream().map(TestTagRepository.Tag::code).sorted().toList();
    }

    /**
     * Writes a new case for each of these titles, as {@link #newCase} does, in batches of as many as one batch takes; answers their
     * numbers in the order of the titles.
     */
    public static List<String> newCases(Scenario s, List<String> titles) {
        titles.stream().filter(title -> title.contains("::")).map(TestRuns::tagName).distinct().forEach(name -> tag(s, name));
        List<BatchOpInput> cases = titles.stream().map(title -> (BatchOpInput) new BatchOpInput.TestCaseSave(s.projectId(), null,
                null, "UNIT", title, null, "Verify " + title, null, null, null, null, null, null, null,
                title.contains("::") ? List.of(tagCode(tagName(title))) : List.of(), null, null, List.of(),
                Scenario.REASON)).toList();
        return cases.isEmpty() ? List.of() : s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), cases).results()
                .stream().map(result -> ((TestCaseSaveResult) result).id()).toList();
    }

    /** The name of the tag of a title such as {@code a::one}. */
    private static String tagName(String title) {
        return title.substring(0, title.indexOf("::"));
    }

    private static String tagCode(String name) {
        return name.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    /** Writes a new case with this title into the milestones of these names. */
    public static TestCaseSaveResult newCase(Scenario s, String title, String... milestones) {
        List<String> tags = title.contains("::") ? List.of(tag(s, tagName(title))) : List.of();
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(),
                s.projectId(), null, null, "UNIT", title, null, "Verify " + title, null, null, null, null, null, null, null, tags,
                null, null, List.of(milestones), Scenario.REASON));
    }

    /** The number of a new case of another project, which has its test cases on. */
    public static String caseOfAnotherProject(Scenario s) {
        String other = s.otherProject();
        attributeOf(s, other, "test_cases", "Y");
        s.grant(Scenario.AUTHOR, other, "test_sync");
        return s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), other, null,
                null, "UNIT", "Foreign", null, "Of another project", null, null, null, null, null, null, null, null, null, null,
                null, Scenario.REASON)).id();
    }

    /** The number of the case with this title. */
    public static String caseId(Scenario s, String title) {
        return find(s, title).orElseThrow();
    }

    /** The numbers of the cases with these titles by title, without the titles that no case has. */
    private static Map<String, String> caseIds(Scenario s, String... titles) {
        return s.ctx().jdbc().sql("SELECT id, title FROM test_case WHERE project_id = ? AND title = ANY (?)")
                .params(s.projectId(), titles).query((rs, _) -> Map.entry(rs.getString("title"), rs.getString("id"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static Optional<String> find(Scenario s, String title) {
        return s.ctx().jdbc().sql("SELECT id FROM test_case WHERE project_id = ? AND title = ?")
                .params(s.projectId(), title).query(String.class).optional();
    }

    /** The test of the case with this title, a case that is written now when there is none. */
    public static TestInput test(Scenario s, String title, boolean disabled) {
        return test(title, find(s, title).orElseGet(() -> newCase(s, title).id()), disabled);
    }

    private static TestInput test(String title, String caseId, boolean disabled) {
        return new TestInput(title, "UNIT", List.of(caseId), "junit5", null, disabled);
    }

    /** The tests of the cases with these titles, as {@link #test} makes them, all of them turned on. */
    public static List<TestInput> tests(Scenario s, String... titles) {
        Map<String, String> ids = new HashMap<>(caseIds(s, titles));
        List<String> missing = Stream.of(titles).distinct().filter(title -> !ids.containsKey(title)).toList();
        List<String> written = newCases(s, missing);
        for (int i = 0; i < missing.size(); i++) {
            ids.put(missing.get(i), written.get(i));
        }
        return Stream.of(titles).map(title -> test(title, Objects.requireNonNull(ids.get(title)), false)).toList();
    }

    /** Syncs these tests as the whole suite and links their cases to the milestone. */
    public static TestSyncResult sync(Scenario s, String milestone, List<TestInput> tests) {
        return s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null,
                milestone, null, null, SUITE, tests, "commit abc", Scenario.REASON));
    }

    /** Syncs the tests of the cases with these titles as the whole suite and links the cases to the milestone. */
    public static void sync(Scenario s, String milestone, String... titles) {
        sync(s, milestone, tests(s, titles));
    }

    /** Takes the case with this title out of the milestone as the author. */
    public static void unlink(Scenario s, String title, String milestoneId) {
        s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone",
                caseId(s, title), milestoneId, Scenario.REASON, true));
    }

    /** The ids of the cases that the issue or the task ({@code TASK}) lost before they were met and does not have again. */
    public static List<String> dropped(Scenario s, String entity, String id) {
        return s.bean(TestScopeDropRepository.class).ofOwner(new TestScopeRepository.Owner(entity, id), s.projectId()).stream()
                .map(TestScopeDropRepository.Drop::caseId).toList();
    }

    /** One result of the case with this title. */
    public static ResultInput result(Scenario s, String title, String outcome) {
        return result(caseId(s, title), outcome);
    }

    public static ResultInput result(String caseId, String outcome) {
        return new ResultInput(caseId, outcome, null, null, 5L, null, null);
    }

    /** A query of {@code ledger_tests} for one view and, where the view takes one, one id, with no other filter. */
    public static TestReadService.Query query(String project, @Nullable String milestoneId, @Nullable String milestone, String view,
            @Nullable String id) {
        return new TestReadService.Query(project, milestoneId, milestone, view, id, null, null, null, null, null, null, null, null,
                null, null, null);
    }

    /** Uploads one run of the project for {@code milestone} in which the case of every title has {@code outcome}. */
    public static void publish(Scenario s, String milestone, String outcome, String... titles) {
        Map<String, String> ids = caseIds(s, titles);
        List<ResultInput> results = Stream.of(titles)
                .map(title -> result(Objects.requireNonNull(ids.get(title), title), outcome)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), null,
                milestone, null, "linux", results, Scenario.REASON));
    }

    /** The operation that adds a rule to the test scope of an issue or a task in its only milestone; a tag is given by its name. */
    public static BatchOpInput.TestLink rule(Scenario s, String entity, String id, @Nullable String mode, String kind,
            String pattern) {
        return new BatchOpInput.TestLink(s.projectId(), entity, id, "add", null, null, mode, kind,
                "TAG".equals(kind) ? tag(s, pattern) : pattern, null, null, Scenario.REASON);
    }
}
