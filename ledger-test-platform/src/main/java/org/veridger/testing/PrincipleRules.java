// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Architecture rules for the development principles that every module holds for its production code:
 * one place per rule. A rule answers its {@link Finding}s; a module test
 * names its allow list (rule id, key, reason) and asks {@link #problems}: a finding that is not allowed, an allowed key that
 * has no reason and an allowed key that no finding uses (a list that outlives the code it excused) are all problems.
 *
 * <p>The bytecode rules see what ArchUnit sees: a call that is in the class files. A call through an interface, or a lambda
 * is not followed (the calls of a lambda body are attributed to the method that holds it). The source rules read the main sources through {@link CodingScan#strip}, so comments and the content of
 * string literals are never looked at.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PrincipleRules {

    public static final String OPTIONAL_STORED = "ARC-PRN-02";
    public static final String OPTIONAL_GET = "ARC-PRN-03";
    public static final String FILE_WRITE_IN_TRANSACTION = "ARC-PRN-05";
    public static final String VARIABLE_EQUALS = "ARC-PRN-06";
    /** TXP-001 (principle 4.4): no non-default propagation. */
    public static final String NO_NON_DEFAULT_PROPAGATION = "TXP-001";
    /** The product has no embedded-database test profile in production sources. */
    public static final String NO_EMBEDDED_PROFILE = "no-embedded-profile";

    /** No hand-made retry or polling in a Spring module. */
    public static final String NO_HAND_MADE_WAIT = "ARC-PRN-09";

    private static final String OWN_PACKAGE = "org.veridger.";
    private static final Set<String> TRANSACTIONAL = Set.of("org.springframework.transaction.annotation.Transactional",
            "jakarta.transaction.Transactional");
    private static final Set<String> FORBIDDEN_PROPAGATIONS = Set.of("NESTED", "REQUIRES_NEW", "MANDATORY");
    private static final String TRANSACTION_TEMPLATE = "org.springframework.transaction.support.TransactionTemplate";
    private static final Set<String> TEMPLATE_RUNS = Set.of("execute", "executeWithoutResult");
    private static final Set<String> FILE_WRITES = Set.of("write", "writeString", "newOutputStream", "newBufferedWriter",
            "copy", "move", "delete", "deleteIfExists", "createFile", "createDirectory", "createDirectories",
            "createTempFile", "createTempDirectory", "createLink", "createSymbolicLink", "setAttribute",
            "setPosixFilePermissions", "setLastModifiedTime", "setOwner");
    private static final Set<String> FILE_WRITING_CONSTRUCTORS = Set.of("java.io.FileOutputStream", "java.io.FileWriter");
    /** {@code equals} only: {@code equalsIgnoreCase} has no null-safe static form, so two variables are compared with it. */
    private static final Pattern EQUALS_CALL = Pattern.compile("\\.\\s*equals\\s*\\(");
    private static final Pattern EMBEDDED_PROFILE = Pattern.compile("\"!?embedded\"");
    private static final Pattern CONSTANT_NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    /**
     * One thing a rule found.
     *
     * @param key     what an allow list names it by: {@code Class.member} for the bytecode rules (the class without its package),
     *                the file name for the source rules
     * @param message what was found, for the text of the failure
     */
    public record Finding(String key, String message) {
    }

    /** A rule of this class, ready for a parameterized test: its id and the findings of the module it was made for. */
    public record Rule(String id, Supplier<List<Finding>> findings, Map<String, String> allowed) {

        @Override
        public String toString() {
            return id;
        }

        /** The problems of the module with this rule: empty when the rule holds. */
        public List<String> problems() {
            return PrincipleRules.problems(id, findings.get(), allowed);
        }
    }

    /**
     * All principle rules for a module (including the no-embedded-profile guard).
     *
     * @param classes  the production classes
     * @param mainJava the main sources
     * @param allowed  the allow list of each rule id (key to reason); a rule that is not in the map has none
     */
    public static List<Rule> all(JavaClasses classes, Path mainJava, Map<String, Map<String, String>> allowed) {
        return all(classes, List.of(mainJava), allowed);
    }

    /** The same rules for several modules together: their production classes, the main sources of each, and one allow list. */
    public static List<Rule> all(JavaClasses classes, List<Path> mainJava, Map<String, Map<String, String>> allowed) {
        return List.of(
                rule(OPTIONAL_STORED, () -> optionalStoredOrPassed(classes), allowed),
                rule(OPTIONAL_GET, () -> optionalGet(classes), allowed),
                rule(FILE_WRITE_IN_TRANSACTION, () -> fileWritesInTransactions(classes), allowed),
                rule(VARIABLE_EQUALS, () -> mainJava.stream().flatMap(root -> variableEquals(root).stream()).toList(), allowed),
                rule(NO_EMBEDDED_PROFILE, () -> mainJava.stream().flatMap(root -> embeddedProfile(root).stream()).toList(), allowed),
                rule(NO_NON_DEFAULT_PROPAGATION, () -> nonDefaultPropagation(classes), allowed));
    }

    /** Rejects the string {@code "embedded"} (or {@code "!embedded"}) in main sources: no test-only database profile. */
    public static List<Finding> embeddedProfile(Path mainJava) {
        List<Finding> found = new ArrayList<>();
        for (Path file : javaFiles(mainJava)) {
            try {
                if (EMBEDDED_PROFILE.matcher(Files.readString(file)).find()) {
                    found.add(new Finding(file.getFileName().toString(), file + ": the profile \"embedded\": a bypass of the "
                            + "product for tests; the test brings its own database from its own sources"));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return found;
    }

    /**
     * Ecosystem: retry and polling are done by {@code RetryTemplate}, which names its attempts, its waits and what ends it. Refused
     * is a sleep that repeats or can be repeated: inside a loop, in a method that a loop of the same file calls, or handed on as a
     * function (a method reference or a lambda). One sleep in straight code is a delay and no polling. Not found: a wait that
     * repeats by recursion, or through a sleeping method of another file.
     */
    public static List<Finding> handMadeWaits(Path mainJava) {
        List<Finding> found = new ArrayList<>();
        for (JavaTrees.Source source : JavaTrees.parse(javaFiles(mainJava))) {
            new Waiting(source, found).check();
        }
        return found;
    }

    private static Rule rule(String id, Supplier<List<Finding>> findings, Map<String, Map<String, String>> allowed) {
        return new Rule(id, findings, allowed.getOrDefault(id, Map.of()));
    }

    /**
     * The problems of one rule: the findings that the allow list does not name, an allowed key whose reason is blank, and an
     * allowed key that no finding has.
     */
    public static List<String> problems(String ruleId, List<Finding> findings, Map<String, String> allowed) {
        List<String> problems = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Finding finding : findings) {
            if (allowed.containsKey(finding.key())) {
                used.add(finding.key());
            } else {
                problems.add(ruleId + " " + finding.key() + ": " + finding.message());
            }
        }
        new TreeMap<>(allowed).forEach((key, reason) -> {
            if (reason.isBlank()) {
                problems.add(ruleId + " " + key + ": the allow list gives no reason");
            }
            if (!used.contains(key)) {
                problems.add(ruleId + " " + key + ": allowed, but nothing of the code needs it any more (remove the entry)");
            }
        });
        return problems;
    }

    // ---------------------------------------------------------------- bytecode rules

    /** ARC-PRN-02: a field, a constructor parameter or a method parameter of the raw type {@code Optional}. */
    public static List<Finding> optionalStoredOrPassed(JavaClasses classes) {
        List<Finding> found = new ArrayList<>();
        for (JavaClass type : classes) {
            type.getFields().stream().filter(field -> field.getRawType().isEquivalentTo(Optional.class))
                    .forEach(field -> found.add(new Finding(key(type, field.getName()),
                            "an Optional field (a record component is one): an Optional is the answer of a method")));
            Stream.concat(type.getMethods().stream(), type.getConstructors().stream())
                    .filter(unit -> !unit.getModifiers().contains(JavaModifier.SYNTHETIC))
                    .filter(unit -> unit.getRawParameterTypes().stream().anyMatch(p -> p.isEquivalentTo(Optional.class)))
                    .forEach(unit -> found.add(new Finding(key(unit), "an Optional parameter")));
        }
        return found;
    }

    /** ARC-PRN-03: a call of {@code Optional.get()}. */
    public static List<Finding> optionalGet(JavaClasses classes) {
        List<Finding> found = new ArrayList<>();
        for (JavaClass type : classes) {
            for (JavaCodeUnit unit : type.getCodeUnits()) {
                unit.getMethodCallsFromSelf().stream()
                        .filter(call -> call.getTargetOwner().isEquivalentTo(Optional.class)
                                && "get".equals(call.getTarget().getName()))
                        .forEach(call -> found.add(new Finding(key(unit),
                                "Optional.get() at " + call.getSourceCodeLocation())));
            }
        }
        return found;
    }

    /**
     * ARC-PRN-05: a write call of {@code java.nio.file.Files} (or a file stream constructor) that a {@code @Transactional} method
     * reaches through calls of our own classes. The key is the transactional method.
     */
    public static List<Finding> fileWritesInTransactions(JavaClasses classes) {
        List<Finding> found = new ArrayList<>();
        for (JavaClass type : classes) {
            for (JavaMethod method : type.getMethods()) {
                if (isTransactional(method)) {
                    Set<JavaCodeUnit> visited = new HashSet<>();
                    firstFileWrite(method, visited).ifPresent(write -> found.add(new Finding(key(method),
                            "a transaction that writes a file (" + write + "): the file stays changed when the commit fails")));
                }
            }
        }
        return found;
    }

    /**
     * A method that is a transaction: annotated {@code @Transactional} (or its class), or one that runs its work in a
     * {@code TransactionTemplate} ({@code execute}, {@code executeWithoutResult}): the calls of the lambda are attributed to the
     * method that holds it, so the writes in the lambda are found like those of an annotated method. A template is refused in the
     * production code of every module anyway ({@code ArchitectureRules.noTransactionTemplate}); this keeps the rule from having a
     * blind spot where that rule is not applied.
     */
    private static boolean isTransactional(JavaMethod method) {
        return TRANSACTIONAL.stream().anyMatch(name -> method.isAnnotatedWith(name) || method.getOwner().isAnnotatedWith(name))
                || method.getMethodCallsFromSelf().stream().anyMatch(call -> TRANSACTION_TEMPLATE
                        .equals(call.getTargetOwner().getName()) && TEMPLATE_RUNS.contains(call.getTarget().getName()));
    }

    /** The first write of a file that the code unit makes or reaches through calls of our own classes. */
    private static Optional<String> firstFileWrite(JavaCodeUnit unit, Set<JavaCodeUnit> visited) {
        if (!visited.add(unit)) {
            return Optional.empty();
        }
        for (JavaCall<?> call : unit.getCallsFromSelf()) {
            JavaClass owner = call.getTargetOwner();
            if (owner.isEquivalentTo(Files.class) && FILE_WRITES.contains(call.getTarget().getName())) {
                return Optional.of("Files." + call.getTarget().getName() + " at " + call.getSourceCodeLocation());
            }
            if (FILE_WRITING_CONSTRUCTORS.contains(owner.getName()) && "<init>".equals(call.getTarget().getName())) {
                return Optional.of("new " + owner.getSimpleName() + " at " + call.getSourceCodeLocation());
            }
            if (owner.getName().startsWith(OWN_PACKAGE)) {
                Optional<String> inner = call.getTarget().resolveMember().flatMap(target -> firstFileWrite(target, visited));
                if (inner.isPresent()) {
                    return inner;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * TXP-001 (principle 4.4): a {@code @Transactional} with {@code NESTED} (a savepoint), {@code REQUIRES_NEW} or
     * {@code MANDATORY}. One use case is one service method and one transaction; nothing of a use case is run in a transaction
     * of its own, and a repository does not demand one. ({@code SUPPORTS} of a method that never touches the database is not
     * one of the three.) Looks at the class and at every method. The key is {@code Class} (class annotation) or
     * {@code Class.method}.
     */
    public static List<Finding> nonDefaultPropagation(JavaClasses classes) {
        List<Finding> found = new ArrayList<>();
        for (JavaClass type : classes) {
            propagationOf(type.getAnnotations()).ifPresent(propagation -> found.add(new Finding(
                    type.getName().substring(type.getPackageName().length() + 1), type.getName()
                            + ": @Transactional with " + propagation + " (principle 4.4: the default propagation only)")));
            for (JavaMethod method : type.getMethods()) {
                propagationOf(method.getAnnotations()).ifPresent(propagation -> found.add(new Finding(key(method),
                        type.getName() + "." + method.getName() + ": @Transactional with " + propagation
                                + " (principle 4.4: the default propagation only)")));
            }
        }
        return found;
    }

    private static Optional<String> propagationOf(Set<? extends JavaAnnotation<?>> annotations) {
        for (JavaAnnotation<?> annotation : annotations) {
            if (!TRANSACTIONAL.contains(annotation.getRawType().getName())) {
                continue;
            }
            // Spring: propagation = Propagation.X; Jakarta: value = TxType.X
            for (String property : List.of("propagation", "value")) {
                if (annotation.tryGetExplicitlyDeclaredProperty(property).orElse("") instanceof JavaEnumConstant constant
                        && FORBIDDEN_PROPAGATIONS.contains(constant.name())) {
                    return Optional.of(constant.name());
                }
            }
        }
        return Optional.empty();
    }

    private static String key(JavaCodeUnit unit) {
        return key(unit.getOwner(), unit.getName());
    }

    private static String key(JavaClass owner, String member) {
        String name = owner.getName();
        return name.substring(owner.getPackageName().length() + 1) + "." + member;
    }

    // ---------------------------------------------------------------- source rules

    /**
     * ARC-PRN-06: {@code a.equals(b)} where neither side is a literal, a constant or a class literal and the receiver is no type
     * name. The key is the file name.
     */
    public static List<Finding> variableEquals(Path mainJava) {
        Map<String, Finding> found = new LinkedHashMap<>();
        for (Path file : javaFiles(mainJava)) {
            String text = CodingScan.strip(file);
            Matcher matcher = EQUALS_CALL.matcher(text);
            while (matcher.find()) {
                String receiver = receiverBefore(text, matcher.start());
                String argument = argumentAfter(text, matcher.end());
                if (variable(receiver) && variable(argument)) {
                    found.putIfAbsent(file.getFileName().toString(), new Finding(file.getFileName().toString(),
                            file + ": " + receiver + ".equals(" + argument + "): Objects.equals for two variables, == for an enum, "
                                    + "a literal or a constant first"));
                }
            }
        }
        return List.copyOf(found.values());
    }

    /** Whether {@code expression} is not a literal, null, a number, a constant, a class literal or a type name. */
    private static boolean variable(String expression) {
        String text = expression.strip();
        if (text.isEmpty() || text.startsWith("\"") || text.startsWith("'") || "null".equals(text)
                || Character.isDigit(text.charAt(0)) || text.endsWith(".class")) {
            return false;
        }
        if (text.endsWith(")") || text.endsWith("]")) {
            return true;
        }
        String last = text.substring(text.lastIndexOf('.') + 1).strip();
        if (CONSTANT_NAME.matcher(last).matches()) {
            return false;
        }
        // a type name, qualified or not (Objects, java.util.Arrays): a variable or a field is written in lower case
        return last.isEmpty() || !Character.isUpperCase(last.charAt(0));
    }

    /** The receiver expression that ends just before the dot at {@code dot}. */
    private static String receiverBefore(String text, int dot) {
        int i = skipBlanksBack(text, dot - 1);
        while (i >= 0) {
            char c = text.charAt(i);
            if (c == ')' || c == ']') {
                i = skipBlanksBack(text, matching(text, i) - 1);
                // a call or an index follows a name; a parenthesized expression has no name before it
                if (i >= 0 && Character.isJavaIdentifierPart(text.charAt(i))) {
                    i = identifierStart(text, i);
                }
            } else if (c == '"') {
                i = i - 2;
            } else if (Character.isJavaIdentifierPart(c)) {
                i = identifierStart(text, i);
            } else {
                break;
            }
            int before = skipBlanksBack(text, i);
            if (before >= 0 && text.charAt(before) == '.') {
                i = skipBlanksBack(text, before - 1);
            } else {
                break;
            }
        }
        return text.substring(i + 1, dot).strip();
    }

    /** The first argument after the parenthesis that ends at {@code open} (the index after the parenthesis). */
    private static String argumentAfter(String text, int open) {
        int depth = 1;
        int i = open;
        while (i < text.length() && depth > 0) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            i++;
        }
        return text.substring(open, Math.max(open, i - 1)).strip();
    }

    private static int skipBlanksBack(String text, int from) {
        int i = from;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        return i;
    }

    private static int identifierStart(String text, int from) {
        int i = from;
        while (i >= 0 && Character.isJavaIdentifierPart(text.charAt(i))) {
            i--;
        }
        return i;
    }

    /** The index of the bracket that opens the one at {@code close}. */
    private static int matching(String text, int close) {
        char closing = text.charAt(close);
        char opening = closing == ')' ? '(' : '[';
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == closing) {
                depth++;
            } else if (c == opening) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static List<Path> javaFiles(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
