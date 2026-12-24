// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The limits of a file of test results or of a test manifest that this package reads: whatever a file holds, reading it costs
 * at most these bytes, levels and records, and a file that goes past one is refused, never read half way.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IngestLimits {

    /** The most bytes of one file as it is stored or sent (compressed or not). */
    public static final long MAX_FILE_BYTES = 64L * 1024 * 1024;

    /** The most bytes that a compressed file may expand to for each of its own bytes. */
    public static final int MAX_EXPANSION_RATIO = 100;

    /** The most bytes that one file may expand to, whatever its size. */
    public static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;

    /**
     * The most test cases of one file: the elements {@code testcase}, or the lines of a manifest and the case numbers that its
     * tests carry.
     */
    public static final int MAX_CASES = 100_000;

    /** The most levels of elements of a JUnit XML file. */
    public static final int MAX_XML_DEPTH = 32;

    /** The most attributes of one element of a JUnit XML file. */
    public static final int MAX_XML_ATTRIBUTES = 64;

    /** The most characters of text that are kept of one element; the rest is dropped, never stored. */
    public static final int MAX_TEXT_CHARS = 64 * 1024;

    /** The most levels of objects and arrays of one line of a manifest. */
    public static final int MAX_JSON_DEPTH = 16;

    /** The most characters of one string of a manifest line. */
    public static final int MAX_JSON_STRING = 64 * 1024;

    /** The most bytes of one line of a manifest. */
    public static final int MAX_LINE_BYTES = 1024 * 1024;
    /**
     * The version of the reading of uploaded files, kept with each file read on the server: it changes whenever a file could be
     * read differently.
     */
    public static final String PARSER_VERSION = "3";
}
