// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.application.write.TestIngestReaper;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.TestSyncFlow;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.testing.TestOwners;

/**
 * A manifest that comes as a file over HTTP: staging it with {@code upload} of {@code ledger_test_sync}, receiving its chunks
 * under the grant {@code test_sync}, syncing the plan from it with {@code ingest_id}, a manifest that is refused, and one left
 * past its time. Every test uses an author of its own, because the limit of staged files of an author counts in every project
 * of the context.
 */
@AttachmentContext
class TestManifestIngestTest {

    private static final String MILESTONE = "15.1.0";
    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"acme-discovery\"}\n";

    private static void enable(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.ensureMilestone(MILESTONE);
    }

    private static String testCase(String key) {
        return "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"" + key
                + "\",\"title\":\"" + key + "\",\"purpose\":\"Verify " + key + "\",\"framework\":\"junit\"}";
    }

    private static byte[] manifest(List<String> lines) {
        StringBuilder text = new StringBuilder(HEADER);
        lines.forEach(line -> text.append(line).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] manifest(int cases, String prefix) {
        return manifest(IntStream.rangeClosed(1, cases).mapToObj(i -> testCase(prefix + i)).toList());
    }

    private static TestSyncResult stage(Scenario s, String actor, byte[] bytes) {
        return s.bean(TestSyncFlow.class).sync(actor, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(),
                null, MILESTONE, null, null, null, null, null,
                new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), null), null, null, Scenario.REASON));
    }

    private static void send(Scenario s, String actor, String ingestId, long sequence, byte[] chunk) {
        s.bean(TestIngestFlow.class).receive(AuthorId.of(actor), ingestId, sequence, chunk, Sha256.ofBytes(chunk).hex());
    }

    private static TestSyncResult sync(Scenario s, String actor, String ingestId, @Nullable List<RenameInput> renames) {
        return s.bean(TestSyncFlow.class).sync(actor, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(),
                null, null, null, null, null, null, renames, null, ingestId, "commit abc", Scenario.REASON));
    }

    /** Stages the manifest and sends it whole in one chunk; answers the ingest id. */
    private static String staged(Scenario s, String actor, byte[] bytes) {
        String ingestId = Objects.requireNonNull(stage(s, actor, bytes).upload()).ingestId();
        send(s, actor, ingestId, 0, bytes);
        return ingestId;
    }

    private static String column(Scenario s, String column, String id) {
        return s.ctx().jdbc().sql("SELECT " + column + " FROM test_ingest WHERE id = ?").param(id).query(String.class)
                .single();
    }

    @Test
    @DisplayName("TCM-UPL-11: a manifest of more than 200 cases is staged, sent under test_sync alone and synced into the catalog with its renames; staging it again answers the staged file, and syncing it again creates no duplicates")
    void aLargeManifestComesAsAFile(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, null, null, null,
                List.of(new CaseInput("UNIT", "acme::old", "acme::old", "Verify acme::old", null, null, null, null,
                        "junit", null, null, null)),
                List.of(), "commit 0", Scenario.REASON));
        List<String> lines = new java.util.ArrayList<>(IntStream.rangeClosed(1, 250).mapToObj(i -> testCase("acme::c" + i))
                .toList());
        lines.add(testCase("acme::new"));
        lines.add(testCase("acme::off").replace("\"framework\":\"junit\"}", "\"framework\":\"junit\",\"disabled\":true}"));
        byte[] bytes = manifest(lines);

        TestSyncResult begun = stage(s, author, bytes);
        assertThat(begun.totalCases()).isZero();
        assertThat(begun.historyId()).isNull();
        var begunUpload = Objects.requireNonNull(begun.upload());
        assertThat(begunUpload.state()).isEqualTo("STAGED");
        assertThat(begunUpload.format()).isEqualTo("MANIFEST_NDJSON");
        assertThat(begunUpload.stagedUntil()).isEqualTo(s.ctx().clock().instant().plus(Duration.ofHours(24)));
        String ingestId = begunUpload.ingestId();
        assertThat(Objects.requireNonNull(stage(s, author, bytes).upload()).ingestId()).isEqualTo(ingestId);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest WHERE project_id = ?").param(s.projectId()).query(Long.class).single()).isEqualTo(1);

        // the chunks of a manifest need test_sync, not test_upload
        send(s, author, ingestId, 0, Arrays.copyOfRange(bytes, 0, 100));
        send(s, author, ingestId, 1, Arrays.copyOfRange(bytes, 100, bytes.length));

        TestSyncResult synced = sync(s, author, ingestId, List.of(new RenameInput("acme::old", "acme::new")));
        assertThat(synced.totalCases()).isEqualTo(252);
        assertThat(synced.newCases()).isEqualTo(252);
        assertThat(synced.linked()).isEqualTo(252);
        assertThat(synced.unlinked()).isEqualTo(1);
        assertThat(synced.renamed()).isEqualTo(1);
        assertThat(synced.disabled()).as("the one case declared disabled is linked disabled").isEqualTo(1);
        assertThat(synced.milestoneIds()).hasSize(1);
        assertThat(synced.historyId()).isNotNull();
        var syncedUpload = Objects.requireNonNull(synced.upload());
        assertThat(syncedUpload.ingestId()).isEqualTo(ingestId);
        assertThat(syncedUpload.state()).isEqualTo("PARSED");
        assertThat(column(s, "state", ingestId)).isEqualTo("PARSED");
        long summaryVersion = s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ?").param(s.projectId()).query(Long.class).single();

        TestSyncResult again = sync(s, author, ingestId, List.of(new RenameInput("acme::old", "acme::new")));
        assertThat(again.totalCases()).isEqualTo(252);
        assertThat(again.newCases()).isZero();
        assertThat(again.updatedCases()).isZero();
        assertThat(again.linked()).isZero();
        assertThat(again.unlinked()).isZero();
        assertThat(again.renamed()).as("the rename was recorded by the first sync").isZero();
        assertThat(again.disabled()).as("nothing was disabled by the repeated sync").isZero();
        assertThat(again.historyId()).as("a sync that changes nothing writes no history").isNull();
        assertThat(Objects.requireNonNull(again.upload()).state()).isEqualTo("PARSED");
        assertThat(s.ctx().jdbc().sql("SELECT version FROM test_ms_summary WHERE project_id = ?").param(s.projectId()).query(Long.class).single())
                .as("the summary of the milestone is not touched").isEqualTo(summaryVersion);
        assertThat(s.testCaseCountInProject()).isEqualTo(253);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(252);
    }

    @Test
    @DisplayName("TCM-UPL-12: a manifest that holds a result, or whose bytes are not the declared file, syncs nothing and fails with the problem and its line; a manifest is not a file of results, renames go with ingest_id only, and a file of results is not a manifest")
    void aRefusedManifestSyncsNothing(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        byte[] bad = manifest(List.of(testCase("acme::one"),
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"acme::one\",\"outcome\":\"PASS\"}"));
        String ingestId = staged(s, author, bad);

        var refused = Expect.failure(() -> sync(s, author, ingestId, null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(refused).reasonArgs()).containsExactly("NOT_MANIFEST", "3");
        assertThat(column(s, "state", ingestId)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", ingestId)).isEqualTo("NOT_MANIFEST");
        assertThat(s.testCaseCountInProject()).isZero();
        assertThat(s.testCaseMilestoneCountInProject()).isZero();
        var again = Expect.failure(() -> sync(s, author, ingestId, null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(again).reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE);

        byte[] declared = manifest(1, "acme::d");
        byte[] sent = manifest(1, "acme::e");
        String mismatch = Objects.requireNonNull(s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, null, null, null,
                new UploadInput((long) sent.length, Sha256.ofBytes(declared).hex(), "MANIFEST_NDJSON"), null, null,
                Scenario.REASON)).upload()).ingestId();
        send(s, author, mismatch, 0, sent);
        var hash = Expect.failure(() -> sync(s, author, mismatch, null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(hash).reasonArgs()).first().isEqualTo("HASH_MISMATCH");
        assertThat(column(s, "state", mismatch)).isEqualTo("FAILED");

        // a manifest is not published as a run, and renames are not staged
        Expect.fails(() -> s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null, mismatch,
                Scenario.REASON)), LookupCode.NOT_FOUND);
        byte[] good = manifest(1, "acme::g");
        var renames = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null,
                List.of(new RenameInput("acme::a", "acme::g1")),
                new UploadInput((long) good.length, Sha256.ofBytes(good).hex(), null), null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(renames).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var format = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null, null,
                new UploadInput((long) good.length, Sha256.ofBytes(good).hex(), "TEST_NDJSON"), null, null,
                Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(format).path()).isEqualTo("upload.format");
        var both = Expect.failure(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null,
                List.of(new CaseInput("UNIT", "acme::x", "acme::x", "Verify acme::x", null, null, null, null, null,
                        null, null, null)),
                null, null, mismatch, null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(both).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);

        // a file of results is not read as a manifest
        s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, null, null, null,
                List.of(new CaseInput("UNIT", "acme::one", "acme::one", "Verify acme::one", null, null, null, null,
                        "junit", null, null, null)),
                List.of(), null, Scenario.REASON));
        byte[] results = manifest(List.of(
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"acme::one\",\"outcome\":\"PASS\"}"));
        String resultsFile = Objects.requireNonNull(s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "ci-m", null, null,
                new UploadInput((long) results.length, Sha256.ofBytes(results).hex(), "TEST_NDJSON"), null,
                Scenario.REASON)).upload()).ingestId();
        Expect.fails(() -> sync(s, author, resultsFile, null), LookupCode.NOT_FOUND);
    }

    @Test
    @DisplayName("TCM-UPL-13: a manifest past abandon-after is not read, even before the reaper ran; the reaper gives it up and deletes its bytes, and another author cannot send its chunks")
    void aManifestPastItsTime(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String uploader = s.actorWith("test_upload");
        byte[] bytes = manifest(3, "acme::t");
        try {
            TestSyncResult begun = stage(s, author, bytes);
            var begunUpload = Objects.requireNonNull(begun.upload());
            String ingestId = begunUpload.ingestId();
            Expect.fails(() -> send(s, uploader, ingestId, 0, bytes), LookupCode.NOT_FOUND);
            send(s, author, ingestId, 0, bytes);

            s.ctx().clock().set(Objects.requireNonNull(begunUpload.stagedUntil()).plusSeconds(1));
            Expect.fails(() -> sync(s, author, ingestId, null), ConflictCode.ARTIFACT_EXPIRED);
            assertThat(column(s, "state", ingestId)).isEqualTo("STAGED");
            s.bean(TestIngestReaper.class).reap();
            assertThat(column(s, "state", ingestId)).isEqualTo("PURGED");
            assertThat(column(s, "error_text", ingestId)).isEqualTo("ABANDONED");
            assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?").param(ingestId).query(Long.class).single()).isZero();
            assertThat(s.testCaseCountInProject()).isZero();
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }

    @Test
    @DisplayName("TCM-UPL-14: staging a manifest with multiple milestones and unlink_missing preserves both through ingest_id sync")
    void multiMilestoneAndUnlinkMissingPreservedThroughStagedIngest(Scenario s) {
        enable(s);
        s.ensureMilestone("15.2.0");
        String author = s.actorWith("test_sync");
        s.grant(author, s.projectId(), "test_upload");
        byte[] firstBytes = manifest(2, "multi::keep");
        TestSyncResult seedSync = s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, null, null, List.of(MILESTONE, "15.2.0"), false,
                List.of(new CaseInput("UNIT", "multi::drop", "Drop me", "Will be unlinked", null, null, null, null,
                        "junit", null, null, false)),
                List.of(), null, Scenario.REASON));
        assertThat(seedSync.milestoneIds()).hasSize(2);
        for (String msId : seedSync.milestoneIds()) {
            s.bean(org.veridger.application.write.TestSyncService.class).results(author, new TestResultsCommand(
                    UUID.randomUUID().toString(), s.projectId(), msId, null, "pass-drop-" + msId, "linux",
                    List.of(new TestResultsCommand.ResultInput(null, "multi::drop", "PASS", false, 1, 5L, null)),
                    Scenario.REASON));
        }

        TestSyncResult staged = s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, null, null, List.of(MILESTONE, "15.2.0"), true,
                null, null, new UploadInput((long) firstBytes.length, Sha256.ofBytes(firstBytes).hex(), "MANIFEST_NDJSON"),
                null, null, Scenario.REASON));
        assertThat(staged.milestoneIds()).hasSize(2);
        String ingestId = Objects.requireNonNull(staged.upload()).ingestId();
        send(s, author, ingestId, 0, firstBytes);

        String syncOpKey = UUID.randomUUID().toString();
        TestSyncResult synced = s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                syncOpKey, s.projectId(), null, null, null, null, null, null, null, null,
                ingestId, "commit multi", Scenario.REASON));
        assertThat(synced.milestoneIds()).containsExactlyInAnyOrderElementsOf(staged.milestoneIds());
        assertThat(synced.newCases()).isEqualTo(2);
        assertThat(synced.linked()).isEqualTo(4);
        assertThat(synced.unlinked()).isEqualTo(2);

        // Reusing the same operation key with explicit unlink_missing=false or true must conflict with null (inherit staged true).
        Expect.fails(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                syncOpKey, s.projectId(), null, null, null, null, Boolean.FALSE, null, null, null,
                ingestId, "commit multi", Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);
        Expect.fails(() -> s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(
                syncOpKey, s.projectId(), null, null, null, null, Boolean.TRUE, null, null, null,
                ingestId, "commit multi", Scenario.REASON)), ConflictCode.OPERATION_CONFLICT);
    }

    @Test
    @DisplayName("Tags of a manifest file replace those of the case, a line without tags keeps them and an empty array clears them")
    void tagsOfAManifestFileReplaceKeepOrClear(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String key = "acme::tagged";
        assertThat(tagsAfter(s, author, taggedCase(key, "[\"zeta\",\"alpha\",\"zeta\"]"))).isEqualTo("alpha,zeta");
        assertThat(tagsAfter(s, author, testCase(key).replace("Verify ", "Verify again "))).isEqualTo("alpha,zeta");
        assertThat(tagsAfter(s, author, taggedCase(key, "[]"))).isNull();
        assertThat(tagsAfter(s, author, taggedCase(key, "[\"beta\"]"))).isEqualTo("beta");
    }

    private static String taggedCase(String key, String tags) {
        return testCase(key).replace("\"framework\":\"junit\"}", "\"framework\":\"junit\",\"tags\":" + tags + "}");
    }

    /** Syncs a manifest file of this one case and answers the tags the case then has. */
    private static @Nullable String tagsAfter(Scenario s, String author, String line) {
        sync(s, author, staged(s, author, manifest(List.of(line))), null);
        return s.bean(TestCaseRepository.class).findByRefHash(s.projectId(), TestCaseKey.of("acme::tagged", "test_ref").hash())
                .orElseThrow().tags();
    }

    /**
     * What the JUnit 5 discovery wrote for a class with a plain, a parameterized, a repeated and a disabled test and three test
     * factories, one with a declared {@code test_ref} and one in a nested class. The two files are kept as text, because this
     * module does not depend on the adapter.
     */
    private static final String DISCOVERED = """
            {"format_version":2,"kind":"header","tool":"veridger-junit5-discovery","tool_version":"18.0.0"}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite.repeated()","title":"repeated()","purpose":"repeated()","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite.discounts()","title":"discounts()","purpose":"discounts()","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite.empty()","title":"An empty cart costs nothing","purpose":"An empty cart costs nothing","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite.later()","title":"later()","purpose":"later()","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"],"disabled":true}
            {"format_version":2,"kind":"case","case_kind":"INT","test_ref":"shop.cart.taxes","title":"taxes()","purpose":"taxes()","priority":"P1","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite.quantities(int)","title":"quantities(int)","purpose":"quantities(int)","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"org.example.shop.CartSuite$Coupons.codes()","title":"codes()","purpose":"codes()","framework":"junit5","path":"src/test/java/org/example/shop/CartSuite.java","tags":["cart"]}
            """;

    /** What the JUnit 5 listener wrote for a run of the same class: each test factory is one result under its own method. */
    private static final String RAN = """
            {"format_version":2,"kind":"header","tool":"veridger-junit5-adapter","tool_version":"18.0.0"}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite.repeated()","outcome":"PASS","attempts":2,"duration_ms":0}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite.discounts()","outcome":"PASS","attempts":3,"duration_ms":0}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite.empty()","outcome":"PASS","duration_ms":0}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite.later()","outcome":"SKIP","message":"later"}
            {"format_version":2,"kind":"result","test_ref":"shop.cart.taxes","outcome":"FAIL","attempts":2,"duration_ms":0,"message":"expected 2 but was 3"}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite.quantities(int)","outcome":"PASS","attempts":3,"duration_ms":0}
            {"format_version":2,"kind":"result","test_ref":"org.example.shop.CartSuite$Coupons.codes()","outcome":"PASS","duration_ms":0}
            """;

    @Test
    @DisplayName("The results of a run of a class are all taken after the manifest that the discovery made of the same class was synced, the tests of a test factory as one result of its method")
    void aRunOfTheDiscoveredClassIsTakenWhole(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        TestSyncResult synced = sync(s, author, staged(s, author, DISCOVERED.getBytes(StandardCharsets.UTF_8)), null);
        assertThat(synced.newCases()).isEqualTo(7);
        assertThat(synced.disabled()).isEqualTo(1);

        byte[] results = RAN.getBytes(StandardCharsets.UTF_8);
        String ingestId = Objects.requireNonNull(s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "discovered-run", "linux", null,
                new UploadInput((long) results.length, Sha256.ofBytes(results).hex(), "TEST_NDJSON"), null,
                Scenario.REASON)).upload()).ingestId();
        send(s, author, ingestId, 0, results);
        TestResultsResult published = s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null, ingestId,
                Scenario.REASON));

        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(List.of(published.pass(), published.fail(), published.error(), published.skip()))
                .containsExactly(5, 1, 0, 1);
        assertThat(s.ctx().jdbc().sql("SELECT c.test_ref || ' ' || r.outcome || ' ' || r.attempts FROM test_result r "
                + "JOIN test_case c ON c.id = r.case_id WHERE r.run_id = ?").param(published.runId()).query(String.class).list())
                .containsExactlyInAnyOrder("org.example.shop.CartSuite.repeated() PASS 2",
                        "org.example.shop.CartSuite.discounts() PASS 3", "org.example.shop.CartSuite.empty() PASS 1",
                        "org.example.shop.CartSuite.later() SKIP 1", "shop.cart.taxes FAIL 2",
                        "org.example.shop.CartSuite.quantities(int) PASS 3", "org.example.shop.CartSuite$Coupons.codes() PASS 1");
    }

    @Test
    @DisplayName("TCM-UPL-15: file manifest ingest preserves every v2 field (kind, ref, title, purpose, preconditions, steps, expected_result, priority, framework, path, tags)")
    void fileManifestPreservesEveryV2Field(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync");
        String fullLine = "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"SEC\",\"test_ref\":\"sec::full-v2\","
                + "\"title\":\"Full v2 manifest title\",\"purpose\":\"Full v2 manifest purpose\","
                + "\"preconditions\":\"Precondition alpha\",\"steps\":\"1. Call\\n2. Assert\","
                + "\"expected_result\":\"Returns 403\",\"priority\":\"P1\",\"framework\":\"junit\","
                + "\"path\":\"src/test/SecFullTest.java\",\"tags\":[\"zeta\",\"alpha\"],\"disabled\":false}";
        byte[] bytes = manifest(List.of(fullLine));
        String ingestId = staged(s, author, bytes);
        TestSyncResult synced = sync(s, author, ingestId, null);
        assertThat(synced.totalCases()).isEqualTo(1);
        assertThat(synced.newCases()).isEqualTo(1);

        var reads = s.bean(org.veridger.application.read.TestReadService.class);
        var catalog = reads.read(new org.veridger.application.read.TestReadService.Query(s.projectId(), null, null,
                "catalog", null, "SEC", null, null, null, null, null, null));
        assertThat(catalog.cases()).hasSize(1);
        String caseId = catalog.cases().getFirst().id();
        var detail = Objects.requireNonNull(reads.read(new org.veridger.application.read.TestReadService.Query(
                s.projectId(), null, null, "case", caseId, null, null, null, null, null, null, null)).testCase());
        assertThat(detail.kind()).isEqualTo("SEC");
        assertThat(detail.testRef()).isEqualTo("sec::full-v2");
        assertThat(detail.title()).isEqualTo("Full v2 manifest title");
        assertThat(detail.purpose()).isEqualTo("Full v2 manifest purpose");
        assertThat(detail.preconditions()).isEqualTo("Precondition alpha");
        assertThat(detail.steps()).isEqualTo("1. Call\n2. Assert");
        assertThat(detail.expectedResult()).isEqualTo("Returns 403");
        assertThat(detail.priority()).isEqualTo("P1");
        assertThat(detail.framework()).isEqualTo("junit");
        assertThat(detail.sourcePath()).isEqualTo("src/test/SecFullTest.java");
        assertThat(detail.tags()).containsExactly("alpha", "zeta");
    }

    @Test
    @DisplayName("TCM-UPL-16: invalid results upload transitions test_ingest to FAILED_IMPORT in PostgreSQL with WRONG_FORMAT problem")
    void invalidResultsUploadMarksIngestFailedImportInDatabase(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, null, null, false,
                List.of(new CaseInput("UNIT", "upl::seed", "Seed", "Seed for upload", null, null, null, null,
                        "junit", null, null, false)),
                List.of(), null, Scenario.REASON));
        byte[] badXml = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        var stagedRes = s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "bad-run-key", "linux", null,
                new UploadInput((long) badXml.length, Sha256.ofBytes(badXml).hex(), "TEST_NDJSON"), null,
                Scenario.REASON));
        String ingestId = Objects.requireNonNull(stagedRes.upload()).ingestId();
        send(s, author, ingestId, 0, badXml);

        var err = Expect.failure(() -> s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null, ingestId,
                Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(err).reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
        assertThat(Expect.firstIssue(err).reasonArgs()).contains("WRONG_FORMAT");
        assertThat(column(s, "state", ingestId)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", ingestId)).contains("WRONG_FORMAT");
        assertThat(s.ctx().jdbc().sql("SELECT state FROM test_run WHERE id = ?")
                .param(stagedRes.runId()).query(String.class).single()).isEqualTo("FAILED_IMPORT");
    }

    @Test
    @DisplayName("TCM-UPL-17: semantic manifest sync rejection (e.g. immutable kind mismatch) transitions test_ingest to FAILED and immediately frees the project staging slot; expired staged files do not block new uploads before reaping")
    void semanticManifestRejectionMarksFailedAndFreesProjectStagingSlot(Scenario s) {
        enable(s);
        String author = s.actorWith("test_sync", "test_upload");
        s.bean(TestSyncFlow.class).sync(author, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, null, null, false,
                List.of(new CaseInput("UNIT", "acme::immutable-kind", "Original unit case",
                        "Verify immutable kind guard", null, null, null, null, "junit", null, null, false)),
                List.of(), null, Scenario.REASON));

        byte[] mismatchedKind = manifest(List.of(
                "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"INT\",\"test_ref\":\"acme::immutable-kind\","
                        + "\"title\":\"Original unit case\",\"purpose\":\"Verify immutable kind guard\",\"framework\":\"junit\"}"));
        String failedIngest = staged(s, author, mismatchedKind);

        var err = Expect.failure(() -> sync(s, author, failedIngest, null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(err).path()).isEqualTo("cases[0].kind");
        assertThat(Expect.firstIssue(err).reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
        assertThat(column(s, "state", failedIngest)).isEqualTo("FAILED");
        assertThat(column(s, "error_text", failedIngest)).isEqualTo("BAD_FIELD");

        // Project staging slot is immediately free for a corrected manifest and subsequent result upload.
        byte[] corrected = manifest(List.of(testCase("acme::immutable-kind"), testCase("acme::added-after-fix")));
        String nextIngest = staged(s, author, corrected);
        TestSyncResult synced = sync(s, author, nextIngest, null);
        assertThat(synced.totalCases()).isEqualTo(2);
        assertThat(synced.newCases()).isEqualTo(1);
        assertThat(column(s, "state", nextIngest)).isEqualTo("PARSED");

        byte[] results = manifest(List.of(
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"acme::immutable-kind\",\"outcome\":\"PASS\"}"));
        var stagedRes = s.bean(TestResultsFlow.class).record(author, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "post-fix-run", "linux", null,
                new UploadInput((long) results.length, Sha256.ofBytes(results).hex(), "TEST_NDJSON"), null,
                Scenario.REASON));
        var stagedUpload = Objects.requireNonNull(stagedRes.upload());
        assertThat(stagedUpload.state()).isEqualTo("STAGED");

        // Expired STAGED upload must not block a new upload even before TestIngestReaper runs.
        try {
            s.ctx().clock().set(Objects.requireNonNull(stagedUpload.stagedUntil()).plusSeconds(1));
            byte[] afterExpiry = manifest(1, "acme::after-expiry-");
            TestSyncResult fresh = stage(s, author, afterExpiry);
            assertThat(Objects.requireNonNull(fresh.upload()).state()).isEqualTo("STAGED");
        } finally {
            s.ctx().clock().set(TestClock.START);
        }
    }
}
