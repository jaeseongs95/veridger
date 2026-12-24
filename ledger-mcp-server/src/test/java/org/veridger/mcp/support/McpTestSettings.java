// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The configuration properties of the MCP test contexts: a quiet log, the test token of the agents and a fast poll of
 * the common-code revision. The database is not set here: each context gets a database of its own on the PostgreSQL of
 * the test PC, copied from the migrated template of the test platform ({@code ClonedDatabaseConfiguration}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class McpTestSettings {

    /** The bearer token of the test server (a test value, not a secret). */
    public static final String TOKEN = "test-token-0123456789-abcdefghij";

    /** The poll interval of the common-code revision in the tests, as a Boot duration. */
    public static final String POLL = "200ms";

    public static final String QUIET_BANNER = "spring.main.banner-mode=off";
    public static final String QUIET_LOG = "logging.level.root=WARN";
    public static final String NO_JMX = "spring.jmx.enabled=false";
    public static final String TOKEN_PROPERTY = "ledger.mcp.token=" + TOKEN;
    public static final String POLL_PROPERTY = "ledger.mcp.code-poll-interval=" + POLL;

    /** The one browser origin the test server allows (an Origin of any other page is refused). */
    public static final String ALLOWED_ORIGIN = "http://allowed.example";
    public static final String ORIGIN_PROPERTY = "ledger.mcp.allowed-origins=" + ALLOWED_ORIGIN;

    /**
     * The settings of the attachments. Their values are made per context by {@code AttachmentTestInitializer} (a temporary
     * folder and a key of its own), so only the names are constants here.
     */
    public static final String ATTACHMENTS_DIRECTORY = "ledger.attachments.directory";
    public static final String ATTACHMENTS_KEY_DIRECTORY = "ledger.attachments.key-directory";
    public static final String ATTACHMENTS_ACTIVE_KEY_ID = "ledger.attachments.active-key-id";

    /**
     * The owner's switch of {@code artifact_chunk} (off in a real installation). The test contexts turn it on, because many tests move
     * bytes through that tool; {@code AttachmentTestInitializer} sets it with the lowest priority, so a test class that states the
     * setting itself (an {@code @TestPropertySource}) wins.
     */
    public static final String ATTACHMENTS_MCP_CHUNKS = "ledger.attachments.transfer.mcp-chunks";
    public static final String ATTACHMENTS_TRANSFER_URL = "ledger.attachments.transfer.url";

    /** The host names the test server allows in the Host header (the defaults of the server). */
    public static final String ALLOWED_HOST = "localhost";
}
