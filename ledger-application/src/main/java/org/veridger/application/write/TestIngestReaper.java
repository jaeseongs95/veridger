// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.stereotype.Component;

/**
 * Deletes the bytes of uploaded test files that are due: files read or refused, past their retention, and files left staged past
 * {@code abandon-after}. The run of a file left staged is given up (ABANDONED, with nothing published), so its run key can begin
 * again. The row of every file stays, with its SHA-256, size, format and outcome; only the stored chunks go.
 *
 * <p>A file is purged in three steps. First, under the lock of its project, it is given up if it was left staged
 * ({@link TestIngestSteps#fence}), so no chunk is recorded for it from then on and the chunks listed next are all it has. Then
 * the chunk files are deleted, outside any transaction. Last, the chunk rows go and the file is PURGED. A run that stops halfway
 * leaves a file that is due again and no chunk row without a file being sought for long. A file whose chunks cannot be deleted is
 * logged and stays due, and the other files are purged without it.
 *
 * <p>A chunk file whose row was never committed (the server stopped between writing the file and recording it) is found by
 * its age: a file of the folder older than {@code abandon-after} that no chunk row names is deleted. A file that was found to
 * have a row is remembered and not asked about again: its row goes only after the file itself was deleted.
 */
@Slf4j
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestIngestReaper {

    /** The files handled in one run of the reaper; the next run takes the rest. */
    static final int BATCH = 100;

    private final TestIngestSteps steps;
    private final TestIngestStore store;
    private final TestIngestProperties limits;
    private final Clock clock;
    /** The keys of the chunk files on disk that a chunk row was found to name; a row is deleted only after its file. */
    private final Set<String> recorded = ConcurrentHashMap.newKeySet();

    /** Purges the files that are due and deletes chunk files without a row; answers how many files were purged. */
    public int reap() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int purged = 0;
        for (TestIngestRepository.Ingest file : steps.due(now, BATCH)) {
            if (!steps.fence(file.id(), now)) {
                continue;
            }
            List<String> chunks = steps.chunks(file.id()).stream().map(TestIngestRepository.Chunk::storageKey).toList();
            if (removeAll(chunks)) {
                steps.purge(file.id());
                purged++;
            }
        }
        sweep(now);
        return purged;
    }

    /** Deletes every one of the chunk files that can be deleted; false when one of them could not. */
    private boolean removeAll(List<String> storageKeys) {
        boolean all = true;
        for (String storageKey : storageKeys) {
            try {
                store.remove(storageKey);
            } catch (InfrastructureException notRemoved) {
                LOG.warn("the chunk file {} of an uploaded test file was not deleted; the next run tries again", storageKey,
                        notRemoved);
                all = false;
            }
        }
        return all;
    }

    /**
     * Deletes the chunk files older than {@code abandon-after} that no chunk row names. Only the files that no earlier run found
     * a row for are looked up, so a run without a new old file reads nothing from the database.
     */
    private void sweep(Instant now) {
        Instant before = now.minus(limits.abandonAfter());
        List<String> old = store.list().stream().filter(f -> f.lastModified().isBefore(before)).map(f -> f.key().hex())
                .toList();
        recorded.retainAll(new HashSet<>(old));
        List<String> unknown = old.stream().filter(key -> !recorded.contains(key)).toList();
        if (unknown.isEmpty()) {
            return;
        }
        List<String> orphans = steps.unrecorded(unknown);
        Set<String> found = new HashSet<>(unknown);
        orphans.forEach(found::remove);
        recorded.addAll(found);
        removeAll(orphans);
    }
}
