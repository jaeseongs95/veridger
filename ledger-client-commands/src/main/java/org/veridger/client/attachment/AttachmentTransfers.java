// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.CliException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The transfers of {@code attachments-upload} and {@code attachments-download} for a program that is no command line: the client hook,
 * which calls {@code artifact_begin} and {@code artifact_read} itself. The rules of the files and of the transfer are those of the
 * commands, because the code is theirs. A transfer goes to the address that the server gave for it, else to the server that the
 * caller names, and never to a server that nobody named.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class AttachmentTransfers {

    private final JsonMapper json;
    private final UploadClient uploads;
    private final DownloadClient downloads;

    /** Makes the transfers with an HTTP client of their own, which lasts as long as they do. */
    public static AttachmentTransfers create(JsonMapper json) {
        TransferEndpoint endpoint = new TransferEndpoint(new InstallDefaults(new PackagedSeed()));
        TransferHttp http = TransferHttp.create(json, HttpConnections.clientOfThisProcess());
        return new AttachmentTransfers(json, new UploadClient(endpoint, http),
                new DownloadClient(endpoint, http, DownloadClient.IDLE));
    }

    /**
     * Reads the files and declares them as {@code artifact_begin} takes them.
     *
     * @throws TransferException if one of them cannot be uploaded
     */
    public List<PreparedFile> prepare(List<Path> files) {
        return told(() -> files.stream().map(file -> PreparedFile.of(file, null)).toList());
    }

    /**
     * Sends the bytes of the files that the server does not have yet.
     *
     * @param begun the data object of the answer of {@code artifact_begin} for exactly these files
     * @throws TransferException if the server does not have all of them afterwards
     */
    public void send(List<Path> files, String begun, URI server) {
        Staging staging = answered(server, () -> Staging.read(json, begun, files.size()));
        told(() -> uploads.sendBundle(files, staging, unlessGiven(staging.transferUrl(), server)));
    }

    /**
     * Fetches one file to {@code target}, where nothing may be yet.
     *
     * @param read the data object of the answer of {@code artifact_read}
     * @throws TransferException if the file is not there afterwards
     */
    public void receive(String read, Path target, URI server) {
        DownloadPlan plan = answered(server, () -> DownloadPlan.read(json, read));
        told(() -> {
            DownloadClient.requireFree(target);
            downloads.save(plan, target, unlessGiven(plan.transferUrl(), server));
            return target;
        });
    }

    /** The server as the address that goes before all others, or nothing when the server gave an address of its own. */
    private static @Nullable String unlessGiven(@Nullable String given, URI server) {
        return given == null || given.isBlank() ? server.toString() : null;
    }

    /** What the server answered, or a failed transfer when the answer is not what the tool gives. */
    private static <T> T answered(URI server, Supplier<T> answer) {
        try {
            return answer.get();
        } catch (IllegalArgumentException | JacksonException another) {
            throw new TransferException(TransferHttp.failed(server, "InvalidAnswer", another));
        }
    }

    private static <T> T told(Supplier<T> transfer) {
        try {
            return transfer.get();
        } catch (CliException failure) {
            throw new TransferException(failure);
        }
    }
}
