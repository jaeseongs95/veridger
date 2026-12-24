// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.KeyPair;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseSignatureVerifier;
import org.veridger.release.TestSshSignatures;

/**
 * Test helper that adapts {@link ChecksumVerifier} to trust a test Ed25519 key pair while keeping manifest release-line,
 * schema-line, parsing, and SHA-256 verification on the real implementation.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestChecksums {

    /** Returns a {@link ChecksumVerifier} spy whose signature check verifies against {@code key}. */
    public static ChecksumVerifier trusting(KeyPair key) {
        ReleaseSignatureVerifier trusted = new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(key));
        ChecksumVerifier checksums = Mockito.spy(new ChecksumVerifier());
        try {
            Mockito.doAnswer(call -> {
                trusted.verify(call.getArgument(0), call.getArgument(1));
                return null;
            }).when(checksums).verifyManifestSignature(ArgumentMatchers.any(), ArgumentMatchers.any());
        } catch (IOException notThrownWhileStubbing) {
            throw new UncheckedIOException(notThrownWhileStubbing);
        }
        return checksums;
    }
}
