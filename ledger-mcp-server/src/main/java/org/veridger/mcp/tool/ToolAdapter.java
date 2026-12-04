// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

/**
 * Single-tool MCP adapter contract. Each production implementation class exposes exactly one {@code @McpTool}
 * method whose name matches {@link #toolName()}.
 *
 * <p>The catalog finds all tools through this interface, binds their arguments and registers them. Keeping one
 * dedicated class per MCP tool enables per-tool SHA-256 fingerprinting of the tool class source and its I/O
 * contract so description review is enforced specifically for tools whose implementation or contract changed.
 */
public interface ToolAdapter {

    /** The canonical MCP tool name exposed by this adapter (matches its single {@code @McpTool} name). */
    String toolName();
}
