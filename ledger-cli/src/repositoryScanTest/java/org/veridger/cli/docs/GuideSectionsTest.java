// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Parts of the guides and of the 2.0.0 note that describe the first
 * setup, the retirement of 1.x and the attachments. The facts (commands, settings, tools) are code and are required in both
 * languages; the sentences are read in the language of the document. The rows name the READMEs; the READMEs are short now and
 * the text lives in the guides of {@code docs/} ({@link Language#guide()}).
 */
class GuideSectionsTest {

    private static final String NOTE = "docs/release-notes/2.0.0.md";
    private static final Pattern CODE_SPAN = Pattern.compile("`([^`\\n]+)`");

    private static Markdown note(Language language) {
        return Markdown.of(Repository.read(NOTE)).part(language.partHeading());
    }

    private static String suffix(Language language) {
        return language == Language.KO ? ".ko.md" : ".md";
    }

    /** The lines of the fenced code blocks of a text, stripped. */
    private static List<String> fencedLines(Markdown markdown) {
        return markdown.fences().stream().flatMap(List::stream).map(String::strip).toList();
    }

    /** The prose below a level-3 heading of a file. */
    private static String section(String file, String heading) {
        return Markdown.of(Repository.read(file)).subsections().stream().filter(s -> s.heading().equals(heading))
                .map(s -> String.join("\n", s.body())).findFirst()
                .orElseThrow(() -> new AssertionError(file + " has no section " + heading));
    }

    private static List<String> spans(String text) {
        List<String> spans = new ArrayList<>();
        Matcher matcher = CODE_SPAN.matcher(text);
        while (matcher.find()) {
            spans.add(matcher.group(1));
        }
        return spans;
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("SET-060: the first setup of the installation guide and the 2.0.0 note describe setup, the seed, the operator step for the usage privilege, exit code 3 and the install defaults with the same commands in both languages, and the architecture guide names the module ledger-seed; the License section of the README names the three license files")
    void set060_theFirstSetupIsTold(Language language) {
        boolean english = language == Language.EN;
        String installation = section("docs/installation" + suffix(language), english ? "First setup" : "첫 설정");
        String architecture = Repository.read("docs/architecture" + suffix(language));
        String note = note(language).text();
        String[] commonCode = { "setup", "src/seed/issue-categories.tsv", "install-default <name>", "instance-name", "mcp-port", "admin-port", "3" };

        // the commands and the bundle, as code spans, are the same in both languages
        assertThat(spans(installation)).contains(commonCode).contains("migrate", "code-set", "render-deploy", "prepare-host")
                .doesNotContain("ledger-seed.mv.db");
        assertThat(spans(note)).contains(commonCode).contains("ledger-seed");
        assertThat(spans(architecture)).contains("ledger-seed");
        // the operator step for the privilege to use the schema, and the exit code that stops the command
        assertThat(installation).contains(english ? "exit code `3`" : "종료 코드 `3`");
        assertThat(note).contains(english ? "exit code `3`" : "종료 코드 `3`");
        // the steps tell the privilege as a statement of the database system: no vendor product is named in them
        String steps = installation.substring(installation.indexOf("`setup ["));
        assertThat(steps).doesNotContainPattern(
                "(?i)\\b(PostgreSQL|Postgres|MySQL|MariaDB|Oracle|SQL Server|DB2|SQLite|Derby|HSQLDB)\\b");
        // the License section keeps its three files
        String license = Markdown.of(Repository.read(language.readmeFile())).part(english ? "License" : "라이선스").text();
        assertThat(license).contains("(LICENSE)").contains("ADDITIONAL-TERMS").contains("THIRD_PARTY_NOTICES");
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("RET-017: the migration guide and the 2.0.0 note say that retire-1x of ledger-migrate-1x removes the triggers, views, tables, functions, sequences, the schema and the roles of 1.x, keep the 1.x data as the way back until 2.0 is accepted, back up with pg_dump and test the restore first, run without options then with --confirm and --backup-tested, that the command cannot check the backup, and name ledger.import.source.roles")
    void ret017_theRetirementIsTold(Language language) {
        boolean english = language == Language.EN;
        Markdown guide = Markdown.of(Repository.read("docs/migration" + suffix(language)));
        Markdown note = note(language);

        for (Markdown text : List.of(guide, note)) {
            String all = text.text();
            assertThat(all).contains("retire-1x", "pg_dump", "--backup-tested", "ledger.import.source.roles", "SKIPPED",
                    "ledger-migrate-1x");
            assertThat(all).contains(english ? "triggers, views, tables, functions, sequences and the schema"
                    : "트리거, 뷰, 표, 함수, 시퀀스, 스키마");
            assertThat(all).contains(english ? "changes nothing" : "아무것도 바꾸지 않습니다");
            assertThat(all).contains(english ? "cannot check" : "확인할 수 없");
            assertThat(all).contains(english ? "nothing deletes them before" : "어느 것도 그 전에 삭제하지 않습니다");
            // first without options, then with the digest of the list and the statement about the backup
            List<String> commands = fencedLines(text).stream().filter(line -> line.contains("retire-1x")).toList();
            assertThat(commands).hasSize(2);
            assertThat(commands.get(0)).doesNotContain("--confirm");
            assertThat(commands.get(1)).contains("--confirm=<sha256>", "--backup-tested");
        }
        assertThat(guide.text()).contains(english ? "test the restore" : "복원을 시험").contains("<unit>.1x-backup");
        assertThat(note.text()).contains(english ? "test its restore" : "복원을 시험");
        // the command table names the command and its options, the settings table names the key of the roles
        assertThat(guide.lines())
                .anyMatch(line -> line.startsWith("| `retire-1x` | `retire-1x [--confirm=<sha256> --backup-tested]` |"));
        assertThat(guide.lines()).anyMatch(line -> line.startsWith("| `ledger.import.source.roles` | `retire-1x` |"));
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("ATA-024: the guides and the 2.0.0 note state the five attachment tools, the eleven attachment settings, key rotation with attachments-key-create and attachments-rekey, that the guides back up the key directory apart from the attachment directory and the database (the 2.0.0 note keeps the advice of its release), and attachments-check after a restore")
    void ata024_theAttachmentsAreTold(Language language) {
        boolean english = language == Language.EN;
        String guide = language.guide().text();
        String note = note(language).text();
        List<String> tools = List.of("artifact_begin", "artifact_chunk", "artifact_finish", "artifact_status", "artifact_read");
        List<String> settings = List.of("ledger.attachments.directory", "ledger.attachments.key-directory",
                "ledger.attachments.active-key-id", "ledger.attachments.max-file-bytes",
                "ledger.attachments.staging-budget-bytes", "ledger.attachments.attachment-budget-bytes",
                "ledger.attachments.max-open-per-owner", "ledger.attachments.disk-margin-bytes",
                "ledger.attachments.upload-ttl", "ledger.attachments.orphan-grace", "ledger.attachments.reaper-interval");
        // the note writes the first setting with its whole key (ledger.attachments.directory) and the ten others by the part
        // after the prefix; "directory" is therefore no span of its own, the whole key of the first setting is checked below
        List<String> shortSettings = List.of("key-directory", "active-key-id", "max-file-bytes",
                "staging-budget-bytes", "attachment-budget-bytes", "max-open-per-owner", "disk-margin-bytes", "upload-ttl",
                "orphan-grace", "reaper-interval");

        assertThat(spans(guide)).contains(tools.toArray(String[]::new)).contains("attachments-key-create", "attachments-rekey");
        // the settings with their defaults: each key is one row of the configuration table
        for (String key : settings) {
            assertThat(guide.lines().filter(line -> line.startsWith("| `" + key + "` |")).toList()).as(key).hasSize(1);
        }
        for (String fragment : List.of("64MB", "512MB", "10GB", "10m", "24h", "1m")) {
            assertThat(guide).contains(fragment);
        }
        // rotation, the key backup kept apart from the data backup, and the check after a restore
        assertThat(guide).contains(english ? "To rotate: `ledger-cli attachments-key-create`" : "교체는 `l");
        assertThat(guide).contains(english
                ? "Back up the attachment directory with the database, and the key directory separately"
                : "첨부 폴더는 데이터베이스와 함께 백업하고, 키 폴더는 별도의 접근 통제를 갖춘 다른 매체에 따로 백업하며 같은 백업에 넣지 않습니다");
        assertThat(guide).contains(english ? "`ledger-cli attachments-check`: it has to report no missing" : "복원 뒤 `ledger-cli attachments-check`를 실행하면");

        assertThat(spans(note)).contains(tools.toArray(String[]::new)).contains(shortSettings.toArray(String[]::new))
                .contains("ledger.attachments.directory", "attachments-check", "attachments-rekey", "attachments-key-create");
        assertThat(note).contains(english ? "The five tools" : "도구 다섯 개").contains(english ? "The eleven settings" : "설정 열한 개");
        assertThat(note).contains(english
                ? "Back up the attachment directory, the key directory and the database together and run `attachments-check` after a restore"
                : "첨부 폴더, 키 폴더, 데이터베이스를 함께 백업하고 복원한 뒤 `attachments-check`를 실행합니다");
    }
}
