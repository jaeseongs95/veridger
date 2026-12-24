// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.ai.mcp.annotation.McpTool;
import org.veridger.testing.HandlerShape;

/**
 * The shape ARC-021 asks of a tool adapter: every {@code @McpTool} method calls exactly one method of an application service
 * and branches nowhere. The reading of the class files is {@link HandlerShape} (the same code that holds the handlers of the
 * admin web to the rule, with the same reach: {@link HandlerShape.Options#strict}); this class only says which methods are the
 * tools. The walk starts at the tool and follows its lambdas, its method references, the other methods of the tool class that it
 * calls (a private helper), and the methods of the classes of the module that {@code collaborator} names (the conversions of the
 * wire types, the records of the answers, the tickets): those may branch, as a conversion at the boundary does, but a tool that
 * goes through one of them to an application service fails.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ToolAdapterShape {

    private static final Predicate<Method> IS_TOOL = method -> method.isAnnotationPresent(McpTool.class);

    /**
     * @param adapters the tool adapter classes
     * @param service tells by the binary name of a class whether it is an application service
     * @param collaborator tells by the binary name of a class whether it is a presentation class of the module
     * @return one text per fault, naming the tool method; empty when every tool method is as ARC-021 asks
     */
    static List<String> problems(Collection<Class<?>> adapters, Predicate<String> service,
            Predicate<String> collaborator) {
        return HandlerShape.problems(adapters, IS_TOOL, service, HandlerShape.Options.strict(collaborator));
    }

    /** The number of {@code @McpTool} methods of the classes. */
    static long toolCount(Collection<Class<?>> adapters) {
        return adapters.stream().flatMap(adapter -> Arrays.stream(adapter.getDeclaredMethods())).filter(IS_TOOL).count();
    }
}
