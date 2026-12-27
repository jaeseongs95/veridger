// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

/**
 * Why a file of test results or a test manifest was refused. A refusal names the problem, the line and at most the name of a
 * field of the format, never a text of the file: the file is the author's, and an error or a log line must not carry it.
 */
public enum IngestProblem {
    /** The file is larger than {@link IngestLimits#MAX_FILE_BYTES}. */
    TOO_LARGE,
    /** The compressed file expands past {@link IngestLimits#MAX_EXPANSION_RATIO} or {@link IngestLimits#MAX_EXPANDED_BYTES}. */
    EXPANDS_TOO_MUCH,
    /** The file is neither JUnit XML nor a manifest, or its compression is damaged. */
    UNKNOWN_SYNTAX,
    /** The XML declares a document type: no DTD and no entity is read. */
    DOCTYPE,
    /** The XML is not well formed. */
    MALFORMED_XML,
    /** The XML nests deeper than {@link IngestLimits#MAX_XML_DEPTH}. */
    TOO_DEEP,
    /** An element has more than {@link IngestLimits#MAX_XML_ATTRIBUTES} attributes. */
    TOO_MANY_ATTRIBUTES,
    /** The root element is neither {@code testsuites} nor {@code testsuite}. */
    NOT_JUNIT,
    /** The bytes are not UTF-8. */
    BAD_ENCODING,
    /** A line is longer than {@link IngestLimits#MAX_LINE_BYTES}. */
    LINE_TOO_LONG,
    /** A line is not one JSON object. */
    BAD_JSON,
    /** A line nests deeper than {@link IngestLimits#MAX_JSON_DEPTH} or holds a string longer than {@link IngestLimits#MAX_JSON_STRING}. */
    JSON_LIMIT,
    /** An object names the same field twice. */
    DUPLICATE_FIELD,
    /** A line has no {@code format_version}. */
    NO_FORMAT_VERSION,
    /**
     * A line has a {@code format_version} other than 3. A file of version 2 comes from an adapter or a command line client
     * before 18.0.0, which must be updated.
     */
    UNKNOWN_FORMAT_VERSION,
    /** The first line is not the header. */
    NO_HEADER,
    /** A second header. */
    HEADER_TWICE,
    /** A second line with a code coverage. */
    COVERAGE_TWICE,
    /** The file is none of the coverage reports that are read: JaCoCo XML, coverage.py XML (Cobertura) or lcov. */
    NOT_COVERAGE,
    /** A line of a coverage report does not say what its format has there. */
    BAD_COVERAGE,
    /** The coverage reports measure no line. */
    NO_LINES,
    /** A line of an unknown {@code kind}. */
    UNKNOWN_KIND,
    /** A line names a project: the project is given by the call, never by the file. */
    PROJECT_FIELD,
    /** A field has a value of the wrong type or out of range. */
    BAD_FIELD,
    /** A text that should be the number of a test case is not of its form. */
    BAD_KEY,
    /** A case number stands on two tests or has two results, or a test name is listed twice. */
    KEY_TWICE,
    /** The kind in a case number is not the kind that the class of the test declares. */
    KIND_MISMATCH,
    /** The file could not be read. */
    UNREADABLE,
    /** The file is not written in the format that was declared for it. */
    WRONG_FORMAT,
    /** A file of results holds a line that is not a result (a test of a manifest). */
    NOT_RESULTS,
    /** A file of results holds no result of a case number. */
    NO_RESULTS,
    /** A file of a manifest holds a line that is not a test (a result). */
    NOT_MANIFEST,
    /** A file of a manifest holds no test. */
    NO_CASES,
    /** A test case of the file is not an active case linked to the milestone of the run. */
    NOT_IN_PLAN,
    /** The bytes received are not the file that was declared: their SHA-256 differs. */
    HASH_MISMATCH
}
