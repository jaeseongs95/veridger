// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * What an attestation says and what the signature covers: who writes ({@code author}, {@code <vendor>:<host id>}),
 * which tool the call is for, the operation key of the call (empty for a call that has none, such as whoami), the digest
 * of the arguments of the call ({@link ArgumentsDigest}), when the hook issued it (UTC epoch seconds), the key that
 * signed it ({@code keyId}, the fingerprint of the host key: the key is the one of the PC, not of the author) and the
 * version of the hook that signed it ({@code clientVersion}, {@link ProductVersion}), which the server compares with its own.
 *
 * <p>Signed bytes (version 5): first the domain line {@code veridger-mcp/attestation/v5} and a line feed. Then follows one field
 * each for client version, author, tool, operation key, arguments digest and key id, written as {@code <UTF-8 byte length in
 * decimal>:<value bytes>} and a line feed. The epoch seconds in decimal and a line feed end the message. The length in front of
 * each value makes the encoding unambiguous whatever characters a value holds. The domain line keeps a signature of this
 * protocol from being valid in another one (the versions before had no client version and are not accepted).
 */
public record AttestationClaims(String author, String tool, String operationKey, String argumentsDigest,
        long issuedAt, String keyId, String clientVersion) {

    /** The first line of every signed message; a new format gets a new line and a new token prefix. */
    static final String DOMAIN = "veridger-mcp/attestation/v5";

    public AttestationClaims(String author, String tool, @Nullable String operationKey, String argumentsDigest, long issuedAt,
            @Nullable String keyId, @Nullable String clientVersion) {
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(operationKey, "operationKey");
        if (!ArgumentsDigest.isWellFormed(argumentsDigest)) {
            throw new IllegalArgumentException("argumentsDigest must be 64 lower-case hex characters");
        }
        if (!PublicKeys.isFingerprint(keyId)) {
            throw new IllegalArgumentException("keyId must be the 64 lower-case hex characters of a key fingerprint");
        }
        if (issuedAt < 0) {
            throw new IllegalArgumentException("issuedAt must not be negative");
        }
        if (clientVersion == null || !ProductVersion.isVersion(clientVersion)) {
            throw new IllegalArgumentException("clientVersion must be a version MAJOR.MINOR.PATCH");
        }
        this.author = author;
        this.tool = tool;
        this.operationKey = operationKey;
        this.argumentsDigest = argumentsDigest;
        this.issuedAt = issuedAt;
        this.keyId = keyId;
        this.clientVersion = clientVersion;
    }

    /** The claims of a hook of this build: the client version is the version of the build ({@link ProductVersion#current}). */
    public AttestationClaims(String author, String tool, @Nullable String operationKey, String argumentsDigest, long issuedAt,
            @Nullable String keyId) {
        this(author, tool, operationKey, argumentsDigest, issuedAt, keyId, ProductVersion.current().text());
    }

    /** The fields of a call that an attestation is bound to, with the token the external contract names them by. */
    public enum Field {
        TOOL("tool"), OPERATION_KEY("operationKey"), ARGUMENTS("arguments");

        private final String token;

        Field(String token) {
            this.token = token;
        }

        /** The name of the field in the error of a binding mismatch ({@code details.field}). */
        public String token() {
            return token;
        }
    }

    /**
     * The first field of the call that these claims were not signed for, checked in the order tool, operation key,
     * arguments; none when the call is what was signed. A call that has no operation key (such as whoami) is one with
     * the empty operation key.
     *
     * @param tool            the tool being called, or {@code null} outside a tool call
     * @param operationKey    the operation key of the call, or {@code null} for a call that has none
     * @param argumentsDigest the digest of the arguments of the call, or {@code null} outside a tool call
     */
    public Optional<Field> firstMismatch(@Nullable String tool, @Nullable String operationKey, @Nullable String argumentsDigest) {
        if (!Objects.equals(tool, this.tool)) {
            return Optional.of(Field.TOOL);
        }
        if (!Objects.equals(operationKey == null ? "" : operationKey, this.operationKey)) {
            return Optional.of(Field.OPERATION_KEY);
        }
        if (!Objects.equals(argumentsDigest, this.argumentsDigest)) {
            return Optional.of(Field.ARGUMENTS);
        }
        return Optional.empty();
    }

    /** The bytes the signature covers. */
    public byte[] signedBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(DOMAIN.getBytes(StandardCharsets.US_ASCII));
        out.write('\n');
        field(out, clientVersion);
        field(out, author);
        field(out, tool);
        field(out, operationKey);
        field(out, argumentsDigest);
        field(out, keyId);
        out.writeBytes(Long.toString(issuedAt).getBytes(StandardCharsets.US_ASCII));
        out.write('\n');
        return out.toByteArray();
    }

    private static void field(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeBytes(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
        out.write(':');
        out.writeBytes(bytes);
        out.write('\n');
    }
}
