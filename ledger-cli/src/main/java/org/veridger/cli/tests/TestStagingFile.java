// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.CliPaths;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.attachment.TestUploadClient;
import org.veridger.files.PathGuards;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The file named by {@code --staging}: the answer of {@code ledger_test_results} or {@code ledger_test_sync} called with
 * {@code upload}, saved as it came (the whole result, its data object, or only its {@code upload} object). It holds the signed ticket of the staged file, which is never
 * taken from an argument of the command line, where it would stay in the process list, the shell history and the log of a tool
 * call. No message holds a byte of the ticket.
 */
final class TestStagingFile {

    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final int MAX_TICKET_LENGTH = 2048;
    private static final int MAX_BYTES = 65_536;

    private TestStagingFile() {
    }

    static TestUploadClient.Staging read(String raw, JsonMapper json) {
        Path path = CliPaths.input(raw, ErrorCode.TESTS_STAGING_INVALID);
        JsonNode root;
        try {
            String body = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(PathGuards.readPlainFile(path, MAX_BYTES))).toString();
            root = json.readTree(body.startsWith("﻿") ? body.substring(1) : body);
        } catch (IOException | JacksonException unreadable) {
            throw new UsageException(ErrorCode.TESTS_STAGING_INVALID, unreadable, path.toString());
        }
        JsonNode upload = upload(root);
        String ingestId = text(upload, "ingest_id");
        String sha256 = text(upload, "sha256");
        String ticket = text(upload, "ticket");
        JsonNode size = upload == null ? null : upload.get("size");
        if (ingestId == null || !ID.matcher(ingestId).matches() || sha256 == null || !SHA256.matcher(sha256).matches()
                || ticket == null || ticket.length() > MAX_TICKET_LENGTH || !TICKET.matcher(ticket).matches()
                || size == null || !size.canConvertToLong() || size.asLong() < 1) {
            throw new UsageException(ErrorCode.TESTS_STAGING_INVALID, path.toString());
        }
        return new TestUploadClient.Staging(ingestId, size.asLong(), sha256, ticket, text(upload, "transfer_url"));
    }

    /** The {@code upload} object of the answer, wherever it was saved from. */
    private static @Nullable JsonNode upload(@Nullable JsonNode root) {
        if (root == null || !root.isObject()) {
            return null;
        }
        if (root.get("upload") != null && root.get("upload").isObject()) {
            return root.get("upload");
        }
        JsonNode data = root.get("data");
        if (data != null && data.isObject() && data.get("upload") != null && data.get("upload").isObject()) {
            return data.get("upload");
        }
        return root;
    }

    private static @Nullable String text(@Nullable JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }
}
