// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.archfixture;

import java.util.List;
import java.util.stream.Stream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * A controller that does what a handler must never do (ARC-021): it calls two service methods (also one through a method
 * reference, through a private helper, and through a class of the web module), it calls none, it branches (an {@code if}, a
 * conditional expression, a branch in a lambda, a branch in a private helper). {@code clean} and {@code cleanPresenter} are the
 * ones that are as they should be. It exists only so that the architecture rule can be shown to fail on each of them; it is
 * not a bean.
 */
public final class FatController {

    private final FixtureService service = new FixtureService();
    private final FixturePresenter presenter = new FixturePresenter();

    @GetMapping("/fixture/clean")
    public String clean(String value) {
        return service.first(value);
    }

    @PostMapping("/fixture/clean-presenter")
    public String cleanPresenter(String value) {
        return presenter.show(service.first(value));
    }

    @GetMapping("/fixture/two-calls")
    public String twoCalls(String value) {
        return service.second(service.first(value));
    }

    @GetMapping("/fixture/method-reference")
    public List<String> methodReference(String value, List<String> values) {
        return Stream.concat(values.stream().map(service::second), Stream.of(service.first(value))).toList();
    }

    @GetMapping("/fixture/no-call")
    public String noCall(String value) {
        return value;
    }

    @GetMapping("/fixture/branch")
    public String branch(String value, Boolean flag) {
        if (Boolean.TRUE.equals(flag)) {
            return service.first(value);
        }
        return value;
    }

    @GetMapping("/fixture/ternary")
    public String ternary(String value, Boolean flag) {
        return service.first(Boolean.TRUE.equals(flag) ? value : "");
    }

    @GetMapping("/fixture/lambda-branch")
    public List<String> lambdaBranch(List<String> values) {
        return values.stream().map(value -> value.isEmpty() ? "" : service.first(value)).toList();
    }

    @GetMapping("/fixture/helper-calls")
    public String helperCalls(String value) {
        return service.first(second(value));
    }

    @GetMapping("/fixture/helper-branch")
    public String helperBranch(String value, Boolean flag) {
        return service.first(choose(value, flag));
    }

    @GetMapping("/fixture/collaborator-calls")
    public String collaboratorCalls(String value) {
        return service.first(presenter.reaching(service, value));
    }

    @GetMapping("/fixture/collaborator-deeper")
    public String collaboratorDeeper(String value) {
        return presenter.deeper(service, value);
    }

    private String second(String value) {
        return service.second(value);
    }

    private static String choose(String value, Boolean flag) {
        return Boolean.TRUE.equals(flag) ? value : "";
    }
}
