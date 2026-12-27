// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.domain.workrule.ExportLanguage;
import org.veridger.domain.workrule.WorkRuleCanonical;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testing.DirectoryLinks;

/**
 * End-to-end CLI tests for {@code rules-import}, {@code rules-publish}, {@code rules-export} ({@code --check}),
 * and {@code rule-set} against a real migrated PostgreSQL schema.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class WorkRulesCommandsTest {

    private static final String USER = "alice";

    @TempDir
    Path tmp;

    private TestLedgerDatabase database;
    /** Started with the project that every test works on; the test runs its lines in it. */
    private OpenCli program;

    @BeforeEach
    void open(Cli cli) {
        database = TestLedgerDatabase.migrated();
        program = cli.withDatabase(database.dataSource()).asProcessUser(USER)
                .open(tmp.resolve("secrets"), null, new RecordingOutput(), "project-add", "p1", "P1", "Project One");
    }

    @AfterEach
    void close() {
        program.close();
        database.close();
    }

    private Outcome run(RecordingOutput output, String... args) {
        return program.run(output, args);
    }

    private Outcome run(String... args) {
        return run(new RecordingOutput(), args);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9299")
    @Test
    @DisplayName("Work rules CLI import, dry-run, publish (delegated=0, revive), deterministic export, --check exit 0/3, lang detection, NOFOLLOW and foreign-file guard")
    void importPublishExportCheckAndSafetyGuards() throws IOException {
        assertThat(database.jdbc().sql("SELECT id FROM project").query(String.class).list()).containsExactly("p1");

        // AC4: rules-import creates ADD drafts (origin NULL, draft_rev bumped, rules_rev still 0)
        Path sourceMd = tmp.resolve("guide.md");
        Files.writeString(sourceMd,
                "# Security\n- MUST never log secrets.\n# Quality\n1. SHOULD add boundary tests.\n",
                StandardCharsets.UTF_8);

        RecordingOutput dryImportOut = new RecordingOutput();
        assertThat(run(dryImportOut, "rules-import", "--set=P1", "--from=" + sourceMd, "--dry-run").exitCode())
                .isZero();
        assertThat(database.jdbc().sql("SELECT rule_id FROM work_rule_draft WHERE set_code = 'P1'")
                .query().listOfRows()).isEmpty();

        RecordingOutput importOut = new RecordingOutput();
        assertThat(run(importOut, "rules-import", "--set=P1", "--from=" + sourceMd).exitCode()).isZero();
        List<Map<String, @Nullable Object>> drafts = database.jdbc().sql(
                "SELECT rule_id, set_code, action, level, origin_author, origin_proposal_id FROM work_rule_draft "
                        + "WHERE set_code = 'P1' ORDER BY sort_order").query().listOfRows();
        assertThat(drafts).hasSize(2);
        assertThat(drafts).allSatisfy(row -> {
            assertThat(row.get("set_code")).isEqualTo("P1");
            assertThat(row.get("action")).isEqualTo("ADD");
            assertThat(row.get("origin_author")).isNull();
            assertThat(row.get("origin_proposal_id")).isNull();
        });
        assertThat(database.jdbc().sql("SELECT draft_rev FROM work_rule_set WHERE set_code = 'P1'")
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(database.jdbc().sql("SELECT rev_no FROM project_rules_head WHERE project_id = 'p1'")
                .query(Long.class).single()).isZero();

        // AC4: >256 KiB and invalid UTF-8 rejected
        Path tooLarge = tmp.resolve("large.md");
        byte[] big = new byte[WorkRuleDraftService.MAX_IMPORT_BYTES + 1];
        Arrays.fill(big, (byte) 'a');
        Files.write(tooLarge, big);
        Outcome largeRes = run("rules-import", "--set=P1", "--from=" + tooLarge);
        assertThat(largeRes.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(largeRes.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        Path badUtf8 = tmp.resolve("bad-utf8.md");
        Files.write(badUtf8, new byte[] { (byte) 0xFF, (byte) 0xFE, (byte) 0x80 });
        Outcome utf8Res = run("rules-import", "--set=P1", "--from=" + badUtf8);
        assertThat(utf8Res.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(utf8Res.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // AC7: rules-publish --dry-run commits nothing; real publish commits rev 1 with delegated=0 and owner actor (AC8)
        assertThat(run("rules-publish", "--set=P1", "--dry-run").exitCode()).isZero();
        assertThat(database.jdbc().sql("SELECT rev_no FROM work_rule_rev WHERE set_code = 'P1'")
                .query().listOfRows()).isEmpty();

        Outcome pub1 = run("rules-publish", "--set=P1", "--reason=Initial publish from CLI");
        assertThat(pub1.exitCode()).isZero();
        Map<String, @Nullable Object> rev1 = database.jdbc().sql(
                "SELECT rev_no, published_by, delegated FROM work_rule_rev WHERE set_code = 'P1'").query().singleRow();
        assertThat(((Number) Objects.requireNonNull(rev1.get("rev_no"))).longValue()).isEqualTo(1L);
        assertThat(rev1.get("published_by")).isEqualTo("cli:" + USER);
        assertThat(((Number) Objects.requireNonNull(rev1.get("delegated"))).intValue()).isZero();

        // AC1/AC2: rules-export produces identical bytes on repeat and matches WorkRuleMarkdown renderer byte-for-byte
        Path exportedEn = tmp.resolve("RULES_EN.md");
        Outcome exp1 = run("rules-export", "--project=p1", "--out=" + exportedEn);
        assertThat(exp1.exitCode()).isZero();
        byte[] bytes1 = Files.readAllBytes(exportedEn);
        assertThat(WorkRuleMarkdown.hasHeader(bytes1)).isTrue();
        Map<String, @Nullable Object> head1 = database.jdbc().sql(
                "SELECT rev_no, sha256 FROM project_rules_head WHERE project_id = 'p1'").query().singleRow();
        List<Map<String, @Nullable Object>> verRows = database.jdbc().sql(
                "SELECT v.rule_id, r.set_code, v.ver_no, v.level, v.role, v.kind_code, v.sort_order, v.title, v.body "
                        + "FROM work_rule_ver v JOIN work_rule r ON r.rule_id = v.rule_id ORDER BY v.sort_order, v.rule_id")
                .query().listOfRows();
        List<WorkRuleMarkdown.RuleRow> mdRows = verRows.stream()
                .map(vr -> new WorkRuleMarkdown.RuleRow(
                        Objects.requireNonNull((String) vr.get("rule_id")),
                        Objects.requireNonNull((String) vr.get("set_code")),
                        ((Number) Objects.requireNonNull(vr.get("ver_no"))).longValue(),
                        WorkRuleLevel.valueOf(Objects.requireNonNull((String) vr.get("level"))),
                        List.of(WorkRulePhase.GENERAL),
                        WorkRuleRole.valueOf(Objects.requireNonNull((String) vr.get("role"))),
                        Objects.requireNonNull((String) vr.get("kind_code")),
                        ((Number) Objects.requireNonNull(vr.get("sort_order"))).intValue(),
                        Objects.requireNonNull((String) vr.get("title")),
                        Objects.requireNonNull((String) vr.get("body")),
                        null, null, null))
                .toList();
        String headSha = Objects.requireNonNull((String) head1.get("sha256"));
        byte[] directBytes = WorkRuleMarkdown.renderBytes(new WorkRuleMarkdown.Snapshot("p1",
                ((Number) Objects.requireNonNull(head1.get("rev_no"))).longValue(), headSha,
                List.of(new WorkRuleCanonical.SetEntry("P1", 1L, headSha)), mdRows),
                ExportLanguage.EN);
        assertThat(bytes1).isEqualTo(directBytes);

        assertThat(run("rules-export", "--project=p1", "--out=" + exportedEn).exitCode()).isZero();
        assertThat(Files.readAllBytes(exportedEn)).isEqualTo(bytes1);

        // --check passes (exit 0)
        assertThat(run("rules-export", "--project=p1", "--out=" + exportedEn, "--check").exitCode()).isZero();

        // AC2: --lang=ko export checked without --lang reads header lang=ko and exits 0
        Path exportedKo = tmp.resolve("RULES_KO.md");
        assertThat(run("rules-export", "--project=p1", "--out=" + exportedKo, "--lang=ko").exitCode()).isZero();
        assertThat(run("rules-export", "--project=p1", "--out=" + exportedKo, "--check").exitCode()).isZero();

        String originalEn = Files.readString(exportedEn, StandardCharsets.UTF_8);
        // With an intact header, --check fails with exit 3 (OPERATOR_STEP) for one changed character of a body, and for bodies
        // that are no block quotes: that is not the current form of the export, though the texts are the same
        for (String changed : List.of(originalEn.replace("never log secrets", "never log secretz"),
                originalEn.replace("\n> ", "\n"))) {
            assertThat(changed).isNotEqualTo(originalEn);
            Files.writeString(exportedEn, changed, StandardCharsets.UTF_8);
            Outcome drift = run("rules-export", "--project=p1", "--out=" + exportedEn, "--check");
            assertThat(drift.exitCode()).isEqualTo(ExitStatus.OPERATOR_STEP.code());
            assertThat(drift.code()).contains(ServerErrorCode.RULES_EXPORT_DRIFT);
        }

        // Missing file fails --check with exit 3
        Outcome driftMissing = run("rules-export", "--project=p1",
                "--out=" + tmp.resolve("missing.md"), "--check");
        assertThat(driftMissing.exitCode()).isEqualTo(ExitStatus.OPERATOR_STEP.code());

        // AC3: foreign file without header refused without --force, allowed with --force
        Path foreign = tmp.resolve("custom.md");
        Files.writeString(foreign, "# Hand-written instructions\n", StandardCharsets.UTF_8);
        Outcome foreignRefused = run("rules-export", "--project=p1", "--out=" + foreign);
        assertThat(foreignRefused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(foreignRefused.code()).contains(ServerErrorCode.RULES_EXPORT_FOREIGN_FILE);
        assertThat(run("rules-export", "--project=p1", "--out=" + foreign, "--force").exitCode()).isZero();

        // AC3: directory link / junction ancestor refused on both export and import
        Path realDir = Files.createDirectories(tmp.resolve("real-dir"));
        Path linkDir = tmp.resolve("link-dir");
        DirectoryLinks.createDirectoryLink(linkDir, realDir);
        Outcome exportLink = run("rules-export", "--project=p1", "--out=" + linkDir.resolve("out.md"));
        assertThat(exportLink.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(exportLink.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        Path realImportFile = realDir.resolve("in.md");
        Files.writeString(realImportFile, "- MUST test link guard.\n", StandardCharsets.UTF_8);
        Outcome importLink = run("rules-import", "--set=P1", "--from=" + linkDir.resolve("in.md"));
        assertThat(importLink.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(importLink.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // AC8 & AC1: retire then revive rule via CHANGE draft -> new ver_no, and previous export now fails --check (exit 3)
        String firstRuleId = Objects.requireNonNull((String) drafts.getFirst().get("rule_id"));
        database.jdbc().sql("INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                + "sort_order, title, body, phases, version) VALUES (?, 'P1', ?, 'RETIRE', 'MUST', 'ALL', 'SECURITY', "
                + "10, 't', 'b', 'GENERAL', 0)").params(firstRuleId, firstRuleId).update();
        database.jdbc().sql("UPDATE work_rule_set SET draft_rev = draft_rev + 1 WHERE set_code = 'P1'").update();
        assertThat(run("rules-publish", "--set=P1", "--reason=Retire first rule").exitCode()).isZero();

        database.jdbc().sql("INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                + "sort_order, title, body, phases, version) VALUES (?, 'P1', ?, 'CHANGE', 'MUST', 'ALL', 'SECURITY', "
                + "10, 'Revived rule', 'Revived body', 'GENERAL', 0)").params(firstRuleId, firstRuleId).update();
        database.jdbc().sql("UPDATE work_rule_set SET draft_rev = draft_rev + 1 WHERE set_code = 'P1'").update();
        assertThat(run("rules-publish", "--set=P1", "--reason=Revive retired rule").exitCode()).isZero();

        Map<String, @Nullable Object> revived = database.jdbc().sql(
                "SELECT ver_no, state FROM work_rule WHERE rule_id = ?").param(firstRuleId).query().singleRow();
        assertThat(((Number) Objects.requireNonNull(revived.get("ver_no"))).longValue()).isEqualTo(2L);
        assertThat(revived.get("state")).isEqualTo("ACTIVE");

        Outcome staleKo = run("rules-export", "--project=p1", "--out=" + exportedKo, "--check");
        assertThat(staleKo.exitCode()).isEqualTo(ExitStatus.OPERATOR_STEP.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9300")
    @Test
    @DisplayName("Shared rule-set lifecycle and --confirm guard for all-projects toggle and global publish")
    void sharedRuleSetAndConfirmGuard() throws IOException {
        assertThat(database.jdbc().sql("SELECT id FROM project").query(String.class).list()).containsExactly("p1");
        assertThat(run("project-add", "p2", "P2", "Project Two").exitCode()).isZero();

        assertThat(run("rule-set", "add", "CORP", "--name=Corporate Policy").exitCode()).isZero();
        assertThat(run("rule-set", "rename", "CORP", "--name=Corporate Standards").exitCode()).isZero();
        RecordingOutput listOut = new RecordingOutput();
        assertThat(run(listOut, "rule-set", "list").exitCode()).isZero();
        assertThat(listOut.info()).contains("CORP").contains("Corporate Standards");

        assertThat(run("rule-set", "link", "CORP", "--project=p1", "--order=10").exitCode()).isZero();
        assertThat(run("rule-set", "unlink", "CORP", "--project=p1").exitCode()).isZero();

        // all-projects without --confirm or with wrong --confirm is refused (USAGE)
        Outcome noConfirm = run("rule-set", "all-projects", "CORP", "--on");
        assertThat(noConfirm.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(noConfirm.code()).contains(ServerErrorCode.RULES_CONFIRM_REQUIRED);

        Outcome wrongConfirm = run("rule-set", "all-projects", "CORP", "--on", "--confirm=OTHER");
        assertThat(wrongConfirm.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(wrongConfirm.code()).contains(ServerErrorCode.RULES_CONFIRM_REQUIRED);

        // Matching --confirm succeeds
        assertThat(run("rule-set", "all-projects", "CORP", "--on", "--confirm=CORP",
                "--reason=Apply corporate standards globally").exitCode()).isZero();

        // Import rule into global set CORP; publish without --confirm refused, with --confirm=CORP succeeds
        Path corpMd = tmp.resolve("corp.md");
        Files.writeString(corpMd, "# Process\n- MUST follow global standard.\n", StandardCharsets.UTF_8);
        assertThat(run("rules-import", "--set=CORP", "--from=" + corpMd).exitCode()).isZero();

        Outcome globalNoConfirm = run("rules-publish", "--set=CORP", "--reason=Global publish");
        assertThat(globalNoConfirm.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(globalNoConfirm.code()).contains(ServerErrorCode.RULES_CONFIRM_REQUIRED);

        assertThat(run("rules-publish", "--set=CORP", "--reason=Global publish", "--confirm=CORP").exitCode())
                .isZero();

        // Both p1 and p2 advanced to rules_rev=1
        List<Map<String, @Nullable Object>> heads = database.jdbc()
                .sql("SELECT project_id, rev_no FROM project_rules_head ORDER BY project_id").query().listOfRows();
        assertThat(heads).hasSize(2);
        assertThat(heads).allSatisfy(h -> assertThat(((Number) Objects.requireNonNull(h.get("rev_no"))).longValue()).isEqualTo(1L));

        // owner_audit recorded the operations under cli:alice
        List<Map<String, @Nullable Object>> audits = database.jdbc().sql(
                "SELECT actor, operation, subject FROM owner_audit WHERE subject = 'CORP' OR subject LIKE '%CORP%' ORDER BY id")
                .query().listOfRows();
        assertThat(audits).extracting(r -> r.get("operation"))
                .contains("RULE_SET_EDIT", "RULE_SET_LINK", "RULE_PUBLISH");
        assertThat(audits).allSatisfy(r -> assertThat(r.get("actor")).isEqualTo("cli:" + USER));

        // Disable all-projects then retire set
        assertThat(run("rule-set", "all-projects", "CORP", "--off", "--confirm=CORP",
                "--reason=Disable global").exitCode()).isZero();
        assertThat(run("rule-set", "retire", "CORP").exitCode()).isZero();
    }
}
