// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentCheck;
import org.veridger.application.attachment.AttachmentMaintenanceService;
import org.veridger.application.attachment.AttachmentMaintenanceService.StoredEntry;
import org.veridger.application.attachment.AttachmentMaintenanceService.StoredPage;
import org.veridger.application.support.EmptiedAttachmentContext;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.Scenario;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (SQL candidate 14): the attachment check reads the bundles in keyset pages by id and not every row of three tables at once.
 * Every bundle there is is one of the 2,300 that a test inserts: more than two pages of the check (1,000 bundles per page). The
 * bundles have no file on disk, so the check reports them: {@code missing} (a file and a copy row, or a file without a copy) and
 * {@code damaged} (a bundle without a file row), and the report lists them as it always did, by the creation time of the bundle and
 * then by id (the ids and the creation times run in opposite directions here).
 */
@VeridgerKind("INT")
@EmptiedAttachmentContext
class AttachmentCheckPagingTest {

    private static final int BUNDLES = 2300;
    /** Two pages of 7 and a part of one, so that a page ends after each of the three kinds of bundles. */
    private static final int WALKED = 16;
    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final AuthorId AUTHOR = AuthorId.of("claude:paging-test");
    private static final Sha256 SHA = Sha256.of("a".repeat(64));

    private static String id(int i) {
        return String.format("eeeeeeee-0000-0000-0000-%012d", i);
    }

    /** Inserts the bundles. Bundle i: no file row when i % 3 is 0, a file and no copy when 1, a file and a copy (the second one rekeyed) when 2. */
    private static void insertBundles(LedgerAppContext ctx) {
        ctx.tx(() -> {
            String bundles = " FROM (SELECT i, 'eeeeeeee-0000-0000-0000-' || lpad(CAST(i AS TEXT), 12, '0') AS id "
                    + "FROM generate_series(0, :last) AS i) AS b ";
            write(ctx, "INSERT INTO attachment (id, created_by, created_at) SELECT id, :author, "
                    + "CAST(:start AS TIMESTAMP) + make_interval(secs => :last + 1 - i)" + bundles);
            write(ctx, "INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) "
                    + "SELECT id, 0, 'a.txt', 'text/plain', 10, :sha" + bundles + "WHERE i % 3 <> 0");
            return write(ctx, "INSERT INTO attachment_storage (attachment_id, seq, rev, storage_key, key_id, created_at) "
                    + "SELECT id, 0, rev, CASE rev WHEN 0 THEN 'e' ELSE 'f' END || lpad(to_hex(i), 31, '0'), "
                    + "CASE rev WHEN 0 THEN 'k1' ELSE 'k2' END, CAST(:start AS TIMESTAMP)" + bundles
                    + "CROSS JOIN generate_series(0, 1) AS rev WHERE i % 3 = 2");
        });
    }

    private static int write(LedgerAppContext ctx, String sql) {
        return ctx.jdbc().sql(sql).param("last", BUNDLES - 1).param("author", AUTHOR.value()).param("sha", SHA.hex())
                .param("start", UtcTime.toDb(T0)).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8011")
    @Test
    @DisplayName("a walk by pages of any size over the last bundles gives the same entries as one page, the current copy is the highest revision, a bundle without a file row has one entry without file and copy")
    void pagesOfAnySizeGiveTheSameEntries(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        insertBundles(ctx);
        AttachmentMaintenanceService maintenance = s.bean(AttachmentMaintenanceService.class);

        List<String> whole = walk(maintenance, WALKED + 1);
        assertThat(whole).hasSize(WALKED);
        for (int pageSize : new int[] {1, 7}) {
            assertThat(walk(maintenance, pageSize)).as("pages of %d", pageSize).isEqualTo(whole);
        }
        StoredPage first = maintenance.storedEntriesAfter("", 3);
        assertThat(first.attachments()).isEqualTo(3);
        assertThat(first.lastId()).isEqualTo(id(2));
        assertThat(first.entries()).hasSize(3);
        assertThat(first.entries().get(0)).satisfies(entry -> {
            assertThat(entry.file()).as("bundle 0 has no file row").isNull();
            assertThat(entry.current()).isNull();
        });
        assertThat(first.entries().get(1).file()).isNotNull();
        assertThat(first.entries().get(1).current()).as("bundle 1 has a file and no copy").isNull();
        assertThat(Objects.requireNonNull(first.entries().get(2).current()).rev()).as("bundle 2: the highest revision is the current copy").isEqualTo(1);
        StoredPage end = maintenance.storedEntriesAfter(id(BUNDLES - 1), 10);
        assertThat(end.entries()).as("past the last id the walk is over").isEmpty();
        assertThat(end.lastId()).isEqualTo(id(BUNDLES - 1));
    }

    /** The entries of the last {@link #WALKED} bundles, read by pages. */
    private static List<String> walk(AttachmentMaintenanceService maintenance, int pageSize) {
        List<String> seen = new ArrayList<>();
        String after = id(BUNDLES - WALKED - 1);
        for (StoredPage page = maintenance.storedEntriesAfter(after, pageSize); !page.entries().isEmpty();
                page = maintenance.storedEntriesAfter(after, pageSize)) {
            for (StoredEntry entry : page.entries()) {
                seen.add(entry.attachment().id() + "/" + (entry.file() == null ? "-" : entry.file().seq()) + "/"
                        + (entry.current() == null ? "-" : entry.current().rev()));
            }
            after = page.lastId();
        }
        return seen;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8012")
    @Test
    @DisplayName("the check over more than two pages counts every bundle once and lists missing and damaged bundles by creation time, then id")
    void theCheckListsEveryBundleInCreationOrder(Scenario s) {
        insertBundles(s.ctx());

        AttachmentCheck.Report report = s.bean(AttachmentCheck.class).run(false);

        assertThat(report.attachments()).isEqualTo(BUNDLES);
        List<String> expectedDamaged = bundlesWhere(i -> i % 3 == 0);
        List<String> expectedMissing = bundlesWhere(i -> i % 3 != 0);
        assertThat(report.damaged()).as("no file row: damaged, newest id first because it is the oldest bundle")
                .containsExactlyElementsOf(expectedDamaged);
        assertThat(report.missing()).containsExactlyElementsOf(expectedMissing);
        assertThat(report.missing()).doesNotContainAnyElementsOf(report.damaged());
        assertThat(report.clean()).isFalse();
    }

    /** The ids of the bundles that match, oldest bundle first: the creation time falls as the number rises. */
    private static List<String> bundlesWhere(java.util.function.IntPredicate match) {
        return java.util.stream.IntStream.range(0, BUNDLES).filter(match).boxed()
                .sorted(Comparator.comparing((Integer i) -> T0.plusSeconds(BUNDLES - i)).thenComparing(AttachmentCheckPagingTest::id))
                .map(AttachmentCheckPagingTest::id)
                .toList();
    }
}
