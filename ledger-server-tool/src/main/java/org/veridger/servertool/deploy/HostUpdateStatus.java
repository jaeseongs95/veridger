// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Properties;
import org.jspecify.annotations.Nullable;

/**
 * Serialized state written to {@code status.properties} inside {@code <etc>/update}, matching the exact keys and state
 * tokens consumed by the admin web update queue reader.
 *
 * @param state persisted updater state token
 * @param targetVersion release version ({@code MAJOR.MINOR.PATCH}), or empty when unknown
 * @param updatedAt UTC ISO-8601 timestamp ({@code yyyy-MM-ddTHH:mm:ssZ})
 * @param detail sanitized single-line status detail
 */
public record HostUpdateStatus(State state, String targetVersion, String updatedAt, String detail) {

    /** State tokens persisted in {@code status.properties} (mirrors the admin web {@code UpdateStatus.State}). */
    public enum State {
        IDLE,
        STAGING,
        PENDING,
        SUCCEEDED,
        ROLLED_BACK,
        RECOVERY_REQUIRED,
        FAILED,
        UNKNOWN;

        /** Parses a persisted state token, returning {@link #UNKNOWN} for missing or unrecognized values. */
        public static State parse(@Nullable String raw) {
            if (raw != null) {
                for (State candidate : values()) {
                    if (Objects.equals(candidate.name(), raw)) {
                        return candidate;
                    }
                }
            }
            return UNKNOWN;
        }
    }

    private static final int MAX_DETAIL_CHARS = 512;

    public HostUpdateStatus {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(detail, "detail");
    }

    /** Creates a status record stamped at {@code timestamp} truncated to whole seconds in UTC. */
    public static HostUpdateStatus of(State state, String targetVersion, Instant timestamp, String detail) {
        Objects.requireNonNull(timestamp, "timestamp");
        String formattedTime = DateTimeFormatter.ISO_INSTANT.format(timestamp.truncatedTo(ChronoUnit.SECONDS));
        return new HostUpdateStatus(state, targetVersion, formattedTime, sanitizeDetail(detail));
    }

    /**
     * Formats this status as UTF-8 (without BOM) LF-delimited properties matching the host updater contract:
     * backslashes are doubled so Windows paths survive {@link Properties#load(Reader)}.
     */
    public byte[] toPropertiesBytes() {
        String cleanDetail = sanitizeDetail(detail);
        String escapedDetail = cleanDetail.replace("\\", "\\\\");
        String cleanVersion = sanitizeSingleLine(targetVersion);
        String cleanTime = sanitizeSingleLine(updatedAt);
        String payload = "state=" + state.name() + "\n"
                + "targetVersion=" + cleanVersion + "\n"
                + "updatedAt=" + cleanTime + "\n"
                + "detail=" + escapedDetail + "\n";
        return payload.getBytes(StandardCharsets.UTF_8);
    }

    /** Parses UTF-8 bytes of a {@code status.properties} file using strict decoding and {@link Properties#load}. */
    public static HostUpdateStatus parse(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("status.properties is not valid UTF-8", invalid);
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        Properties parsed = new Properties();
        try (Reader reader = new StringReader(text)) {
            parsed.load(reader);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed status.properties", malformed);
        }
        return new HostUpdateStatus(
                State.parse(parsed.getProperty("state", "")),
                parsed.getProperty("targetVersion", ""),
                parsed.getProperty("updatedAt", ""),
                parsed.getProperty("detail", ""));
    }

    static String sanitizeDetail(String raw) {
        String singleLine = sanitizeSingleLine(raw).strip();
        if (singleLine.length() > MAX_DETAIL_CHARS) {
            return singleLine.substring(0, MAX_DETAIL_CHARS);
        }
        return singleLine;
    }

    private static String sanitizeSingleLine(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
