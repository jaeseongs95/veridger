// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.security.NoSuchAlgorithmException;
import javax.net.ssl.SSLContext;

/** The TLS settings of a test client. */
public final class TestTls {

    private TestTls() {
    }

    /** The context that trusts what the trust store of the JVM trusts. */
    public static SSLContext jvmDefault() {
        try {
            return SSLContext.getDefault();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("the JVM has no default TLS context", e);
        }
    }
}
