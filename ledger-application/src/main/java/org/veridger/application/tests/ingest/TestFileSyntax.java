// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

/** How a file of test results or a test manifest is written: JUnit XML or the Veridger test manifest v1 (NDJSON). */
public enum TestFileSyntax {
    JUNIT_XML,
    NDJSON
}
