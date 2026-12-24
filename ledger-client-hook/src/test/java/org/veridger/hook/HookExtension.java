// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * Hands every test method that asks for a {@link HookFixture} (the hook in process), a {@link HookJar} (the built jar
 * as a process) or a {@link TestWorkspace} a fresh one. Fixture and jar of one test share one {@link TestWorkspace}, so
 * they use the same key folder; the workspace (working files and key folder) is deleted when the test ends. The invocations of a
 * parameterized test with {@link OneResident} share one workspace, in which the resident program runs.
 */
final class HookExtension implements ParameterResolver {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(HookExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        Class<?> type = parameter.getParameter().getType();
        return type == HookFixture.class || type == HookJar.class || type == TestWorkspace.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        TestWorkspace workspace = context.getRequiredTestMethod().isAnnotationPresent(OneResident.class)
                ? sharedWorkspace(context.getParent().orElseThrow()) : workspaceOf(context);
        Class<?> type = parameter.getParameter().getType();
        if (type == HookFixture.class) {
            return new HookFixture(workspace.keys());
        }
        if (type == HookJar.class) {
            return jarOf(workspace);
        }
        return workspace;
    }

    private static TestWorkspace workspaceOf(ExtensionContext context) {
        return context.getStore(NAMESPACE).computeIfAbsent(TestWorkspace.class, _ -> new TestWorkspace(), TestWorkspace.class);
    }

    /**
     * The workspace that the invocations of the parameterized test of this context share, with its resident program ready. The
     * store closes the workspace, and so ends the program, also when the start of the program failed.
     */
    private static TestWorkspace sharedWorkspace(ExtensionContext parameterizedTest) {
        TestWorkspace workspace = workspaceOf(parameterizedTest);
        parameterizedTest.getStore(NAMESPACE).computeIfAbsent(OneResident.class, _ -> {
            try {
                jarOf(workspace).prepareResident();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return true;
        }, Boolean.class);
        return workspace;
    }

    private static HookJar jarOf(TestWorkspace workspace) {
        return new HookJar(workspace.work(), workspace.home(), workspace.keys());
    }
}
