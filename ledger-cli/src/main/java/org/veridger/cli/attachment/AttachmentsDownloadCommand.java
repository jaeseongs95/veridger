// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.CliPaths;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transfers a verified attachment to a caller-chosen file without putting its body on stdout. The signed ticket of the
 * plan ({@code artifact_read}) is the only credential: the file comes from {@code GET /attachments/download} of the server
 * with that ticket in a header, with no MCP connection, no bearer token and no browser sign-in. The server is {@code --url}, else the
 * {@code transferUrl} of the plan (the address the server gave, held to the rules of {@code --url}), else the local server. The size
 * and the SHA-256 of the plan are checked before the file appears at its path.
 */
@Component
public class AttachmentsDownloadCommand implements Command {

    private static final String PLAN = "plan";
    private static final String OUT = "out";
    private static final String URL = "url";
    /** How long the body of the answer may deliver nothing before the transfer is given up. */
    private static final Duration IDLE = Duration.ofSeconds(30);
    /** The slowest download that is waited for, in bytes a second: the whole body has the time of its size at this speed. */
    private static final long SLOWEST_BYTES_PER_SECOND = 16_384;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final int BUFFER_BYTES = 65_536;
    /** The most a plan (the data of {@code artifact_read}) may hold: a few short fields. */
    private static final int MAX_PLAN_BYTES = 65_536;

    private final TransferEndpoint endpoint;
    private final TransferHttp transfer;
    private final JsonMapper json;
    private final CliOutput output;
    private final Duration idleTimeout;

    @Autowired
    AttachmentsDownloadCommand(TransferEndpoint endpoint, TransferHttp transfer, JsonMapper json, CliOutput output) {
        this(endpoint, transfer, json, output, IDLE);
    }

    /** @param idleTimeout how long the body may deliver nothing before the transfer is given up ({@link #IDLE}) */
    AttachmentsDownloadCommand(TransferEndpoint endpoint, TransferHttp transfer, JsonMapper json, CliOutput output,
            Duration idleTimeout) {
        this.endpoint = endpoint;
        this.transfer = transfer;
        this.json = json;
        this.output = output;
        this.idleTimeout = idleTimeout;
    }

    @Override
    public CliCommand name() {
        return CliCommand.ATTACHMENTS_DOWNLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(PLAN, OUT, URL);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path planPath = AttachmentsPrepareCommand.parsePath(CliOptions.required(arguments, PLAN));
        Path target = AttachmentsPrepareCommand.parsePath(CliOptions.required(arguments, OUT)).toAbsolutePath().normalize();
        if (target.getParent() == null || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid(target, "output already exists or is not a file path");
        }
        requirePlainFolder(target.getParent(), target);
        DownloadPlan plan = readPlan(planPath);
        URI base = endpoint.resolve(CliOptions.valueOrNull(arguments, URL), plan.transferUrl());
        save(plan, target, base);
        output.info(json.writeValueAsString(new Saved(target.toString(), plan.size(), plan.sha256())));
    }

    private DownloadPlan readPlan(Path path) {
        RawDownloadPlan plan;
        try {
            // the JSON text null is read as no object at all
            plan = json.readerFor(RawDownloadPlan.class).readValue(CliPaths.readText(path, MAX_PLAN_BYTES));
        } catch (CharacterCodingException badEncoding) {
            throw invalid(path, "file is not valid UTF-8", badEncoding);
        } catch (IOException | JacksonException invalid) {
            throw invalid(path, "expected the artifact_read data object", invalid);
        }
        if (plan == null || plan.size() == null || plan.size() < 0 || plan.sha256() == null
                || !SHA256.matcher(plan.sha256()).matches() || TransferHttp.invalidTicket(plan.downloadTicket())) {
            throw invalid(path, "expected a valid artifact_read plan");
        }
        return new DownloadPlan(Objects.requireNonNull(plan.downloadTicket()), plan.size(), plan.sha256(),
                plan.transferUrl());
    }

    /** Every folder of {@code folder} from the root down is a plain folder: the download never lands behind a link. */
    private static void requirePlainFolder(Path folder, Path target) {
        try {
            PathGuards.requirePlainDirectories(folder, true);
        } catch (IOException refused) {
            throw invalid(target, "the folder of the output is missing or is reached through a link", refused);
        }
    }

    /** Writes the answer to a new file that gets the name {@code target} only when it has the size and the SHA-256 of the plan. */
    private void save(DownloadPlan plan, Path target, URI base) {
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
        try (HttpClient client = TransferHttp.client();
                InputStream body = transfer.send(client, request, base, wholeDownload(plan.size()));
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
        return new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(), reason);
    }

    private static UsageException invalid(Path path, String reason, Throwable cause) {
        return new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, cause, path.toString(), reason);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawDownloadPlan(@Nullable String downloadTicket, @Nullable Long size, @Nullable String sha256,
            @Nullable String transferUrl) {
    }

    private record DownloadPlan(String downloadTicket, long size, String sha256, @Nullable String transferUrl) {
    }

    private record Saved(String path, long size, String sha256) {
    }
}
