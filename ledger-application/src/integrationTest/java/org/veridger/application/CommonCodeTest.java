// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.testing.Refusals.refusal;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.CodeResult;
import org.veridger.application.admin.CommonCodeService.Confirmations;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestBeans;
import org.veridger.application.write.SaveService;
import org.veridger.apptest.LedgerTestRunners;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.CodeValue;
import org.veridger.testing.TestOwners;

/** SVC-CC-01 to SVC-CC-07, SVC-CC-09 to SVC-CC-11, SVC-CC-14, SVC-CC-17 and SVC-CC-18: extensible common codes. */
@VeridgerKind("INT")
@LedgerServiceTest
class CommonCodeTest {

    private static CodeCommand code(String group, String code) {
        return new CodeCommand(group, code, "이름", "Name", null, null, 25, null);
    }

    private long revision(Scenario s) {
        return s.bean(CodeRevisionRepository.class).current();
    }

    static Stream<String> codeGroups() {
        return Stream.of("ISSUE_CATEGORY", "ISSUE_SEVERITY", "DELIVERABLE_KIND", "RELATION_KIND");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8146")
    @ParameterizedTest
    @MethodSource("codeGroups")
    @DisplayName("SVC-CC-01: all four extensible code groups are accepted")
    void cc01_validGroups(String group, Scenario s) {
        CodeCommand inactive = new CodeCommand(group, "CC01_" + s.code(), "이름", "Name", null, null, 25, "INACTIVE");
        assertThat(s.bean(CommonCodeService.class).set(inactive, TestOwners.OWNER).code().group().name())
                .isEqualTo(group);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8147")
    @Test
    @DisplayName("SVC-CC-01: any other group is refused")
    void cc01_otherGroup(Scenario s) {
        Expect.refused(() -> s.bean(CommonCodeService.class).set(code("X", "CC01"), TestOwners.OWNER), "group",
                ValidationReason.UNKNOWN_VALUE, "X");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8148")
    @Test
    @DisplayName("SVC-CC-02: a new code is active, bumps the revision and is usable at once")
    void cc02_newCode(Scenario s) {
        long before = revision(s);
        String category = "UI_" + s.code();
        var result = s.bean(CommonCodeService.class).set(new CodeCommand("ISSUE_CATEGORY", category, "화면", "UI",
                null, null, 25, null), TestOwners.OWNER);
        assertThat(result.code().state()).isEqualTo(CodeState.ACTIVE);
        assertThat(result.revision()).isEqualTo(before + 1);
        var fields = s.issueFields("i");
        fields.put("category", category);
        assertThat(s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields)).version())
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8149")
    @Test
    @DisplayName("SVC-CC-03: an inactive code stays, is refused for new writes and kept by existing rows")
    void cc03_inactive(Scenario s) {
        String category = "OLD_" + s.code();
        s.bean(CommonCodeService.class).set(new CodeCommand("ISSUE_CATEGORY", category, "옛", "Old", null, null, 30,
                null), TestOwners.OWNER);
        var fields = s.issueFields("i");
        fields.put("category", category);
        var issue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));
        s.bean(CommonCodeService.class).set(new CodeCommand("ISSUE_CATEGORY", category, "옛", "Old", null, null, 30,
                "INACTIVE"), TestOwners.OWNER);
        assertThat(s.bean(CommonCodeRepository.class).find(CodeGroup.ISSUE_CATEGORY, CodeValue.of(category)))
                .isPresent();
        Expect.fails(() -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields)),
                ValidationCode.CODE_INVALID);
        assertThat(s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", issue.id(), 1,
                Map.of("title", "kept"))).version()).isEqualTo(2);
        assertThat(Objects.requireNonNull(s.issue(issue.id()).category()).value()).isEqualTo(category);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8150")
    @Test
    @DisplayName("SVC-CC-04: the same key updates text and state; the service has no delete and no rename")
    void cc04_neverDeleted(Scenario s) {
        String name = "CC04_" + s.code();
        s.bean(CommonCodeService.class).set(code("RELATION_KIND", name), TestOwners.OWNER);
        var updated = s.bean(CommonCodeService.class).set(new CodeCommand("RELATION_KIND", name, "바뀜", "Changed",
                null, null, 26, null), TestOwners.OWNER);
        assertThat(updated.code().nameEn()).isEqualTo("Changed");
        assertThat(updated.code().createdBy().value()).isEqualTo("user:owner");
        assertThat(Arrays.stream(CommonCodeService.class.getMethods()).map(m -> m.getName().toLowerCase(Locale.ROOT)))
                .noneMatch(n -> n.contains("delete") || n.contains("remove") || n.contains("rename"));
        assertThat(Arrays.stream(CommonCodeRepository.class.getMethods()).map(m -> m.getName().toLowerCase(Locale.ROOT)))
                .noneMatch(n -> n.contains("delete") || n.contains("remove") || n.contains("rename"));
    }

    record Limit(String name, CodeCommand command, @Nullable Consumer<Throwable> expected) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static CodeCommand named(String code, String ko, String en, @Nullable String descriptionKo) {
        return new CodeCommand("RELATION_KIND", code, ko, en, descriptionKo, null, 40, null);
    }

    static Stream<Limit> limits() {
        Consumer<Throwable> noCode = refusal("code", ValidationReason.MUST_MATCH, CodeValue.FORMAT.pattern());
        return Stream.of(
                new Limit("name_ko empty", named("LIM_A", "", "x", null),
                        refusal("name_ko", ValidationReason.REQUIRED)),
                new Limit("name_ko 1", named("LIM_B", "k", "x", null), null),
                new Limit("name_ko 200", named("LIM_C", "k".repeat(200), "x", null), null),
                new Limit("name_ko 201", named("LIM_D", "k".repeat(201), "x", null),
                        refusal("name_ko", ValidationReason.MUST_BE_AT_MOST_CHARS, "200")),
                new Limit("name_en 201", named("LIM_G", "k", "x".repeat(201), null),
                        refusal("name_en", ValidationReason.MUST_BE_AT_MOST_CHARS, "200")),
                new Limit("description 500", named("LIM_E", "k", "x", "d".repeat(500)), null),
                new Limit("description 501", named("LIM_F", "k", "x", "d".repeat(501)),
                        refusal("description_ko", ValidationReason.MUST_BE_AT_MOST_CHARS, "500")),
                new Limit("code with leading digit", named("1LIM", "k", "x", null), noCode),
                new Limit("code of 32 chars", named("L".repeat(32), "k", "x", null), null),
                new Limit("code of 33 chars", named("L".repeat(33), "k", "x", null), noCode),
                new Limit("code with dash", named("LIM-G", "k", "x", null), noCode));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8151")
    @ParameterizedTest
    @MethodSource("limits")
    @DisplayName("SVC-CC-05: text and code limits")
    void cc05_limits(Limit limit, Scenario s) {
        Expect.ends(() -> s.bean(CommonCodeService.class).set(limit.command(), TestOwners.OWNER), limit.expected());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8152")
    @Test
    @DisplayName("SVC-CC-06: omitted English text falls back to Korean text")
    void cc06_englishFallback(Scenario s) {
        var result = s.bean(CommonCodeService.class).set(new CodeCommand("RELATION_KIND", "CC06_" + s.code(), "한글",
                null, "설명", null, 41, null), TestOwners.OWNER);
        assertThat(result.code().nameEn()).isEqualTo("한글");
        assertThat(result.code().descriptionEn()).isEqualTo("설명");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8153")
    @Test
    @DisplayName("SVC-CC-07: setting a code to what it already is does not bump the revision")
    void cc07_anUnchangedSetKeepsTheRevision(Scenario s) {
        String name = "CC07_" + s.code();
        s.bean(CommonCodeService.class).set(code("RELATION_KIND", name), TestOwners.OWNER);
        long before = revision(s);
        s.bean(CommonCodeService.class).set(code("RELATION_KIND", name), TestOwners.OWNER);
        assertThat(revision(s)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8154")
    @Test
    @DisplayName("SVC-CC-09: list is ordered by sort order and code and starts with seed")
    void cc09_ordering() {
        // a code is never deleted and other tests add codes to these groups: the seed is read in a database of its own
        LedgerTestRunners.withoutCategories(fresh -> {
            CommonCodeService codes = fresh.bean(CommonCodeService.class);
            List<CommonCode> severities = codes.list(CodeGroup.ISSUE_SEVERITY);
            assertThat(severities.stream().map(c -> c.code().value())).containsExactly("P1", "P2", "P3", "UNRATED");
            assertThat(severities.getLast().state()).isEqualTo(CodeState.INACTIVE);
            assertThat(codes.list(CodeGroup.RELATION_KIND).stream().map(c -> c.code().value()))
                    .startsWith("same_site", "caused_by", "blocks", "same_family", "same_work_unit", "regression_of");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8155")
    @Test
    @DisplayName("SVC-CC-10: with no category an issue cannot be created and message points at codes")
    void cc10_noCategories() {
        LedgerTestRunners.withoutCategories(fresh -> {
            Scenario s = new Scenario(fresh);
            var fields = s.issueFields("i");
            fields.remove("category");
            LedgerException e = Expect.failure(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                    s.create("issue", null, fields)), ValidationCode.CODE_REQUIRED);
            assertThat(e.details()).containsEntry("valid", List.of());
            assertThat(e.args()).containsExactly("issue.category", "", "ISSUE_CATEGORY");
        });
    }

    private static long auditRows(Scenario s, String subject) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = :subject")
                .param("subject", subject).query(Long.class).single();
    }

    private static long codeRows(Scenario s, String name) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code = ?").param(name).query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8157")
    @Test
    @DisplayName("SVC-CC-14 & SVC-CC-17 & SVC-CC-18 & SET-023: a set that lost the race is VERSION_CONFLICT, a seed with an invalid code adds nothing, addIfAbsent never overwrites, reactivation needs the confirmation")
    void cc11_to_16_concurrencyAndSeed(Scenario s) {
        CommonCodeService real = s.bean(CommonCodeService.class);
        String name = "CC11_" + s.code();
        String subject = "RELATION_KIND/" + name;
        real.set(code("RELATION_KIND", name), TestOwners.OWNER);
        CodeCommand winner = new CodeCommand("RELATION_KIND", name, "이긴 쪽", "Winner", null, null, 31, null);
        CodeCommand loser = new CodeCommand("RELATION_KIND", name, "진 쪽", "Loser", null, null, 32, null);
        AtomicBoolean raced = new AtomicBoolean();
        CommonCodeRepository racing = new CommonCodeRepository(s.ctx().jdbc()) {
            @Override
            public Optional<VersionedCode> findVersioned(CodeGroup group, CodeValue code) {
                Optional<VersionedCode> seen = super.findVersioned(group, code);
                if (raced.compareAndSet(false, true)) {
                    assertThat(Parallel.all(List.<Callable<CodeResult>>of(() -> real.set(winner, TestOwners.OWNER)))
                            .getFirst().failure()).isNull();
                }
                return seen;
            }
        };
        CommonCodeService service = TestBeans.assemble(CommonCodeService.class, List.of(racing,
                s.bean(CodeRevisionRepository.class), s.bean(OwnerAuditWriter.class), s.bean(LinkRepository.class),
                s.bean(ProjectAttrRepository.class)));
        long audit = auditRows(s, subject);
        LedgerException failure = Expect.failure(() -> s.ctx().tx(() -> service.set(loser, TestOwners.OWNER)),
                ConflictCode.VERSION_CONFLICT);
        assertThat(raced).isTrue();
        assertThat(failure.args()).containsExactly("common_code", subject, "0", "1");
        assertThat(auditRows(s, subject)).isEqualTo(audit + 1);

        // Seed rollback & idempotency
        String first = "CC14A_" + s.code();
        String second = "CC14B_" + s.code();
        long before = revision(s);
        List<CodeCommand> broken = List.of(named(first, "하나", "One", null), named(second, "둘", "Two", null),
                named("CC14C_" + s.code(), "", "Three", null));
        Expect.refused(() -> real.seed(broken, TestOwners.OWNER), "name_ko", ValidationReason.REQUIRED);
        assertThat(codeRows(s, first)).isZero();
        assertThat(revision(s)).isEqualTo(before);
        assertThat(real.seed(broken.subList(0, 2), TestOwners.OWNER)).isEqualTo(2);

        // SET-023 addIfAbsent never overwrites
        String seedName = "SEED_" + s.code();
        CodeCommand seed = new CodeCommand("ISSUE_CATEGORY", seedName, "시드", "Seed", "설명", "Description", 10,
                "ACTIVE");
        assertThat(real.addIfAbsent(seed, TestOwners.OWNER)).isPresent();
        real.set(new CodeCommand("ISSUE_CATEGORY", seedName, "내 이름", "My name", "내 설명", "My description", 77,
                "INACTIVE"), TestOwners.OWNER);
        assertThat(real.addIfAbsent(seed, TestOwners.OWNER)).isEmpty();
        CommonCode kept = s.bean(CommonCodeRepository.class).find(CodeGroup.ISSUE_CATEGORY, CodeValue.of(seedName))
                .orElseThrow();
        assertThat(kept.nameKo()).isEqualTo("내 이름");
        assertThat(kept.state()).isEqualTo(CodeState.INACTIVE);

        // Service enforces reactivation confirmation atomically inside CommonCodeService.set
        CodeCommand reactivate = new CodeCommand("ISSUE_CATEGORY", seedName, "내 이름", "My name", "내 설명",
                "My description", 77, "ACTIVE");
        Expect.refused(() -> real.set(reactivate, version(s, CodeGroup.ISSUE_CATEGORY, seedName), new Confirmations(false, false), TestOwners.OWNER), "confirm_reactivation",
                ValidationReason.REQUIRED);
        assertThat(real.set(reactivate, version(s, CodeGroup.ISSUE_CATEGORY, seedName), new Confirmations(true, false), TestOwners.OWNER).code().state()).isEqualTo(CodeState.ACTIVE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8158")
    @Test
    @DisplayName("Changing a declared operational attribute requires explicit confirmation with exact affected project count, records audit detail, does not block non-operational edits, and CodeScreens batches counts")
    void operationalAttributeChangeRequiresConfirmationAndCodeScreensBatchCounts(Scenario s) {
        CommonCodeService codes = s.bean(CommonCodeService.class);
        CodeScreens screens = s.bean(CodeScreens.class);
        ProjectAttributeService projectAttrs = s.bean(ProjectAttributeService.class);
        ProjectService projectService = s.bean(ProjectService.class);

        String kindCode = "op_" + s.code().toLowerCase(Locale.ROOT);
        String subject = "PROJECT_KIND/" + kindCode;
        // Creating a new code with an operational attribute does not require impact confirmation
        codes.set(new CodeCommand("PROJECT_KIND", kindCode, "운영 종류", "Operational kind", null, null, 55, "ACTIVE",
                null, List.of("Y", "note-1")), null, new Confirmations(false, false), TestOwners.OWNER);

        // Assign the new kind to two projects
        String secondId = s.projectId() + "b";
        String secondCode = s.code() + "B";
        projectService.add(new ProjectCommand(secondId, secondCode, "Second project"), TestOwners.OWNER);
        projectAttrs.set(s.projectId(), List.of(new ProjectAttrInput("kind", List.of(kindCode), null)), null,
                TestOwners.OWNER);
        projectAttrs.set(secondId, List.of(new ProjectAttrInput("kind", List.of(kindCode), null)), null,
                TestOwners.OWNER);

        // CodeScreens.page() exposes batched affected project counts and operational slot metadata
        Map<String, @Nullable Object> page = screens.page().attributes();
        assertThat(page.get("codeAffectedProjects")).isInstanceOfSatisfying(Map.class,
                map -> assertThat(map.get(subject)).isEqualTo(2L));
        assertThat(page.get("operationalGroups")).isInstanceOfSatisfying(java.util.Collection.class,
                groups -> assertThat(groups.contains("PROJECT_KIND")).isTrue());
        assertThat((String) page.get("operationalSlotsJson")).contains("PROJECT_KIND").contains("atrb01");

        // (a) Changing declared operational slot atrb01 WITHOUT confirmImpact is rejected and leaves DB/revision/audit untouched
        long revBefore = revision(s);
        long auditBefore = auditRows(s, subject);
        CodeCommand changeOperational = new CodeCommand("PROJECT_KIND", kindCode, "운영 종류", "Operational kind", null,
                null, 55, "ACTIVE", null, List.of("N", "note-1"));
        ValidationException refused = (ValidationException) Expect.failure(
                () -> codes.set(changeOperational, version(s, CodeGroup.PROJECT_KIND, kindCode), new Confirmations(false, false), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
        assertThat(refused.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.path()).isEqualTo("confirm_impact");
            assertThat(issue.reason()).isEqualTo(ValidationReason.REQUIRED);
            assertThat(issue.reasonArgs()).containsExactly("2");
        });
        assertThat(refused.details()).containsEntry("affectedProjects", List.of("2"));
        assertThat(s.bean(CommonCodeRepository.class).find(CodeGroup.PROJECT_KIND, CodeValue.of(kindCode))
                .orElseThrow().attributes().get(1)).isEqualTo("Y");
        assertThat(revision(s)).isEqualTo(revBefore);
        assertThat(auditRows(s, subject)).isEqualTo(auditBefore);

        // (b) Changing only non-attribute fields or undeclared slot atrb02 with confirmImpact=false succeeds without blocking
        CodeCommand nonOperational = new CodeCommand("PROJECT_KIND", kindCode, "운영 종류 수정", "Operational kind edited",
                "설명", "Desc", 56, "ACTIVE", null, List.of("Y", "note-2"));
        CodeResult nonOpResult = codes.set(nonOperational, version(s, CodeGroup.PROJECT_KIND, kindCode), new Confirmations(false, false), TestOwners.OWNER);
        assertThat(nonOpResult.code().nameEn()).isEqualTo("Operational kind edited");
        assertThat(nonOpResult.code().attributes().get(1)).isEqualTo("Y");
        assertThat(nonOpResult.code().attributes().get(2)).isEqualTo("note-2");

        // (c) Confirmed operational attribute change succeeds, bumps revision, and records affected_projects in CODE_SET audit
        long revBeforeConfirmed = revision(s);
        CodeCommand confirmedChange = new CodeCommand("PROJECT_KIND", kindCode, "운영 종류 수정", "Operational kind edited",
                "설명", "Desc", 56, "ACTIVE", null, List.of("N", "note-2"));
        CodeResult confirmed = codes.set(confirmedChange, version(s, CodeGroup.PROJECT_KIND, kindCode), new Confirmations(false, true), TestOwners.OWNER);
        assertThat(confirmed.code().attributes().get(1)).isEqualTo("N");
        assertThat(confirmed.revision()).isEqualTo(revBeforeConfirmed + 1);
        String latestDetail = s.ctx().jdbc()
                .sql("SELECT detail FROM owner_audit WHERE operation = 'CODE_SET' AND subject = :subject ORDER BY id DESC LIMIT 1")
                .param("subject", subject).query(String.class).single();
        assertThat(latestDetail).contains("attributes=atrb01").contains("affected_projects=2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9573")
    @Test
    @DisplayName("the token of a structural link cannot become a relation kind")
    void structuralLinkTokensAreReserved(Scenario s) {
        CommonCodeService codes = s.bean(CommonCodeService.class);
        for (LinkKind kind : LinkKind.values()) {
            if (kind != LinkKind.RELATION) {
                ValidationIssue issue = Expect.firstIssue(Expect.failure(() -> codes.set(code("RELATION_KIND", kind.token()),
                        TestOwners.OWNER), ValidationCode.VALIDATION_FAILED));
                assertThat(issue.path()).isEqualTo("code");
                assertThat(issue.reason()).isEqualTo(ValidationReason.RESERVED_LINK_TOKEN);
                assertThat(issue.reasonArgs()).containsExactly(kind.token());
            }
        }
    }

    private static Long version(Scenario s, CodeGroup group, String code) {
        return s.bean(CommonCodeRepository.class).findVersioned(group, CodeValue.of(code)).orElseThrow().version();
    }
}
