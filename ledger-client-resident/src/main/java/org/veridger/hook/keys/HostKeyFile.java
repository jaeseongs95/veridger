// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.attestation.PublicKeys;
import org.veridger.attestation.Sha256Hex;
import org.veridger.hook.keys.HostKeyException.Reason;

/**
 * The key file of one MCP server: its name, its content and the key pair in it. This is the file format and nothing
 * else; where the file is, how it is opened and created and how it is protected are the business of {@link HostKeyStore},
 * {@link KeyFileReader}, {@link KeyFileWriter} and {@link Protection}.
 *
 * <p>File name: the lower-case hex SHA-256 of the server plus {@code .key} (portable, and nothing in the name can climb out
 * of the folder; the server cannot hold a line feed). Content, UTF-8 text with line feeds:
 * <pre>
 * server=&lt;server&gt;
 * private-key=&lt;PKCS#8 DER, standard base64&gt;
 * public-key=&lt;X.509 DER, standard base64&gt;
 * </pre>
 *
 * <p>A file that is read is checked: the server line, both keys parse, both keys are a pair (a fixed message signed with the
 * private key verifies with the public key). The secret bytes that this class handles (the DER of the private key) are zeroed
 * as soon as they are no longer needed.
 *
 * @param server the MCP server, as the host names it
 */
record HostKeyFile(String server) {

    private static final String SERVER_PREFIX = "server=";
    private static final String PRIVATE_PREFIX = "private-key=";
    private static final String PUBLIC_PREFIX = "public-key=";
    /** The end of the name of every key file. */
    static final String FILE_SUFFIX = ".key";
    private static final int LINES = 3;

    /**
     * @throws HostKeyException with {@link Reason#SERVER_INVALID} if the server is empty or holds a line break (the file
     *                          keeps it on its own line)
     */
    HostKeyFile {
        Objects.requireNonNull(server, "server");
        if (server.isEmpty() || hasLineBreak(server)) {
            throw new HostKeyException(Reason.SERVER_INVALID, null);
        }
    }

    private static boolean hasLineBreak(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
    }

    /**
     * The key file of the server that the content names, whatever the rest of the content is.
     *
     * @throws HostKeyException {@link Reason#CORRUPT} or {@link Reason#SERVER_INVALID} if the content names none
     */
    static HostKeyFile named(byte[] content) {
        return new HostKeyFile(value(decode(content).lines().findFirst().orElse(""), SERVER_PREFIX));
    }

    /** The name of the key file inside the folder. */
    String fileName() {
        return Sha256Hex.of(server.getBytes(StandardCharsets.UTF_8)) + FILE_SUFFIX;
    }

    /** A new key pair for this file. */
    KeyPair newKeyPair() {
        return Ed25519Jws.generateKeyPair();
    }

    /** The key of this file for a pair. */
    HostKey key(KeyPair pair) {
        return new HostKey(server, pair.getPrivate(), pair.getPublic());
    }

    /** The content of the file for a pair; the caller zeroes the returned bytes after writing them. */
    byte[] encode(KeyPair pair) {
        byte[] privateDer = pair.getPrivate().getEncoded();
        try {
            String text = SERVER_PREFIX + server + "\n"
                    + PRIVATE_PREFIX + Base64.getEncoder().encodeToString(privateDer) + "\n"
                    + PUBLIC_PREFIX + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()) + "\n";
            return text.getBytes(StandardCharsets.UTF_8);
        } finally {
            if (privateDer != null) {
                Arrays.fill(privateDer, (byte) 0);
            }
        }
    }

    /**
     * The key that the content of a file holds, after the checks of the class comment.
     *
     * @throws HostKeyException {@link Reason#CORRUPT}, {@link Reason#SERVER_MISMATCH} or {@link Reason#KEY_MISMATCH}
     */
    HostKey parse(byte[] content) {
        List<String> lines = decode(content).lines().toList();
        if (lines.size() != LINES) {
            throw new HostKeyException(Reason.CORRUPT, null);
        }
        String storedServer = value(lines.get(0), SERVER_PREFIX);
        String privateText = value(lines.get(1), PRIVATE_PREFIX);
        String publicText = value(lines.get(2), PUBLIC_PREFIX);
        if (!Objects.equals(server, storedServer)) {
            throw new HostKeyException(Reason.SERVER_MISMATCH, null);
        }
        PrivateKey privateKey = privateKey(privateText);
        PublicKey publicKey = publicKey(publicText);
        requirePair(privateKey, publicKey);
        return new HostKey(server, privateKey, publicKey);
    }

    private static String decode(byte[] content) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException failure) {
            throw new HostKeyException(Reason.CORRUPT, failure);
        }
    }

    private static String value(String line, String prefix) {
        if (!line.startsWith(prefix)) {
            throw new HostKeyException(Reason.CORRUPT, null);
        }
        return line.substring(prefix.length());
    }

    /**
     * The private key of the file: the canonical PKCS#8 encoding of an Ed25519 key in standard base64, exactly as this file
     * writes it, read by the one decoder of the attestation module. Text around the key or another encoding of it is corrupt.
     */
    private static PrivateKey privateKey(String base64) {
        if (!Objects.equals(base64, base64.strip())) {
            throw new HostKeyException(Reason.CORRUPT, null);
        }
        try {
            return Ed25519Jws.decodePrivateKey(base64);
        } catch (AttestationException notACanonicalKey) {
            // the cause is not kept: the message of a base64 failure inside it names a character of the key text
            throw new HostKeyException(Reason.CORRUPT, null);
        }
    }

    private static PublicKey publicKey(String base64) {
        try {
            return PublicKeys.decode(base64);
        } catch (AttestationException failure) {
            throw new HostKeyException(Reason.CORRUPT, failure);
        }
    }

    /** A fixed message signed with the private key must verify with the public key: the two belong together. */
    private static void requirePair(PrivateKey privateKey, PublicKey publicKey) {
        try {
            Ed25519Jws.requirePair(privateKey, publicKey);
        } catch (AttestationException mismatch) {
            throw new HostKeyException(Reason.KEY_MISMATCH, mismatch);
        }
    }
}
