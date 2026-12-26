// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the page that a refused operation falls back to ({@link FailurePage}). The transaction of the operation is rolled back
 * when the page is read, so the page is read in a transaction of its own, as the page that a browser opens is: one connection
 * for all of its reads, which cannot write. The console reads every such page here.
 */
@Service
@Transactional(readOnly = true)
public class RefusedPages {

    /** What {@code page} reads. */
    public <T> T read(Supplier<T> page) {
        return page.get();
    }

    /** What {@code page} reads, for a page that also saves what its form needs to be sent again. */
    @Transactional
    public <T> T readAndSave(Supplier<T> page) {
        return page.get();
    }
}
