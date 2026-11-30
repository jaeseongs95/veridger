// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.archfixture;

import java.util.List;
import org.veridger.mcp.tool.ToolAdapter;
import org.springframework.ai.mcp.annotation.McpTool;

/**
 * A tool adapter that does what a tool must never do (ARC-021): it calls two service methods, it branches on its input,
 * it branches inside a lambda, and it names a second service method by a method reference. {@code clean} is the one that
 * is as it should be. It exists only so that the architecture rule can be shown to fail on each of them; it is not a bean.
 */
public final class FatTool implements ToolAdapter {

    private final FixtureService service = new FixtureService();

    @McpTool(name = "fixture_clean", description = "one call, no branch")
    public String clean(String value) {
        return service.first(value);
    }

    @McpTool(name = "fixture_two_calls", description = "two calls")
    public String twoCalls(String value) {
        return service.second(service.first(value));
    }

    @McpTool(name = "fixture_branch", description = "one call, a branch")
    public String branch(String value, Boolean flag) {
        if (Boolean.TRUE.equals(flag)) {
            return service.first(value);
        }
        return null;
    }

    @McpTool(name = "fixture_ternary", description = "one call, a conditional expression")
    public String ternary(String value, Boolean flag) {
        return service.first(Boolean.TRUE.equals(flag) ? value : "");
    }

    @McpTool(name = "fixture_lambda_branch", description = "one call, a branch in a lambda")
    public List<String> lambdaBranch(List<String> values) {
        return values.stream().map(value -> value == null ? "" : service.first(value)).toList();
    }

    @McpTool(name = "fixture_method_reference", description = "one call, one more by a method reference")
    public List<String> methodReference(String value, List<String> values) {
        values.stream().map(service::second).toList();
        return List.of(service.first(value));
    }

    @McpTool(name = "fixture_no_call", description = "no call")
    public String noCall(String value) {
        return value;
    }
}
