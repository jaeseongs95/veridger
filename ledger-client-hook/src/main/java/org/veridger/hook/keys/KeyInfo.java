// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

/**
 * What the owner needs to register the host key of this PC on a server: the server (as the host names it), the public key
 * (X.509 DER in standard base64) and its fingerprint (SHA-256 of the DER, 64 lower-case hex characters). The private key is
 * not reachable from here.
 */
public record KeyInfo(String server, String publicKey, String fingerprint) {
}
