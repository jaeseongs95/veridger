// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.archfixture;

import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.mcp.tool.ToolAdapter;
import org.springframework.ai.mcp.annotation.McpTool;

/**
 * A tool adapter that does what a tool must never do (ARC-021). It calls two service methods, also through a method
 * reference, a private helper and a class of the module, or it calls none. It branches on its input, inside a lambda and
 * inside a private helper, also in a lambda of the helper. {@code clean}, {@code cleanPresenter} and {@code cleanHelper} are
 * the ones that are as they should be. It exists only so that the architecture rule can be shown to fail on each of them; it
 * is not a bean.
 */
public final class FatTool implements ToolAdapter {

    @Override
    public String toolName() {
        return "fixture";
    }

    private final FixtureService service = new FixtureService();
    private final FixturePresenter presenter = new FixturePresenter();

    @McpTool(name = "fixture_clean", description = "one call, no branch")
    public String clean(String value) {
        return service.first(value);
    }

    @McpTool(name = "fixture_clean_presenter", description = "one call, the answer shown by a class of the module")
    public String cleanPresenter(String value) {
        return presenter.show(service.first(value));
    }

    @McpTool(name = "fixture_clean_helper", description = "one call, the input converted by a helper without a branch")
    public String cleanHelper(String value) {
        return service.first(stripped(value));
    }

    @McpTool(name = "fixture_two_calls", description = "two calls")
    public String twoCalls(String value) {
        return service.second(service.first(value));
    }

    @McpTool(name = "fixture_branch", description = "one call, a branch")
    public @Nullable String branch(String value, Boolean flag) {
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
    public List<String> lambdaBranch(List<@Nullable String> values) {
        return values.stream().map(value -> value == null ? "" : service.first(value)).toList();
    }

    @McpTool(name = "fixture_method_reference", description = "one call, one more by a method reference")
    public List<String> methodReference(String value, List<String> values) {
        List<String> seconds = values.stream().map(service::second).toList();
        return Stream.concat(Stream.of(service.first(value)), seconds.stream()).toList();
    }

    @McpTool(name = "fixture_no_call", description = "no call")
    public String noCall(String value) {
        return value;
    }

    @McpTool(name = "fixture_helper_calls", description = "one call, one more in a private helper")
    public String helperCalls(String value) {
        return service.first(again(value));
    }

    @McpTool(name = "fixture_helper_branch", description = "one call, a conditional expression in a private helper")
    public String helperBranch(String value, Boolean flag) {
        return service.first(choose(value, flag));
    }

    @McpTool(name = "fixture_helper_lambda_branch", description = "one call, a branch in a lambda of a private helper")
    public String helperLambdaBranch(List<@Nullable String> values) {
        return service.first(String.join(",", nonNull(values)));
    }

    @McpTool(name = "fixture_collaborator_calls", description = "one call, one more in a class of the module")
    public String collaboratorCalls(String value) {
        return service.first(presenter.reaching(service, value));
    }

    @McpTool(name = "fixture_collaborator_deeper", description = "no call of its own, the call in a class of the module")
    public String collaboratorDeeper(String value) {
        return presenter.deeper(service, value);
    }

    private static String stripped(String value) {
        return value.strip();
    }

    private String again(String value) {
        return service.second(value);
    }

    private static String choose(String value, Boolean flag) {
        return Boolean.TRUE.equals(flag) ? value : "";
    }

    private static List<String> nonNull(List<@Nullable String> values) {
        return values.stream().map(value -> value == null ? "" : value.strip()).toList();
    }
}
