// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.mcp.tool.ToolAdapter;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Tool adapters of the tests, wired as Spring {@link ToolAdapter} beans in {@code RuntimeToolTest}. They are real
 * adapters (the same kind of class as the tools of the server), not stand-ins: one that works and two that fail in the
 * way an unexpected runtime exception or the database fails, with texts that must never reach a model.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProbeTools {

    /** The text that an unexpected failure carries and that no result may contain. */
    public static final String SECRET_DETAIL = "boom: SELECT secret FROM vault";

    /** The text of a database failure that no result may contain. */
    public static final String SQL_DETAIL = "could not execute statement [insert into history values (?)] HISTORY_PK";

    /** What the working probe tool answers. */
    public record Pong(@JsonProperty("answer") String answer) {
    }

    /** A tool that works. */
    public static class Working implements ToolAdapter {

        @Override
        public String toolName() {
            return "probe_ping";
        }

        @McpTool(name = "probe_ping", description = "Answers pong. A tool added while the server runs.",
                generateOutputSchema = true)
        public Pong ping() {
            return new Pong("pong");
        }
    }

    /** A tool whose method throws a RuntimeException. */
    public static class Defective implements ToolAdapter {

        @Override
        public String toolName() {
            return "probe_defect";
        }

        @McpTool(name = "probe_defect", description = "Fails with an unexpected exception.",
                generateOutputSchema = true)
        public Pong fail() {
            throw new IllegalStateException(SECRET_DETAIL);
        }
    }

    /** A tool whose method throws the exception that a database integrity violation causes. */
    public static class Violating implements ToolAdapter {

        @Override
        public String toolName() {
            return "probe_integrity";
        }

        @McpTool(name = "probe_integrity", description = "Fails with a database integrity violation.",
                generateOutputSchema = true)
        public Pong fail() {
            throw new DataIntegrityViolationException(SQL_DETAIL);
        }
    }
}
