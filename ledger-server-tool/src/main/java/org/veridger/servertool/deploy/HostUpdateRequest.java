// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Pattern;
import org.veridger.release.SemVer;

/**
 * Parsed, strictly validated {@code request.properties} written by the admin web update queue.
 *
 * @param targetVersion target release version ({@code MAJOR.MINOR.PATCH})
 * @param tagName release tag ({@code vMAJOR.MINOR.PATCH})
 * @param sha256ByJar lowercase 64-char SHA-256 hex digest keyed by server JAR filename
 * @param requestedBy optional requester label recorded by the queue
 * @param requestedAt optional ISO-8601 timestamp recorded by the queue
 */
public record HostUpdateRequest(
        SemVer targetVersion,
        String tagName,
        Map<String, String> sha256ByJar,
        String requestedBy,
        String requestedAt) {

    private static final Pattern STRICT_VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+$");
    private static final Pattern HEX_64 = Pattern.compile("^[0-9a-fA-F]{64}$");

    public HostUpdateRequest {
        Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(tagName, "tagName");
        Objects.requireNonNull(sha256ByJar, "sha256ByJar");
        Objects.requireNonNull(requestedBy, "requestedBy");
        Objects.requireNonNull(requestedAt, "requestedAt");
        sha256ByJar = Map.copyOf(sha256ByJar);
    }

    /**
     * Parses raw UTF-8 bytes of {@code request.properties}, stripping an optional leading UTF-8 BOM and rejecting
     * malformed encodings, invalid versions, mismatched tags, or missing/malformed JAR digests.
     */
    public static HostUpdateRequest parse(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > HostUpdateApplyOptions.MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("request.properties exceeds size cap");
        }
        String text = decodeUtf8(bytes);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        Properties properties = new Properties();
        try (Reader reader = new StringReader(text)) {
            properties.load(reader);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed request.properties", malformed);
        }
        String rawVersion = properties.getProperty("targetVersion", "").strip();
        if (!STRICT_VERSION.matcher(rawVersion).matches()) {
            throw new IllegalArgumentException("invalid targetVersion in request.properties");
        }
        SemVer version = SemVer.parse(rawVersion)
                .orElseThrow(() -> new IllegalArgumentException("invalid targetVersion in request.properties"));
        String expectedTag = "v" + version.text();
        String rawTag = properties.getProperty("tagName", "").strip();
        if (!rawTag.isEmpty() && !Objects.equals(expectedTag, rawTag)) {
            throw new IllegalArgumentException("tagName does not match targetVersion in request.properties");
        }
        Map<String, String> digests = new LinkedHashMap<>();
        for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
            String rawDigest = properties.getProperty("sha256." + jar, "").strip();
            if (!HEX_64.matcher(rawDigest).matches()) {
                throw new IllegalArgumentException("missing or invalid sha256 digest for " + jar);
            }
            digests.put(jar, rawDigest.toLowerCase(Locale.ROOT));
        }
        String requestedBy = properties.getProperty("requestedBy", "").strip();
        String requestedAt = properties.getProperty("requestedAt", "").strip();
        return new HostUpdateRequest(version, expectedTag, digests, requestedBy, requestedAt);
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("request.properties is not valid UTF-8", invalid);
        }
    }
}
