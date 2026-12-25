// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** The data object of {@code artifact_begin}; {@code transferUrl} is the address the server gave for the transfer, or null. */
record Staging(String attachmentId, List<StagedFile> files, @Nullable String transferUrl) {

    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /** One file of the bundle, with the ticket of its transfer. */
    record StagedFile(int seq, String uploadId, String uploadTicket) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawStaging(@Nullable String attachmentId, @Nullable List<@Nullable RawStagedFile> files,
            @Nullable String transferUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawStagedFile(@Nullable Integer seq, @Nullable String uploadId, @Nullable String uploadTicket) {
    }

    /**
     * Reads the data object for a bundle of {@code expected} files.
     *
     * @throws tools.jackson.core.JacksonException when the text is no such object
     * @throws IllegalArgumentException            when the object is not the one of the bundle; the message says why
     */
    static Staging read(JsonMapper json, String text, int expected) {
        // the JSON text null is read as no object at all
        RawStaging staging = json.readerFor(RawStaging.class).readValue(text);
        if (staging == null || invalidId(staging.attachmentId()) || staging.files() == null
                || staging.files().size() != expected) {
            throw new IllegalArgumentException("staged attachment does not match the file list");
        }
        Set<String> ids = new HashSet<>();
        List<StagedFile> validated = new ArrayList<>(expected);
        for (int index = 0; index < expected; index++) {
            RawStagedFile entry = staging.files().get(index);
            if (entry == null || entry.seq() == null || entry.seq() != index || invalidId(entry.uploadId())
                    || TransferHttp.invalidTicket(entry.uploadTicket()) || !ids.add(entry.uploadId())) {
                throw new IllegalArgumentException("staging entries must have unique upload IDs in file sequence order");
            }
            validated.add(new StagedFile(entry.seq(), entry.uploadId(), entry.uploadTicket()));
        }
        return new Staging(staging.attachmentId(), List.copyOf(validated), staging.transferUrl());
    }

    private static boolean invalidId(@Nullable String id) {
        return id == null || !ID.matcher(id).matches();
    }
}
