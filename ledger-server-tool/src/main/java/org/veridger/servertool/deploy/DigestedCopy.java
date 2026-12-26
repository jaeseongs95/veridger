// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.OutputStream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.files.PinnedDirectory;

/** Copies a JAR to a stream and keeps the digest of what was written, and the failure when the stream refused it. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class DigestedCopy {

    private final OutputStream out;
    @Getter(AccessLevel.PACKAGE)
    private String digest = "";
    private @Nullable IOException writeFailure;

    void copy(PinnedDirectory from, String jar) throws IOException {
        digest = Sha256Hex.stream(sink -> from.copyTo(jar, HostUpdateApplyOptions.MAX_JAR_BYTES, new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                try {
                    out.write(bytes, offset, length);
                } catch (IOException failure) {
                    writeFailure = failure;
                    throw failure;
                }
                sink.update(bytes, offset, length);
            }
        }));
    }

    /** A copy that could not be written is no fault of the file that was read. */
    void rethrowWriteFailure() throws IOException {
        if (writeFailure != null) {
            throw writeFailure;
        }
    }
}
