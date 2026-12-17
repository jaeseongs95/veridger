// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** What an uploaded file holds: JUnit XML results, results of the Veridger test manifest v2, or a v2 manifest of cases. */
public enum TestIngestFormat implements Token {
    JUNIT_XML,
    TEST_NDJSON,
    MANIFEST_NDJSON;

    @Override
    public String token() {
        return name();
    }
}
