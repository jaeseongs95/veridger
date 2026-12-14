// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.database.repository.TestIngestRepository;
import org.springframework.stereotype.Component;

/**
 * Deletes the bytes of uploaded test files that are due: files read or refused, past their retention, and files left staged past
 * {@code abandon-after}. The run of a file left staged is given up (ABANDONED, with nothing published), so its run key can begin
 * again. The row of every file stays, with its SHA-256, size, format and outcome; only the stored chunks go.
 *
 * <p>A file is purged in three steps. First, under the lock of its project, it is given up if it was left staged
 * ({@link TestIngestSteps#fence}), so no chunk is recorded for it from then on and the chunks listed next are all it has. Then
 * the chunk files are deleted, outside any transaction. Last, the chunk rows go and the file is PURGED. A run that stops halfway
 * leaves a file that is due again and no chunk row without a file being sought for long.
 *
 * <p>A chunk file whose row was never committed (the server stopped between writing the file and recording it) is found by
 * its age: a file of the folder older than {@code abandon-after} that no chunk row names is deleted.
 */
@Component
@ConditionalOnAttachments
public class TestIngestReaper {

    /** The files handled in one run of the reaper; the next run takes the rest. */
    static final int BATCH = 100;

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestIngestProperties limits;
    private final Clock clock;

    public TestIngestReaper(TestIngestSteps steps, TestIngestStore store, TestIngestProperties limits, Clock clock) {
        this.steps = steps;
        this.store = store;
        this.limits = limits;
        this.clock = clock;
    }

    /** Purges the files that are due and deletes chunk files without a row; answers how many files were purged. */
    public int reap() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int purged = 0;
        for (TestIngestRepository.Ingest file : steps.due(now, BATCH)) {
            if (!steps.fence(file.id(), now)) {
                continue;
            }
            for (TestIngestRepository.Chunk chunk : steps.chunks(file.id())) {
                store.remove(chunk.storageKey());
            }
            steps.purge(file.id());
            purged++;
        }
        sweep(now);
        return purged;
    }

    /** Deletes the chunk files older than {@code abandon-after} that no chunk row names; answers how many. */
    int sweep(Instant now) {
        Instant before = now.minus(limits.abandonAfter());
        List<String> old = store.list().stream().filter(f -> f.lastModified().isBefore(before)).map(f -> f.key().hex())
                .toList();
        if (old.isEmpty()) {
            return 0;
        }
        List<String> strays = steps.unrecorded(old);
        strays.forEach(store::remove);
        return strays.size();
    }
}
