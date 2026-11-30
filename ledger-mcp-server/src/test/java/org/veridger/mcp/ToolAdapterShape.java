// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.ai.mcp.annotation.McpTool;
import org.veridger.testing.HandlerShape;

/**
 * The shape ARC-021 asks of a tool adapter: every {@code @McpTool} method calls exactly one method of an application service
 * and branches nowhere. The reading of the class files is {@link HandlerShape} (the same code that holds the handlers of the
 * admin web to the rule); this class only says which methods are the tools and how far the walk goes: the body of the tool and
 * the lambdas and method references it holds ({@link HandlerShape.Options#LAMBDAS_ONLY}), as before the rule was shared.
 */
final class ToolAdapterShape {

    private static final Predicate<Method> IS_TOOL = method -> method.isAnnotationPresent(McpTool.class);

    private ToolAdapterShape() {
    }

    /**
     * @param adapters the tool adapter classes
     * @param service tells by the binary name of a class whether it is an application service
     * @return one text per fault, naming the tool method; empty when every tool method is as ARC-021 asks
     */
    static List<String> problems(Collection<Class<?>> adapters, Predicate<String> service) {
        return HandlerShape.problems(adapters, IS_TOOL, service, HandlerShape.Options.LAMBDAS_ONLY);
    }

    /** The number of {@code @McpTool} methods of the classes. */
    static long toolCount(Collection<Class<?>> adapters) {
        return adapters.stream().flatMap(adapter -> Arrays.stream(adapter.getDeclaredMethods())).filter(IS_TOOL).count();
    }
}
