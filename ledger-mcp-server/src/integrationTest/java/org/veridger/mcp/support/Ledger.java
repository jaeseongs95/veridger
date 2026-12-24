// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ReadOutputs;

/** Reads of the ledger through the read tools, for the cases that check what was (not) written. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Ledger {

    public static String uploadEvidence(McpSession session, String author) {
        byte[] bytes = "Integration test evidence".getBytes(StandardCharsets.UTF_8);
        var upload = session.ok("artifact_begin", AttachmentCalls.Begin.of(UUID.randomUUID().toString(),
                "evidence.txt", "text/plain", bytes, author), AttachmentOutputs.Begun.class);
        session.ok("artifact_chunk", AttachmentCalls.Chunk.of(upload.files().getFirst().uploadId(), 0, bytes, author),
                AttachmentOutputs.Received.class);
        return session.ok("artifact_finish", new AttachmentCalls.Finish(upload.attachmentId(), author),
                AttachmentOutputs.Finished.class).attachmentId();
    }

    public static Args withAttachment(McpSession session, Object request, String attachmentId) {
        return Args.from(session.mapper(), request).with("attachment_id", attachmentId);
    }

    /** Every history row of the project (the tests keep a project small enough for one page). */
    public static List<ReadOutputs.History> history(McpSession session, String project) {
        ReadOutputs.Items<ReadOutputs.History> page = session.readItems(
                session.call("ledger_history", Calls.History.of(project)), ReadOutputs.History.class);
        return page.items();
    }

    /**
     * An attachment of the author with no file in it, written straight to the database: enough for a record that names it. A test
     * that reads the file, or that is about the upload, uploads one ({@link #uploadEvidence}).
     */
    public static String attachmentOf(Scenario scenario, String author) {
        return attachmentOf(scenario.bean(TransactionTemplate.class), scenario.bean(AttachmentRepository.class), author);
    }

    /** The same for a test that has no project of its own. */
    public static String attachmentOf(ApplicationContext context, String author) {
        return attachmentOf(context.getBean(TransactionTemplate.class), context.getBean(AttachmentRepository.class),
                author);
    }

    private static String attachmentOf(TransactionTemplate transaction, AttachmentRepository attachments, String author) {
        String id = UUID.randomUUID().toString();
        Attachment row = new Attachment(id, AuthorId.of(author), Instant.parse("2026-11-05T09:00:00Z"));
        transaction.executeWithoutResult(_ -> attachments.insert(row));
        return id;
    }

    /** How many write receipts hold exactly this operation key (a refused call leaves none, a replay still one). */
    public static long receipts(Scenario scenario, String operationKey) {
        return receipts(scenario.bean(JdbcClient.class), operationKey);
    }

    /** The same for a test that has no project of its own. */
    public static long receipts(ApplicationContext context, String operationKey) {
        return receipts(context.getBean(JdbcClient.class), operationKey);
    }

    private static long receipts(JdbcClient jdbc, String operationKey) {
        return jdbc.sql("SELECT COUNT(*) FROM request_receipt WHERE operation_key = ?")
                .param(operationKey).query(Long.class).single();
    }

    /** How many write receipts this author holds under exactly this operation key (the key is per author: 0 or 1). */
    public static long receipts(Scenario scenario, String author, String operationKey) {
        return scenario.bean(JdbcClient.class)
                .sql("SELECT COUNT(*) FROM request_receipt WHERE author_id = ? AND operation_key = ?")
                .param(author).param(operationKey).query(Long.class).single();
    }

    /** The operations ({@code SAVE}, {@code BATCH}, ...) of the receipts that hold exactly this operation key, in any order. */
    public static List<String> receiptOperations(Scenario scenario, String operationKey) {
        return scenario.bean(JdbcClient.class).sql("SELECT operation FROM request_receipt WHERE operation_key = ?")
                .param(operationKey).query((row, _) -> row.getString("operation")).list();
    }

    /**
     * How many writes were made with this operation key as the caller sent it: 1 when a receipt is held under the key itself,
     * otherwise 0. A single write holds its receipt under its key. So does a batch (operation {@code BATCH}); the receipts of
     * its operations are held under keys derived from the batch key. A receipt under the key itself is therefore the mark of
     * a write for every write tool.
     */
    public static long writes(Scenario scenario, String operationKey) {
        return receipts(scenario, operationKey) > 0 ? 1 : 0;
    }

    /** How many write receipts the author holds, for a call that has no key of its own to look for (it must change nothing). */
    public static long receiptsOf(Scenario scenario, String author) {
        return scenario.bean(JdbcClient.class).sql("SELECT COUNT(*) FROM request_receipt WHERE author_id = ?")
                .param(author).query(Long.class).single();
    }

    /** The item of {@code ledger_get} for the id, or the ids that are not found. */
    public static ReadOutputs.Got get(McpSession session, String... ids) {
        return session.ok("ledger_get", new Calls.Ids(List.of(ids)), ReadOutputs.Got.class);
    }
}
