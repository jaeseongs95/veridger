// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.springframework.ai.mcp.annotation.McpTool;

/**
 * The shape ARC-021 asks of a tool adapter, read from the class files: every {@code @McpTool} method calls exactly one
 * method of an application service and branches nowhere (no {@code if}, no conditional expression, no loop, no
 * {@code switch}). What the method hands the call and what it does with the answer is conversion at the boundary, written
 * without a branch in the tool method; a conversion that has to look at a value (a missing entry, a flag) is a method of
 * its own that the tool calls, and a check of the input or a choice between two services is a method of the service.
 *
 * <p>The body of the method, the bodies of the lambdas it holds ({@code lambda$name$n}), and the method references it
 * makes are looked at. A call of a method of a type that the {@code service} test names counts as the call of a service
 * method (a constructor does not: a record of the application is a value); a call of anything else (the mapper of the
 * answer, a ticket) is not counted.
 */
final class ToolAdapterShape {

    private ToolAdapterShape() {
    }

    /**
     * @param adapters the tool adapter classes
     * @param service tells by the binary name of a class whether it is an application service
     * @return one text per fault, naming the tool method; empty when every tool method is as ARC-021 asks
     */
    static List<String> problems(Collection<Class<?>> adapters, Predicate<String> service) {
        List<String> problems = new ArrayList<>();
        for (Class<?> adapter : adapters) {
            ClassModel model = ClassFile.of().parse(bytesOf(adapter));
            for (Method method : adapter.getDeclaredMethods()) {
                if (method.isAnnotationPresent(McpTool.class)) {
                    problems.addAll(problemsOf(adapter.getSimpleName() + "." + method.getName(), method.getName(),
                            model, service));
                }
            }
        }
        return problems;
    }

    /** The number of {@code @McpTool} methods of the classes. */
    static long toolCount(Collection<Class<?>> adapters) {
        return adapters.stream().flatMap(adapter -> Arrays.stream(adapter.getDeclaredMethods()))
                .filter(method -> method.isAnnotationPresent(McpTool.class)).count();
    }

    private static List<String> problemsOf(String label, String methodName, ClassModel model,
            Predicate<String> service) {
        List<String> calls = new ArrayList<>();
        List<String> branches = new ArrayList<>();
        String lambdaPrefix = "lambda$" + methodName + "$";
        for (MethodModel candidate : model.methods()) {
            String name = candidate.methodName().stringValue();
            if (Objects.equals(name, methodName) || name.startsWith(lambdaPrefix)) {
                candidate.code().ifPresent(code -> {
                    for (CodeElement element : code.elementList()) {
                        collect(element, service, calls, branches);
                    }
                });
            }
        }
        List<String> problems = new ArrayList<>();
        if (calls.size() != 1) {
            problems.add(label + " calls " + calls.size() + " application-service methods, not exactly one " + calls);
        }
        if (!branches.isEmpty()) {
            problems.add(label + " branches (" + String.join(", ", branches) + ")");
        }
        return problems;
    }

    private static void collect(CodeElement element, Predicate<String> service, List<String> calls,
            List<String> branches) {
        if (element instanceof InvokeInstruction call) {
            String owner = call.owner().asInternalName().replace('/', '.');
            String name = call.name().stringValue();
            if (!Objects.equals("<init>", name) && service.test(owner)) {
                calls.add(simple(owner) + "." + name);
            }
        } else if (element instanceof InvokeDynamicInstruction dynamic) {
            for (LoadableConstantEntry argument : dynamic.invokedynamic().bootstrap().arguments()) {
                if (argument instanceof MethodHandleEntry handle) {
                    String owner = handle.reference().owner().asInternalName().replace('/', '.');
                    if (service.test(owner)) {
                        calls.add(simple(owner) + "." + handle.reference().name().stringValue());
                    }
                }
            }
        } else if (element instanceof BranchInstruction branch) {
            branches.add(branch.opcode().name());
        } else if (element instanceof TableSwitchInstruction || element instanceof LookupSwitchInstruction) {
            branches.add("switch");
        }
    }

    private static String simple(String binaryName) {
        return binaryName.substring(binaryName.lastIndexOf('.') + 1);
    }

    private static byte[] bytesOf(Class<?> type) {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("no class file for " + type.getName());
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
