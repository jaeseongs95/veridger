// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.attestation.Sha256Hex;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;

/**
 * Fetches the file of an attachment to a new file. The signed ticket of the plan ({@code artifact_read}) is the only credential: the
 * file comes from {@code GET /attachments/download} of the server with that ticket in a header, with no MCP connection, no bearer
 * token and no browser sign-in. The size and the SHA-256 of the plan are checked before the file appears at its path.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class DownloadClient {

    /** How long the body of the answer may deliver nothing before the transfer is given up. */
    private static final Duration IDLE = Duration.ofSeconds(30);
    /** The slowest download that is waited for, in bytes a second: the whole body has the time of its size at this speed. */
    private static final long SLOWEST_BYTES_PER_SECOND = 16_384;
    private static final int BUFFER_BYTES = 65_536;

    private final TransferEndpoint endpoint;
    private final TransferHttp transfer;
    /** How long the body may deliver nothing before the transfer is given up ({@link #IDLE}). */
    private final Duration idleTimeout;

    @Autowired
    DownloadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        this(endpoint, transfer, IDLE);
    }

    /** Requires that nothing is at {@code target} and that a download would not land behind a link. */
    static void requireFree(Path target) {
        if (target.getParent() == null || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid(target, "output already exists or is not a file path");
        }
        requirePlainFolder(target.getParent(), target);
    }

    /** Every folder of {@code folder} from the root down is a plain folder: the download never lands behind a link. */
    private static void requirePlainFolder(Path folder, Path target) {
        try {
            PathGuards.requirePlainDirectories(folder, true);
        } catch (IOException refused) {
            throw invalid(target, "the folder of the output is missing or is reached through a link", refused);
        }
    }

    /**
     * Writes the file of the plan to a new file that gets the name {@code target} only when it has the size and the SHA-256 of the
     * plan. The server is {@code urlOption}, else the address of the plan, else the local server ({@link TransferEndpoint}).
     */
    void save(DownloadPlan plan, Path target, @Nullable String urlOption) {
        URI base = endpoint.resolve(urlOption, plan.transferUrl());
        try (PinnedDirectory folder = PinnedDirectory.open(target.getParent())) {
            folder.writeAtomic(target.getFileName().toString(), NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING),
                    out -> {
                        String sha256 = Sha256Hex.stream(digest -> receive(plan, base, target, digest, out));
                        if (!Objects.equals(plan.sha256(), sha256)) {
                            throw differs(target);
                        }
                    });
        } catch (IOException failure) {
            throw invalid(target, "could not store or complete the download", failure);
        }
    }

    private static UsageException differs(Path target) {
        return invalid(target, "downloaded size or SHA-256 does not match");
    }

    /** How long the whole download of {@code size} bytes may take: a body that trickles never holds the command forever. */
    static Duration wholeDownload(long size) {
        return TransferHttp.CALL_TIMEOUT.plusSeconds(size / SLOWEST_BYTES_PER_SECOND);
    }

    /** Streams the answer into {@code sink}: exactly the bytes that the plan declares, and never longer than they may take. */
    private void receive(DownloadPlan plan, URI base, Path target, Sha256Hex.ChunkSink digest, OutputStream sink)
            throws IOException {
        HttpRequest request = TransferHttp.request(TransferHttp.at(base, TransferHttp.DOWNLOAD_PATH))
                .timeout(TransferHttp.CALL_TIMEOUT).header(TransferHeader.DOWNLOAD.wireName(), plan.downloadTicket()).GET()
                .build();
        try (InputStream body = transfer.send(request, base, wholeDownload(plan.size()));
                IdleInput input = new IdleInput(body, idleTimeout)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            long total = 0L;
            for (int read = read(input, buffer, base); read >= 0; read = read(input, buffer, base)) {
                total += read;
                if (total > plan.size()) {
                    throw differs(target);
                }
                digest.update(buffer, 0, read);
                sink.write(buffer, 0, read);
            }
            if (total != plan.size()) {
                throw differs(target);
            }
        }
    }

    private static int read(IdleInput input, byte[] buffer, URI base) {
        try {
            return input.read(buffer);
        } catch (IOException interrupted) {
            throw TransferHttp.failed(base, interrupted.getClass().getSimpleName(), interrupted);
        }
    }

    private static UsageException invalid(Path path, String reason) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(), reason);
    }

    private static UsageException invalid(Path path, String reason, Throwable cause) {
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, path.toString(), reason);
    }
}
