// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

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
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The shape ARC-021 asks of an adapter at the edge of the application (a tool of the MCP server, a handler of the console),
 * read from the class files: every handler method calls exactly one method of an application service and branches nowhere (no
 * {@code if}, no conditional expression, no loop, no {@code switch}). What the method hands the call and what it does with
 * the answer is conversion at the boundary, written without a branch in the handler; a conversion that has to look at a value
 * is a method of a class of presentation that the handler calls, and a check of the input or a choice between two services is
 * a method of the service.
 *
 * <p>What is looked at, starting from the handler method: its own body; the bodies of the lambdas it holds and of the methods
 * it names by a method reference (a lambda is followed by its synthetic name, so a lambda inside a lambda is followed too);
 * with {@link Options#followHelpers()} also the other methods of the same class that it calls (a private helper, so that a
 * second service call or a branch cannot be moved there); and, for each class that {@link Options#collaborator()} names (the
 * presentation classes of the same module), the methods that are called, to any depth. A collaborator may branch (a
 * presentation choice such as the name of a flash key is no business decision), but it must not reach an application service:
 * a handler that goes through such a class to a service would call the service where the rule cannot count it.
 *
 * <p>A call of a method of a type that the {@code service} test names counts as the call of a service method (a constructor
 * does not: a record of the application is a value); a call of anything else (a mapper, a ticket, the framework) is not counted.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HandlerShape {

    /**
     * How far the walk goes.
     *
     * @param followHelpers whether the other methods of the handler class that a handler calls are followed (their calls and
     *     their branches count as the handler's); the lambdas of the handler are followed in either case
     * @param collaborator tells by the binary name of a class whether it is a presentation class of the module whose
     *     methods are followed for a service they reach
     */
    public record Options(boolean followHelpers, Predicate<String> collaborator) {

        /**
         * The helpers of the handler class too, and the collaborators that {@code collaborator} names: what the tools of the MCP
         * server and the handlers of the console are held to.
         */
        public static Options strict(Predicate<String> collaborator) {
            return new Options(true, collaborator);
        }
    }

    /**
     * @param classes the classes whose handler methods are checked
     * @param handler tells whether a method of such a class is a handler
     * @param service tells by the binary name of a class whether it is an application service
     * @param options how far the walk goes
     * @return one text per fault, naming the handler method; empty when every handler is as ARC-021 asks
     */
    public static List<String> problems(Collection<Class<?>> classes, Predicate<Method> handler,
            Predicate<String> service, Options options) {
        List<String> problems = new ArrayList<>();
        for (Class<?> type : classes) {
            Walk walk = new Walk(type, service, options);
            for (Method method : type.getDeclaredMethods()) {
                if (handler.test(method)) {
                    problems.addAll(walk.problemsOf(type.getSimpleName() + "." + method.getName(), method));
                }
            }
        }
        return problems;
    }

    /** The names of the handler methods of the classes, as {@code Class.method}, in the order of the classes. */
    public static List<String> handlers(Collection<Class<?>> classes, Predicate<Method> handler) {
        return classes.stream().flatMap(type -> Arrays.stream(type.getDeclaredMethods()).filter(handler)
                .map(method -> type.getSimpleName() + "." + method.getName())).sorted().toList();
    }

    /** One walk over the class files from the handlers of one class. */
    private static final class Walk {

        private final Class<?> type;
        private final String typeName;
        private final Predicate<String> service;
        private final Options options;
        private final Map<String, @Nullable ClassModel> models = new HashMap<>();
        private List<String> calls = List.of();
        private List<String> branches = List.of();
        private List<String> reaches = List.of();
        private Set<String> followed = Set.of();

        Walk(Class<?> type, Predicate<String> service, Options options) {
            this.type = type;
            this.typeName = type.getName();
            this.service = service;
            this.options = options;
        }

        List<String> problemsOf(String label, Method handler) {
            calls = new ArrayList<>();
            branches = new ArrayList<>();
            reaches = new ArrayList<>();
            followed = new HashSet<>();
            visit(typeName, handler.getName(), MethodType.methodType(handler.getReturnType(),
                    handler.getParameterTypes()).toMethodDescriptorString(), new HashSet<>());
            List<String> problems = new ArrayList<>();
            if (calls.size() != 1) {
                problems.add(label + " calls " + calls.size() + " application-service methods, not exactly one " + calls);
            }
            if (!branches.isEmpty()) {
                problems.add(label + " branches (" + String.join(", ", branches) + ")");
            }
            for (String reach : reaches) {
                problems.add(label + " reaches an application service through a class of its module: " + reach);
            }
            return problems;
        }

        /** Walks one method; {@code path} holds the methods of the handler class that are being walked (a cycle ends). */
        private void visit(String owner, String name, String descriptor, Set<String> path) {
            boolean own = Objects.equals(typeName, owner);
            String key = owner + "." + name + descriptor;
            if (own ? !path.add(key) : !followed.add(key)) {
                return;
            }
            MethodModel method = find(model(owner), name, descriptor);
            if (method != null) {
                method.code().ifPresent(code -> {
                    for (CodeElement element : code.elementList()) {
                        element(element, owner, name, own, path);
                    }
                });
            }
            if (own) {
                path.remove(key);
            }
        }

        private void element(CodeElement element, String owner, String method, boolean own, Set<String> path) {
            if (element instanceof InvokeInstruction call) {
                target(call.owner().asInternalName().replace('/', '.'), call.name().stringValue(),
                        call.type().stringValue(), owner, method, own, path);
            } else if (element instanceof InvokeDynamicInstruction dynamic) {
                for (LoadableConstantEntry argument : dynamic.invokedynamic().bootstrap().arguments()) {
                    if (argument instanceof MethodHandleEntry handle) {
                        target(handle.reference().owner().asInternalName().replace('/', '.'),
                                handle.reference().name().stringValue(), handle.reference().type().stringValue(),
                                owner, method, own, path);
                    }
                }
            } else if (own && element instanceof BranchInstruction branch) {
                branches.add(branch.opcode().name());
            } else if (own && (element instanceof TableSwitchInstruction || element instanceof LookupSwitchInstruction)) {
                branches.add("switch");
            }
        }

        private void target(String targetOwner, String targetName, String descriptor, String owner, String method,
                boolean own, Set<String> path) {
            boolean constructor = Objects.equals("<init>", targetName);
            if (!constructor && service.test(targetOwner)) {
                String call = simple(targetOwner) + "." + targetName;
                if (own) {
                    calls.add(call);
                } else {
                    reaches.add(simple(owner) + "." + method + " calls " + call);
                }
            } else if (Objects.equals(typeName, targetOwner)) {
                if (options.followHelpers() || targetName.startsWith("lambda$")) {
                    visit(targetOwner, targetName, descriptor, path);
                }
            } else if (options.collaborator().test(targetOwner)) {
                visit(targetOwner, targetName, descriptor, path);
            }
        }

        private @Nullable ClassModel model(String binaryName) {
            return models.computeIfAbsent(binaryName, name -> {
                byte[] bytes = bytesOf(name);
                return bytes == null ? null : ClassFile.of().parse(bytes);
            });
        }

        private static @Nullable MethodModel find(@Nullable ClassModel model, String name, String descriptor) {
            if (model == null) {
                return null;
            }
            for (MethodModel candidate : model.methods()) {
                if (Objects.equals(name, candidate.methodName().stringValue())
                        && Objects.equals(descriptor, candidate.methodType().stringValue())) {
                    return candidate;
                }
            }
            return null;
        }

        private byte @Nullable [] bytesOf(String binaryName) {
            String resource = binaryName.replace('.', '/') + ".class";
            ClassLoader loader = type.getClassLoader();
            try (InputStream in = loader == null ? ClassLoader.getSystemResourceAsStream(resource)
                    : loader.getResourceAsStream(resource)) {
                return in == null ? null : in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private static String simple(String binaryName) {
        return binaryName.substring(binaryName.lastIndexOf('.') + 1);
    }
}
