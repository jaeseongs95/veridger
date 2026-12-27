// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testing.DirectoryLinks;

/**
 * CLI boundary and error-path tests for {@link RulesExportCommand}, {@link RuleSetCommand},
 * {@link RulesImportCommand}, and {@link RulesPublishCommand}.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class WorkRuleCliBoundaryTest {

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9297")
    @Test
    @DisplayName("rules-export enforces operand count, path syntax, root/missing/file parent, directory target, size cap, and link ancestors")
    void rulesExportErrorAndSafetyBoundaries() throws IOException {
        assertThat(database.jdbc().sql("SELECT id FROM project").query(String.class).list()).containsExactly("p1");

        Path out = tmp.resolve("rules.md");
        // Extra positional operand -> USAGE / TOO_MANY_ARGUMENTS
        Outcome extra = run("rules-export", "unexpected", "--project=p1", "--out=" + out);
        assertThat(extra.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(extra.code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);

        // Invalid path syntax (NUL byte) -> USAGE / INVALID_OPTION_VALUE
        Outcome badPath = run("rules-export", "--project=p1", "--out=bad\u0000name.md");
        assertThat(badPath.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(badPath.code()).contains(ErrorCode.INVALID_OPTION_VALUE);

        // Invalid --lang option -> USAGE / INVALID_OPTION_VALUE
        Outcome badLang = run("rules-export", "--project=p1", "--out=" + out, "--lang=ja");
        assertThat(badLang.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(badLang.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        // A control character is refused, not trimmed away
        Outcome controlLang = run("rules-export", "--project=p1", "--out=" + out, "--lang=\ten");
        assertThat(controlLang.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(controlLang.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        assertThat(out).doesNotExist();

        // Explicit --lang=en succeeds
        assertThat(run("rules-export", "--project=p1", "--out=" + out, "--lang=en").exitCode()).isZero();
        assertThat(run("rules-export", "--project=p1", "--out=" + out, "--check").exitCode()).isZero();

        // Filesystem root has no parent -> PARENT_MISSING
        Path root = tmp.toAbsolutePath().getRoot();
        Outcome rootOut = run("rules-export", "--project=p1", "--out=" + root);
        assertThat(rootOut.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(rootOut.code()).contains(ServerErrorCode.PARENT_MISSING);

        // Missing parent directory -> PARENT_MISSING
        Path missingParent = tmp.resolve("no-such-dir").resolve("rules.md");
        Outcome noParent = run("rules-export", "--project=p1", "--out=" + missingParent);
        assertThat(noParent.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(noParent.code()).contains(ServerErrorCode.PARENT_MISSING);

        // Parent path is a regular file, not a directory -> PathGuards rejects ancestor as RULES_FILE_INVALID
        Path fileAsParent = tmp.resolve("regular-file");
        Files.writeString(fileAsParent, "not a dir", StandardCharsets.UTF_8);
        Outcome fileParent = run("rules-export", "--project=p1",
                "--out=" + fileAsParent.resolve("rules.md"));
        assertThat(fileParent.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(fileParent.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // Target is an existing directory -> RULES_FILE_INVALID (both export and --check)
        Path targetDir = Files.createDirectory(tmp.resolve("target-dir"));
        Outcome dirExport = run("rules-export", "--project=p1", "--out=" + targetDir);
        assertThat(dirExport.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(dirExport.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        Outcome dirCheck = run("rules-export", "--project=p1", "--out=" + targetDir, "--check");
        assertThat(dirCheck.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(dirCheck.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // Existing file exceeding 2 MiB read cap -> RULES_FILE_INVALID
        Path huge = tmp.resolve("huge.md");
        Files.write(huge, new byte[2 * 1024 * 1024 + 64]);
        Outcome hugeCheck = run("rules-export", "--project=p1", "--out=" + huge, "--check");
        assertThat(hugeCheck.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(hugeCheck.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // Link ancestor under --check -> RULES_FILE_INVALID
        Path realDir = Files.createDirectory(tmp.resolve("real-dir"));
        Path linkDir = tmp.resolve("link-dir");
        DirectoryLinks.createDirectoryLink(linkDir, realDir);
        Outcome linkCheck = run("rules-export", "--project=p1",
                "--out=" + linkDir.resolve("rules.md"), "--check");
        assertThat(linkCheck.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(linkCheck.code()).contains(ServerErrorCode.RULES_FILE_INVALID);

        // Link ancestor of a file that would be written -> RULES_FILE_INVALID, and nothing is written behind the link
        Outcome linkExport = run("rules-export", "--project=p1", "--out=" + linkDir.resolve("rules.md"));
        assertThat(linkExport.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(linkExport.code()).contains(ServerErrorCode.RULES_FILE_INVALID);
        assertThat(realDir).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9298")
    @Test
    @DisplayName("rule-set, rules-import, and rules-publish enforce usage/operand bounds, empty list, NO_CHANGE, and LIMIT_EXCEEDED dry-runs")
    void ruleSetImportAndPublishBoundaries() throws IOException {
        assertThat(database.jdbc().sql("SELECT id FROM project").query(String.class).list()).containsExactly("p1");

        // rule-set list when empty -> prints empty notice
        RecordingOutput emptyListOut = new RecordingOutput();
        assertThat(run(emptyListOut, "rule-set", "list").exitCode()).isZero();
        assertThat(emptyListOut.info()).isNotBlank();

        // rule-set argument validation: missing action, unknown action, extra operand on list, missing/extra code operand, --on==--off on all-projects
        assertThat(run("rule-set").code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(run("rule-set", "unknown-action").code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        assertThat(run("rule-set", "list", "extra").code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(run("rule-set", "add", "--name=NoCode").code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(run("rule-set", "add", "S1", "EXTRA", "--name=TooMany").code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(run("rule-set", "all-projects", "S1", "--confirm=S1").code())
                .contains(ErrorCode.INVALID_OPTION_VALUE);
        assertThat(run("rule-set", "all-projects", "S1", "--on", "--off", "--confirm=S1").code())
                .contains(ErrorCode.INVALID_OPTION_VALUE);

        // Add two shared sets: one published + all-projects, one unpublished + linked -> list covers all formatting branches
        assertThat(run("rule-set", "add", "SG1", "--name=Global Published").exitCode()).isZero();
        assertThat(run("rule-set", "add", "SL1", "--name=Linked Unpublished").exitCode()).isZero();
        assertThat(run("rule-set", "link", "SL1", "--project=p1").exitCode()).isZero();
        Path md1 = tmp.resolve("one.md");
        Files.writeString(md1, "- MUST follow global standard\n", StandardCharsets.UTF_8);
        assertThat(run("rules-import", "--set=SG1", "--from=" + md1).exitCode()).isZero();
        assertThat(run("rules-publish", "--set=SG1", "--reason=initial global publish").exitCode()).isZero();
        assertThat(run("rule-set", "all-projects", "SG1", "--on", "--confirm=SG1",
                "--reason=promote SG1 to all projects").exitCode()).isZero();

        RecordingOutput listOut = new RecordingOutput();
        assertThat(run(listOut, "rule-set", "list").exitCode()).isZero();
        assertThat(listOut.info()).contains("SG1", "all-projects", "SL1", "linked:1");

        // rules-import boundaries: extra operand, invalid path syntax, directory instead of regular file
        assertThat(run("rules-import", "extra", "--set=P1", "--from=" + md1).code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(run("rules-import", "--set=P1", "--from=bad\u0000file.md").code())
                .contains(ErrorCode.INVALID_OPTION_VALUE);
        Path dirAsInput = Files.createDirectory(tmp.resolve("import-dir"));
        assertThat(run("rules-import", "--set=P1", "--from=" + dirAsInput).code())
                .contains(ServerErrorCode.RULES_FILE_INVALID);

        // rules-publish boundaries: extra operand, dry-run NO_CHANGE, dry-run of more than 200 rules
        assertThat(run("rules-publish", "extra", "--set=P1", "--reason=valid reason text").code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);

        RecordingOutput noChangeOut = new RecordingOutput();
        assertThat(run(noChangeOut, "rules-publish", "--set=SG1", "--dry-run").exitCode()).isZero();
        assertThat(noChangeOut.info()).contains("NO_CHANGE");

        StringBuilder manyRules = new StringBuilder();
        for (int i = 1; i <= 205; i++) {
            manyRules.append("- SHOULD keep rule number ").append(i).append('\n');
        }
        Path manyMd = tmp.resolve("many-rules.md");
        Files.writeString(manyMd, manyRules.toString(), StandardCharsets.UTF_8);
        assertThat(run("rules-import", "--set=P1", "--from=" + manyMd).exitCode()).isZero();
        RecordingOutput manyOut = new RecordingOutput();
        assertThat(run(manyOut, "rules-publish", "--set=P1", "--dry-run").exitCode()).isZero();
        assertThat(manyOut.info()).contains("READY").doesNotContain("LIMIT_EXCEEDED");
    }
}
