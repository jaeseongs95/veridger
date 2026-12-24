// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The contract vectors that the hook and the server share: JSON files under {@code contract/} of this test fixture.
 * The hook (a Spring free jar that depends on the attestation module only) and the server are two programs that each
 * define the author format and the tool names; both test against the same files, so the two definitions cannot drift
 * apart unnoticed. The files are JSON so that the vectors can hold a line feed, a non ASCII character or a null.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ContractVectors {

    /** Authors: {@code valid} is a list of texts, {@code invalid} a list of {@code {value, why}}; a null value is allowed. */
    public static final String AUTHORS = "/contract/author-vectors.json";

    /**
     * Tool names: {@code write} (the 15 write tools that carry the attestation, canonical {@code ledger_<op>}),
     * {@code attachment} (the five that carry it too, canonical {@code artifact-<op>}) and {@code read}; and the lists
     * {@code operationKeyClaim} (the tools whose claim carries the {@code operationKey} argument) and
     * {@code operationKeyArgument} (the tools whose input schema has the required argument {@code operationKey}).
     */
    public static final String WRITE_TOOLS = "/contract/write-tool-vectors.json";

    /**
     * The digest of the arguments of a call that the attestation signs: {@code vectors}, a list of entries with a
     * {@code name}, the expected {@code digest} and either {@code arguments} (the JSON text of the arguments object) or
     * {@code chunk} (the arguments of an attachment chunk, whose {@code data} is {@code unit} repeated {@code units} times).
     * The hook computes the digest it signs and the server computes the one it checks with the same
     * {@code ArgumentsDigest}; both are tested against this file.
     */
    public static final String ARGUMENTS_DIGESTS = "/contract/arguments-digest-vectors.json";

    /** The bytes (UTF-8 JSON) of one of the vector files named by the constants of this class. */
    public static byte[] read(String resource) {
        try (InputStream stream = ContractVectors.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("the contract vector file is missing: " + resource);
            }
            return stream.readAllBytes();
        } catch (IOException failure) {
            throw new UncheckedIOException("cannot read the contract vector file " + resource, failure);
        }
    }
}
