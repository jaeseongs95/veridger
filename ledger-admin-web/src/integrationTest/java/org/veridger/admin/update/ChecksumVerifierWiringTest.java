// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseSignatureVerifier;
import org.veridger.release.TestSshSignatures;

/** the {@link ChecksumVerifier} of the application context trusts the pinned release key and no other key. */
@VeridgerKind("INT")
class ChecksumVerifierWiringTest {

    private static final KeyPair OTHER_KEY = TestSshSignatures.newKey();

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7951")
    @Test
    @DisplayName("UPD-SIG-02: another ReleaseSignatureVerifier bean in the context does not replace the pinned release key")
    void contextVerifierUsesPinnedKeyEvenWithAnotherVerifierBean() {
        byte[] manifest = "# veridger-release v1.0.0\n".getBytes(StandardCharsets.UTF_8);
        byte[] signedByOtherKey = TestSshSignatures.sign(OTHER_KEY, manifest);
        ReleaseSignatureVerifier otherVerifier = new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(OTHER_KEY));
        new ApplicationContextRunner().withBean(ReleaseSignatureVerifier.class, () -> otherVerifier)
                .withUserConfiguration(UpdateConfiguration.class).run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ChecksumVerifier.class);
                    ChecksumVerifier checksums = context.getBean(ChecksumVerifier.class);
                    // the other verifier does accept this signature, so only the pinned key can be the reason of the refusal
                    assertThatCode(() -> otherVerifier.verify(manifest, signedByOtherKey)).doesNotThrowAnyException();
                    assertThatThrownBy(() -> checksums.verifyManifestSignature(manifest, signedByOtherKey))
                            .isInstanceOf(IOException.class).hasMessage("release signature is not from the release signing key");
                });
    }
}
