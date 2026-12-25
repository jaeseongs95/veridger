// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;

/**
 * Verifies that a {@code SHA256SUMS} manifest is the one the release key signed, parses it, and verifies downloaded
 * artifacts against it with constant-time SHA-256 comparison.
 */
public final class ChecksumVerifier {

    private static final int BUFFER_SIZE = 16_384;
    private static final Pattern HEX_64 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern LINE_END = Pattern.compile("\\r?(?:\\n|\\z)");
    private static final Pattern BLANK_OR_COMMENT = Pattern.compile("[ \\t]*(?:#.*)?", Pattern.DOTALL);
    private static final Pattern ENTRY = Pattern.compile("[ \\t]*([0-9a-fA-F]{64})[ \\t]+\\*?([A-Za-z0-9._-]+)[ \\t]*");

    private static final String RELEASE_LINE = "# veridger-release ";

    /**
     * The second line of a signed manifest: {@code # veridger-required-schema V<n>}, the highest schema file
     * ({@code V<n>__*.sql}) the release carries, written by the release workflow. Nine digits at most, so it is an int.
     */
    private static final Pattern REQUIRED_SCHEMA_LINE = Pattern.compile("# veridger-required-schema V([1-9][0-9]{0,8})");

    /**
     * The verifier of the signature with the pinned release key. It is made here and never injected, so that no other
     * {@link ReleaseSignatureVerifier} bean of the context can replace the pinned key, and no other key can be trusted.
     */
    private final ReleaseSignatureVerifier signatures =
            new ReleaseSignatureVerifier(ReleaseSignatureVerifier.RELEASE_PUBLIC_KEY);

    /**
     * Verifies the signature {@code SHA256SUMS.sig} of the manifest; nothing of the manifest is read before this passes.
     *
     * @throws IOException when the signature is missing, invalid, or not made with the release key
     */
    public void verifyManifestSignature(byte[] manifest, byte[] signature) throws IOException {
        signatures.verify(manifest, signature);
    }

    /**
     * Verifies that the first line of the signed manifest is {@code # veridger-release <tag>} with the expected tag. The line
     * binds the signature to one release: the signed files of an older release cannot be put into a newer one. Call it after
     * {@link #verifyManifestSignature}.
     *
     * @throws IOException when the line is missing or names another release
     */
    public void verifyManifestRelease(String manifest, String expectedTag) throws IOException {
        String first = manifest.split("\\R", 2)[0];
        if (!Objects.equals(RELEASE_LINE + expectedTag, first)) {
            throw new IOException("SHA256SUMS does not name release " + expectedTag + " in its first line");
        }
    }

    /**
     * The schema version the release needs: the {@code n} of the second line {@code # veridger-required-schema V<n>} of the
     * signed manifest. The line is signed with the rest of the file, so it is read only after
     * {@link #verifyManifestSignature} and {@link #verifyManifestRelease} passed. No line, or a line of another form, is a
     * failure: a release that does not say which schema it needs is not installed.
     *
     * @throws IOException when the second line is missing or is not {@code # veridger-required-schema V<n>}
     */
    public int requiredSchema(String manifest) throws IOException {
        String[] lines = manifest.split("\\R", 3);
        Matcher matcher = REQUIRED_SCHEMA_LINE.matcher(lines.length > 1 ? lines[1] : "");
        if (!matcher.matches()) {
            throw new IOException("SHA256SUMS does not name the schema version of the release in its second line");
        }
        return Integer.parseInt(matcher.group(1));
    }

    /**
     * Parses a standard {@code sha256sum} manifest into a map of filename to lowercase 64-char hex digest. This is the one
     * parser of a release manifest in Java; the installers in {@code deploy/} run without Java and follow the same rule.
     *
     * @throws IllegalArgumentException when a line has another form, names no plain file ({@code .}, {@code ..}, a device name),
     *         or names a file that an earlier line named (also in another case, which is the same file on Windows)
     */
    public Map<String, String> parseManifest(String text) {
        Map<String, String> digests = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (String line : LINE_END.split(text)) {
            if (BLANK_OR_COMMENT.matcher(line).matches()) {
                continue;
            }
            Matcher matcher = ENTRY.matcher(line);
            if (!matcher.matches()) {
                throw new IllegalArgumentException("malformed line in SHA256SUMS manifest");
            }
            String name = plainName(matcher.group(2));
            if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("duplicate entry in SHA256SUMS manifest: " + name);
            }
            digests.put(name, matcher.group(1).toLowerCase(Locale.ROOT));
        }
        return Map.copyOf(digests);
    }

    private static String plainName(String name) {
        try {
            return PinnedDirectory.requireChildName(name);
        } catch (InvalidPathException unsafe) {
            throw new IllegalArgumentException("malformed line in SHA256SUMS manifest", unsafe);
        }
    }

    /** Computes the lowercase SHA-256 hex digest of {@code file}, a regular file that is no link. */
    public String sha256(Path file) throws IOException {
        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[BUFFER_SIZE];
        requireRegularFile(file);
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            // Windows opens a link itself instead of refusing it, so the kind is read again once the file is open
            requireRegularFile(file);
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void requireRegularFile(Path file) throws IOException {
        if (!PathGuards.requireNotLink(file).isRegularFile()) {
            throw new IOException("not a regular file: " + file.getFileName());
        }
    }

    /**
     * Verifies {@code file} matches {@code expectedHex} in constant time; returns the verified lowercase hex digest.
     *
     * @throws ChecksumMismatchException when the digest of the file is another one
     * @throws IOException when the expected digest is malformed or the file cannot be read
     */
    public String verify(Path file, @Nullable String expectedHex) throws IOException {
        requireDigest(expectedHex);
        String actual = sha256(file);
        verifyDigest(String.valueOf(file.getFileName()), actual, expectedHex);
        return actual;
    }

    /**
     * Verifies in constant time that {@code actualHex}, the digest that was computed while {@code fileName} was copied, is
     * {@code expectedHex}.
     *
     * @throws ChecksumMismatchException when it is another one
     * @throws IOException when the expected digest is malformed
     */
    public void verifyDigest(String fileName, String actualHex, @Nullable String expectedHex) throws IOException {
        byte[] expectedBytes = requireDigest(expectedHex).toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = actualHex.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
            throw new ChecksumMismatchException("SHA-256 checksum mismatch for " + fileName);
        }
    }

    private static String requireDigest(@Nullable String expectedHex) throws IOException {
        if (expectedHex == null || !HEX_64.matcher(expectedHex).matches()) {
            throw new IOException("expected SHA-256 digest is missing or malformed");
        }
        return expectedHex;
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 algorithm is not available", impossible);
        }
    }
}
