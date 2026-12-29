// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Opens a file of test results or a test manifest for reading: it refuses a file larger than
 * {@link IngestLimits#MAX_FILE_BYTES}, expands a gzip file within {@link IngestLimits#MAX_EXPANSION_RATIO} and
 * {@link IngestLimits#MAX_EXPANDED_BYTES} (a gzip bomb stops at the limit, it is never expanded whole), and tells JUnit XML from
 * a manifest by its first character.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestFileInput {

    private static final int PEEK_BYTES = 4096;

    /** The content of an opened file and how it is written; closing it closes the raw stream. */
    public record Opened(TestFileSyntax syntax, InputStream content) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            content.close();
        }
    }

    /**
     * @param raw the bytes of the file as stored or sent
     * @param size how many bytes {@code raw} holds; more bytes than this are refused
     */
    public static Opened open(InputStream raw, long size) throws IOException {
        InputStream content = content(raw, size);
        return new Opened(syntaxOf(content), content);
    }

    /** The content of a file of any format, within the same limits. */
    public static InputStream content(InputStream raw, long size) throws IOException {
        if (size < 0 || size > IngestLimits.MAX_FILE_BYTES) {
            throw new IngestFormatException(IngestProblem.TOO_LARGE, 0);
        }
        BufferedInputStream stored = new BufferedInputStream(
                new Capped(raw, size, IngestProblem.TOO_LARGE), PEEK_BYTES * 2);
        InputStream content = stored;
        stored.mark(2);
        boolean gzip = stored.read() == 0x1f && stored.read() == 0x8b;
        stored.reset();
        if (gzip) {
            long expanded = Math.min(IngestLimits.MAX_EXPANDED_BYTES, Math.max(1L, size) * IngestLimits.MAX_EXPANSION_RATIO);
            try {
                content = new BufferedInputStream(new Capped(new GZIPInputStream(stored), expanded,
                        IngestProblem.EXPANDS_TOO_MUCH), PEEK_BYTES * 2);
            } catch (IOException damaged) {
                throw new IngestFormatException(IngestProblem.UNKNOWN_SYNTAX, 0);
            }
        }
        return content;
    }

    private static TestFileSyntax syntaxOf(InputStream content) throws IOException {
        content.mark(PEEK_BYTES + 1);
        int b = content.read();
        int read = 1;
        if (b == 0xEF && content.read() == 0xBB && content.read() == 0xBF) {
            b = content.read();
            read += 3;
        }
        while (b == ' ' || b == '\t' || b == '\r' || b == '\n') {
            if (++read > PEEK_BYTES) {
                break;
            }
            b = content.read();
        }
        content.reset();
        if (b == '<') {
            return TestFileSyntax.JUNIT_XML;
        }
        if (b == '{') {
            return TestFileSyntax.NDJSON;
        }
        throw new IngestFormatException(IngestProblem.UNKNOWN_SYNTAX, 0);
    }

    /** A stream that refuses to give more than {@code limit} bytes. */
    private static final class Capped extends FilterInputStream {

        private final long limit;
        private final IngestProblem problem;
        private long count;

        Capped(InputStream in, long limit, IngestProblem problem) {
            super(in);
            this.limit = limit;
            this.problem = problem;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                counted(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) {
                counted(n);
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            counted(skipped);
            return skipped;
        }

        private void counted(long n) {
            count += n;
            if (count > limit) {
                throw new IngestFormatException(problem, 0);
            }
        }
    }
}
