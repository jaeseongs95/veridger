// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** The data object of {@code artifact_read}; {@code transferUrl} is the address the server gave for the transfer, or null. */
record DownloadPlan(String downloadTicket, long size, String sha256, @Nullable String transferUrl) {

    private static final Pattern HASH_FORMAT = Pattern.compile("[0-9a-f]{64}");

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawDownloadPlan(@Nullable String downloadTicket, @Nullable Long size, @Nullable String sha256,
            @Nullable String transferUrl) {
    }

    /**
     * Reads the data object.
     *
     * @throws tools.jackson.core.JacksonException when the text is no such object
     * @throws IllegalArgumentException            when the object lacks a part or has one of another form; the message says so
     */
    static DownloadPlan read(JsonMapper json, String text) {
        // the JSON text null is read as no object at all
        RawDownloadPlan plan = json.readerFor(RawDownloadPlan.class).readValue(text);
        if (plan == null || plan.size() == null || plan.size() < 0 || plan.sha256() == null
                || !HASH_FORMAT.matcher(plan.sha256()).matches() || TransferHttp.invalidTicket(plan.downloadTicket())) {
            throw new IllegalArgumentException("expected a valid artifact_read plan");
        }
        return new DownloadPlan(Objects.requireNonNull(plan.downloadTicket()), plan.size(), plan.sha256(),
                plan.transferUrl());
    }
}
