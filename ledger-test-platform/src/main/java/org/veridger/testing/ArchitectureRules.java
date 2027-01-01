// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaTypeVariable;
import com.tngtech.archunit.core.domain.ReferencedClassObject;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Architecture rules shared by the modules. Each method is one rule of the test catalogue (ARC-*); a module
 * test imports its own production classes and checks the rules that apply to it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ArchitectureRules {

    private static final java.util.Map<String, JavaClasses> PRODUCTION_CLASSES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, JavaClasses> CLASSES_WITH_TESTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<List<Path>, JavaClasses> COMPILED_CLASSES = new ConcurrentHashMap<>();
    // imported classes do not change, so what is worked out from them is kept: several rules ask the same of the same classes
    // by identity: two imports of classes with the same names are equal, but their class objects are not
    private static final Map<JavaClasses, Set<JavaClass>> BEAN_TYPES = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<JavaCodeUnit, List<JavaCodeUnit>> NEXT_UNITS = new ConcurrentHashMap<>();
    private static final Map<Called, List<JavaCodeUnit>> OVERRIDES = new ConcurrentHashMap<>();
    private static final Map<JavaClass, Map<String, JavaMethod>> DECLARED_METHODS = new ConcurrentHashMap<>();
    private static final Map<JavaCodeUnit, Boolean> ASKS_A_CONTAINER = new ConcurrentHashMap<>();

    /**
     * The production classes (no test classes) of a package tree, imported once per test JVM: the classes do not change while the
     * tests run, and importing them is the slow part of an architecture test.
     */
    public static JavaClasses productionClasses(String rootPackage) {
        return PRODUCTION_CLASSES.computeIfAbsent(rootPackage, root -> new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).withImportOption(NO_OTHER_SOURCE_SET)
                .importPackages(root));
    }

    /**
     * Every class of a package tree on the class path of the test, test classes included (the planted classes a rule test checks
     * the rule on), imported once per test JVM like {@link #productionClasses}.
     */
    public static JavaClasses classesWithTests(String rootPackage) {
        return CLASSES_WITH_TESTS.computeIfAbsent(rootPackage, root -> new ClassFileImporter().importPackages(root));
    }

    /**
     * Just these classes (a planted class or two that a rule test checks the rule on). Not kept: importing a few classes is cheap,
     * and each test asks for its own set. The one place besides the caches above where test code imports classes, which a rule of
     * the repository ({@code ledger-arch-checks}) holds to.
     */
    public static JavaClasses classesOf(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }

    /**
     * The classes in these folders of compiled classes, main and test code alike, imported once per test JVM like
     * {@link #productionClasses}: the rules over the test code of all modules read it from the build folders, since no class path
     * holds the tests of another module.
     */
    public static JavaClasses compiledClasses(List<Path> folders) {
        return COMPILED_CLASSES.computeIfAbsent(List.copyOf(folders), paths -> new ClassFileImporter().importPaths(paths));
    }

    /**
     * Leaves out the classes of every source set but main ({@code build/classes/java/<source set>}): ArchUnit's own option knows the
     * built-in test source set only, and the test suites by size (integrationTest, processTest, repositoryScanTest) are not production
     * code either, nor are the test fixtures of a module, in its build folder or in the jar that another module gets. Classes in the
     * other jars (the main code of the other modules) are kept.
     */
    private static final ImportOption NO_OTHER_SOURCE_SET = location -> !location.matches(
            java.util.regex.Pattern.compile(".*/build/classes/[^/]+/(?!main/)[^/]+/.*|.*-test-fixtures\\.jar!/.*"));

    /** ARC-001: Lombok writes code while javac runs, and no class file refers to it, for it is on no runtime classpath. */
    public static ArchRule noLombok() {
        return noClasses().should().dependOnClassesThat().resideInAnyPackage("lombok..");
    }

    /** ARC-004. */
    public static ArchRule noProcessExecution() {
        DescribedPredicate<JavaMethodCall> runtimeExec = DescribedPredicate.describe(
                "calls any Runtime.exec(..) overload",
                call -> call.getTargetOwner().isEquivalentTo(Runtime.class)
                        && "exec".equals(call.getTarget().getName()));
        return noClasses().should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().callMethodWhere(runtimeExec);
    }

    /** ARC-006. */
    public static ArchRule noStandardStreamsAndOtherLoggers() {
        // the bytecode names the static type of the receiver (an Exception, an IOException...), so the owner is matched by
        // what it extends rather than equal to Throwable; an access is a call or a method reference
        DescribedPredicate<JavaAccess<?>> printedStackTrace = DescribedPredicate.describe(
                "prints a stack trace (Throwable.printStackTrace on any Throwable)",
                access -> access.getTargetOwner().isAssignableTo(Throwable.class)
                        && "printStackTrace".equals(access.getTarget().getName()));
        return noClasses().should().accessField(System.class, "out")
                .orShould().accessField(System.class, "err")
                .orShould().accessTargetWhere(printedStackTrace)
                .orShould().dependOnClassesThat().resideInAnyPackage("java.util.logging..", "org.apache.log4j..",
                        "org.apache.logging..", "org.apache.commons.logging..");
    }

    /** ARC-033 (bytecode part): no decision by the file separator and no operating system switch of a test. */
    public static ArchRule noOperatingSystemDetection() {
        return noClasses().should().accessField(java.io.File.class, "separator")
                .orShould().accessField(java.io.File.class, "separatorChar")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.junit.jupiter.api.condition.OS")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.junit.jupiter.api.condition.EnabledOnOs")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.junit.jupiter.api.condition.DisabledOnOs");
    }

    /**
     * File system capability boundary: which kind of file system the process works on (POSIX modes, ACLs,
     * DOS attributes) and what makes a file or a folder private are decided in one place, the module {@code ledger-files}. No other
     * class asks {@code FileSystem.supportedFileAttributeViews()}, names a view or a set of attributes of a kind of file system
     * ({@code PosixFileAttributeView}, {@code PosixFileAttributes}, {@code AclFileAttributeView}, {@code DosFileAttributeView},
     * {@code DosFileAttributes}: the argument of {@code Files.getFileAttributeView} and {@code Files.readAttributes}), makes a
     * permission attribute or a mode string ({@code PosixFilePermissions}) or reads and sets the permissions of a file with
     * {@code Files.getPosixFilePermissions} and {@code Files.setPosixFilePermissions}: it takes the choice (a file protection, a
     * mode, a private temporary file or folder) from {@code ledger-files}. There is no other asker: the installer of the command line
     * tool, the seed bundle and the client of the hook take it from there as well. Test code is not a subject of the rule.
     */
    public static ArchRule fileSystemCapabilityIsProbedInFilesOnly() {
        return noClasses().that().resideOutsideOfPackage("org.veridger.files..")
                .should().callMethod(java.nio.file.FileSystem.class, "supportedFileAttributeViews")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.PosixFileAttributeView")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.PosixFileAttributes")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.AclFileAttributeView")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.DosFileAttributeView")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.DosFileAttributes")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.attribute.PosixFilePermissions")
                .orShould().callMethod(java.nio.file.Files.class, "getPosixFilePermissions", java.nio.file.Path.class,
                        java.nio.file.LinkOption[].class)
                .orShould().callMethod(java.nio.file.Files.class, "setPosixFilePermissions", java.nio.file.Path.class,
                        java.util.Set.class);
    }

    /**
     * UTC entry-point rule: the entry point of a program that works with the database makes its JVM run in UTC before it does anything else
     * ({@code JvmZone.pinUtc()}), so the host's time zone does not decide whether the program runs. Every class with a
     * {@code main} method calls it (the check that it is the first statement is the test of {@code JvmZone}: the zone is read
     * once, so a program whose zone was read earlier is still refused by the check of the database layer).
     */
    public static ArchRule mainPinsTheJvmZone() {
        return com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
                .that(DescribedPredicate.describe("have a main method",
                        (JavaClass type) -> type.getMethods().stream().anyMatch(method -> "main".equals(method.getName())
                                && method.getRawParameterTypes().size() == 1 && method.getRawParameterTypes().getFirst().isArray())))
                .should().callMethod("org.veridger.database.time.JvmZone", "pinUtc");
    }

    /** ARC-018. */
    public static ArchRule noThreadLocalAndNoMutableStatics() {
        return noClasses().should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ThreadLocal");
    }

    /** ARC-018, second half. */
    public static ArchRule staticFieldsAreFinal() {
        return fields().that().areStatic().should().beFinal();
    }

    /** What starts a virtual thread, or turns them on in a builder or an executor, by name: some are methods of Spring. */
    private static final Set<String> VIRTUAL_THREADS = Set.of("ofVirtual", "startVirtualThread", "newVirtualThreadPerTaskExecutor",
            "setVirtualThreads", "virtualThreads");

    /**
     * No virtual threads: one that loads a class cannot leave its carrier while it waits for a lock (JDK 25). When such threads
     * hold every carrier and the owner of the lock is a virtual thread too, the program stops for good. A method reference
     * starts them like a call, and the executor of Spring that has no other threads is refused as a class.
     */
    public static ArchRule noVirtualThreads() {
        return noClasses().should().accessTargetWhere(DescribedPredicate.describe("starts virtual threads",
                (JavaAccess<?> access) -> VIRTUAL_THREADS.contains(access.getTarget().getName())))
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.springframework.core.task.VirtualThreadTaskExecutor");
    }

    private static final String COMPONENT = "org.springframework.stereotype.Component";
    private static final String BEAN = "org.springframework.context.annotation.Bean";

    /**
     * A bean has one constructor, whether its class is a component or a {@code @Bean} method makes it: the container builds it in one
     * way only, and a second constructor would be there for the tests alone. A {@code @Bean} method is followed to every class of its
     * type that is made in what it runs, whatever the methods on the way say that they answer.
     */
    public static ArchRule beansHaveOneConstructor(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all);
        return classes().that(DescribedPredicate.describe("are beans", beans::contains))
                .should(ArchCondition.from(DescribedPredicate.describe("have one constructor at most",
                        type -> type.getConstructors().size() <= 1)));
    }

    /**
     * The types that the container makes: the components among the classes, and every type that a {@code @Bean} method answers or
     * makes on the way to its answer.
     */
    public static Set<JavaClass> beanTypes(JavaClasses all) {
        return BEAN_TYPES.computeIfAbsent(all, ArchitectureRules::findBeanTypes);
    }

    private static Set<JavaClass> findBeanTypes(JavaClasses all) {
        Stream<JavaClass> components = all.stream()
                .filter(type -> type.isAnnotatedWith(COMPONENT) || type.isMetaAnnotatedWith(COMPONENT));
        Stream<JavaClass> made = all.stream().flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(BEAN))
                .flatMap(method -> Stream.concat(Stream.of(method.getRawReturnType()), reachedFrom(method).stream()
                        .flatMap(unit -> unit.getAccessesFromSelf().stream()).filter(ArchitectureRules::makesAnInstance)
                        .map(JavaAccess::getTargetOwner)
                        .filter(type -> type.isAssignableTo(method.getRawReturnType().getName()))));
        return Stream.concat(components, made).collect(Collectors.toUnmodifiableSet());
    }

    private static final String OWN_PACKAGE = "org.veridger.";

    /** A class that says how beans are put together: a configuration, or a class with a {@code @Bean} method. */
    private static boolean isConfiguration(JavaClass type) {
        return type.isAnnotatedWith(CONFIGURATION) || type.isMetaAnnotatedWith(CONFIGURATION)
                || type.getMethods().stream().anyMatch(method -> method.isAnnotatedWith(BEAN));
    }

    /** The class and the classes that it is declared in, the innermost first. */
    private static Stream<JavaClass> withEnclosing(JavaClass type) {
        return Stream.iterate(java.util.Optional.of(type), java.util.Optional::isPresent,
                inner -> inner.flatMap(JavaClass::getEnclosingClass)).map(java.util.Optional::orElseThrow);
    }

    /** Whether the one class is neither the other nor declared inside it. */
    private static boolean isOutside(JavaClass inner, JavaClass outer) {
        return withEnclosing(inner).noneMatch(outer::equals);
    }

    /** The programs that use Spring: the packages directly below the one of the product with a class that depends on it. */
    private static Set<String> springPrograms(JavaClasses all) {
        return all.stream().filter(type -> type.getDirectDependenciesFromSelf().stream()
                        .anyMatch(dependency -> dependency.getTargetClass().getPackageName().startsWith("org.springframework.")))
                .map(ArchitectureRules::program).collect(Collectors.toSet());
    }

    private static String program(JavaClass type) {
        String name = type.getPackageName();
        int end = name.indexOf('.', OWN_PACKAGE.length());
        return end < 0 ? name : name.substring(0, end);
    }

    /**
     * Whether the class gets its parts from the container. It does not where objects are put together by hand for a reason: a
     * configuration, a condition, and the code that runs before there is a container, which is the entry point of a program and
     * what Spring itself makes from {@code spring.factories}.
     */
    private static boolean mustBeGivenItsParts(JavaClass type) {
        return withEnclosing(type).noneMatch(each -> isConfiguration(each) || BEFORE_THE_CONTAINER.stream().anyMatch(each::isAssignableTo)
                || each.getMethods().stream().anyMatch(method -> "main".equals(method.getName())
                        && method.getModifiers().contains(JavaModifier.STATIC) && method.getRawParameterTypes().size() == 1
                        && method.getRawParameterTypes().getFirst().isEquivalentTo(String[].class)));
    }

    /** What Spring makes or calls while there is no container that could give it its parts. */
    private static final Set<String> BEFORE_THE_CONTAINER = Set.of("org.springframework.context.annotation.Condition",
            "org.springframework.boot.EnvironmentPostProcessor", "org.springframework.boot.diagnostics.FailureAnalyzer");

    /** A condition that reports each access of a class that the filter takes. */
    private static ArchCondition<JavaClass> makeNo(String what, java.util.function.Predicate<JavaAccess<?>> refused) {
        return new ArchCondition<>(what) {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getAccessesFromSelf().stream().filter(refused)
                        .forEach(access -> events.add(SimpleConditionEvent.violated(access, access.getDescription())));
            }
        };
    }

    /**
     * IoC: a type that is a bean is made by the container. One made by hand elsewhere is a second object that the settings, the
     * proxies (transaction) and a replacement in the configuration do not reach. Configurations, conditions, code that runs before
     * the container and a type that makes itself (a factory method) are what builds objects; a static method elsewhere is no such
     * place. A program without Spring has no container and is left out; a record is a value, whoever else makes one.
     * <b>Not found:</b> a type that no bean method and no component names, such as a helper that was never a bean.
     */
    public static ArchRule beansAreMadeByTheContainerOnly(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all);
        Set<String> spring = springPrograms(all);
        return classes().should(makeNo("make no bean by hand", access -> {
            JavaClass made = access.getTargetOwner();
            return makesAnInstance(access) && made.getName().startsWith(OWN_PACKAGE) && beans.contains(made) && !made.isRecord()
                    && isOutside(access.getOriginOwner(), made) && spring.contains(program(access.getOriginOwner()))
                    && mustBeGivenItsParts(access.getOriginOwner());
        }));
    }

    /**
     * IoC: a bean does not make its collaborators. Refused is what can be told apart for certain: a bean makes a class of the
     * product, no record, enum or exception and no part of its own, whose constructor takes a bean of the product. <b>Not
     * found:</b> a collaborator whose constructor takes no bean of the product (only values, types of the JDK or of a library, or
     * nothing). By the types alone it cannot be told from a value that is made for one call.
     */
    public static ArchRule beansDoNotMakeTheirCollaborators(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all);
        Set<JavaClass> own = beans.stream().filter(type -> type.getName().startsWith(OWN_PACKAGE)).collect(Collectors.toSet());
        Set<JavaClass> injected = Stream.concat(own.stream(), own.stream().flatMap(type -> type.getAllRawInterfaces().stream())
                .filter(type -> type.getName().startsWith(OWN_PACKAGE))).collect(Collectors.toSet());
        return classes().should(makeNo("make no collaborator of their own", access -> {
            JavaClass made = access.getTargetOwner();
            JavaClass origin = access.getOriginOwner();
            return makesAnInstance(access) && made.getName().startsWith(OWN_PACKAGE) && !beans.contains(made)
                    && !made.isRecord() && !made.isEnum() && !made.isAssignableTo(Throwable.class)
                    && isOutside(made, origin) && isOutside(origin, made) && withEnclosing(origin).anyMatch(beans::contains)
                    && mustBeGivenItsParts(origin)
                    && made.getConstructors().stream().flatMap(constructor -> constructor.getRawParameterTypes().stream())
                            .anyMatch(injected::contains);
        }));
    }

    private static final String BEAN_FACTORY = "org.springframework.beans.factory.BeanFactory";

    /**
     * IoC: a bean is given its parts and does not fetch them from the container (a service locator). A class that makes a context
     * of its own reads what it built there, and an interface that a base class of a library brings is not asked for by us.
     */
    public static ArchRule beansDoNotLookUpBeans(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all);
        ArchCondition<JavaClass> noLookup = makeNo("fetch no bean from the container",
                access -> access.getTargetOwner().isAssignableTo(BEAN_FACTORY) && access.getTarget().getName().startsWith("getBean")
                        && !makesAContext(access.getOriginOwner()));
        return classes().that(DescribedPredicate.describe("are beans",
                (JavaClass type) -> withEnclosing(type).anyMatch(beans::contains)))
                .should(noLookup)
                .andShould(ArchCondition.from(DescribedPredicate.describe("do not ask for the container",
                        (JavaClass type) -> type.getRawInterfaces().stream().noneMatch(each -> AWARE.contains(each.getName())))));
    }

    private static final Set<String> AWARE = Set.of("org.springframework.beans.factory.BeanFactoryAware",
            "org.springframework.context.ApplicationContextAware");

    private static boolean makesAContext(JavaClass type) {
        return type.getAccessesFromSelf().stream().anyMatch(access -> makesAnInstance(access)
                && access.getTargetOwner().isAssignableTo("org.springframework.context.ApplicationContext"));
    }

    /**
     * AOP: a call inside a class goes past the proxy, so the {@code @Transactional} of the called method does nothing. Refused is
     * such a call where it matters: a way into the caller opens no transaction, or a read-only one for a writing method, or one
     * with other rollback rules. A private method without the annotation is entered only through its callers, so it runs in
     * their transaction. A private, static or final method with the annotation is refused too: no proxy reaches it.
     */
    public static ArchRule transactionsAreNotBypassedBySelfCalls() {
        return classes().should(new ArchCondition<>("reach a transaction through the proxy only") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                type.getMethods().stream().filter(method -> method.isAnnotatedWith(TRANSACTIONAL))
                        .filter(method -> Stream.of(JavaModifier.PRIVATE, JavaModifier.STATIC, JavaModifier.FINAL)
                                .anyMatch(method.getModifiers()::contains))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " is annotated, but no proxy can reach it")));
                type.getCodeUnits().forEach(origin -> origin.getAccessesFromSelf().stream()
                        .filter(access -> java.util.Objects.equals(access.getTargetOwner(), type))
                        .forEach(access -> {
                            if (access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                                    && target.resolveMember().filter(called -> bypasses(origin, called)).isPresent()) {
                                events.add(SimpleConditionEvent.violated(access, access.getDescription()
                                        + ": the transaction of the called method does not start"));
                            }
                        }));
            }
        });
    }

    private static boolean bypasses(JavaCodeUnit origin, JavaCodeUnit called) {
        return transactionOfCalled(called).map(wanted -> !runsWithin(origin, wanted, new HashSet<>())).orElse(false);
    }

    /** Whether every way into the unit has opened a transaction that serves the wanted one. */
    private static boolean runsWithin(JavaCodeUnit unit, Transaction wanted, Set<JavaCodeUnit> seen) {
        return transactionOf(unit)
                .map(open -> !(open.readOnly() && !wanted.readOnly())
                        && java.util.Objects.equals(open.rollbackRules(), wanted.rollbackRules()))
                .orElseGet(() -> entersWithin(unit, wanted, seen));
    }

    /** For a unit that opens no transaction itself: only a private method has all its ways in within view, its callers. */
    private static boolean entersWithin(JavaCodeUnit unit, Transaction wanted, Set<JavaCodeUnit> seen) {
        if (unit.isConstructor() || !unit.getModifiers().contains(JavaModifier.PRIVATE)) {
            return false;
        }
        // a unit that was looked at already adds no further way in
        if (!seen.add(unit)) {
            return true;
        }
        Set<? extends JavaAccess<?>> callers = unit.getAccessesToSelf();
        return !callers.isEmpty() && callers.stream().allMatch(call -> runsWithin(call.getOrigin(), wanted, seen));
    }

    private record Transaction(boolean readOnly, String rollbackRules) {
    }

    /** The transaction that a call through the proxy would open: of the method, else of its class. */
    private static java.util.Optional<Transaction> transactionOf(JavaCodeUnit unit) {
        if (unit.isConstructor()) {
            return java.util.Optional.empty();
        }
        return unit.tryGetAnnotationOfType(TRANSACTIONAL).map(ArchitectureRules::transaction)
                .or(() -> unit.getOwner().tryGetAnnotationOfType(TRANSACTIONAL).map(ArchitectureRules::transaction));
    }

    /** As {@link #transactionOf}, for a called method: the annotation of a class reaches only what a proxy can intercept. */
    private static java.util.Optional<Transaction> transactionOfCalled(JavaCodeUnit called) {
        return called.isAnnotatedWith(TRANSACTIONAL) || !called.getModifiers().contains(JavaModifier.PRIVATE)
                && !called.getModifiers().contains(JavaModifier.STATIC) ? transactionOf(called) : java.util.Optional.empty();
    }

    private static Transaction transaction(JavaAnnotation<?> annotation) {
        return new Transaction(Boolean.TRUE.equals(annotation.get("readOnly").orElse(false)),
                Stream.of("rollbackFor", "noRollbackFor", "rollbackForClassName", "noRollbackForClassName")
                        .map(name -> java.util.Arrays.deepToString(new Object[] {annotation.get(name).orElse("")}))
                        .collect(Collectors.joining()));
    }

    /**
     * AOP: nothing commits or rolls back by hand, neither on a connection nor on a transaction manager; a transaction is
     * {@code @Transactional}. ({@link #noTransactionTemplate} and {@link #noHandMadeTransactionControl} close the other ways.)
     */
    public static ArchRule noHandMadeCommit() {
        return noClasses().should().accessTargetWhere(
                DescribedPredicate.describe("commits or rolls back by hand", ArchitectureRules::commitsByHand));
    }

    /**
     * PSA: the services in the packages reach HTTP and the database through an abstraction. Only an adapter package
     * ({@code ..http}) and a configuration name the client of a library, the client of the JDK or a JDBC connection.
     */
    public static ArchRule servicesAreNotBoundToHttpOrJdbc(String... packages) {
        return noClasses().that().resideInAnyPackage(packages)
                .and().resideOutsideOfPackage("..http..")
                .and(DescribedPredicate.describe("are no configuration", (JavaClass type) -> !isConfiguration(type)))
                .should().dependOnClassesThat().resideInAnyPackage("org.apache.hc..", "java.net.http..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.sql.Connection")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.sql.DriverManager");
    }

    /**
     * PSA: a bean starts no thread and makes no executor. Such a thread is outside the shutdown, the error handling and the
     * settings of the container; the executor is a bean of a configuration and is injected.
     */
    public static ArchRule beansStartNoThreads(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all);
        return classes().that(DescribedPredicate.describe("are beans",
                (JavaClass type) -> withEnclosing(type).anyMatch(beans::contains) && !isConfiguration(type)))
                .should(makeNo("start no thread and make no executor", access -> {
                    JavaClass target = access.getTargetOwner();
                    String member = access.getTarget().getName();
                    return target.isEquivalentTo(java.util.concurrent.Executors.class)
                            || target.isEquivalentTo(Thread.class) && "ofPlatform".equals(member)
                            || makesAnInstance(access) && mustBeGivenItsParts(access.getOriginOwner())
                                    && (target.isAssignableTo(Thread.class) || target.isAssignableTo(java.util.Timer.class)
                                            || target.isAssignableTo(java.util.concurrent.Executor.class));
                }));
    }

    /**
     * IoC in test code: a test may make the one bean that it tests and give it fakes, mocks and values, but it does not put
     * product beans together. Refused is a product bean that a test makes by hand and that another product bean, made by hand in
     * the same top-level class, takes in its constructor: there the container assembles, so the test sees the object that the
     * product runs. Refused too is a bean that a test makes by hand when the top-level class fetched a part that the bean takes
     * from a container, directly or through a helper of the tests: that is the same assembly with the {@code new} of the part
     * moved. A generic helper that answers the class it is asked for ({@code <T> T bean(Class<T>)}), itself or through another
     * such helper, fetches the classes named on the lines that call it, for the beans that the same method makes. A
     * configuration of a test may make beans, for Spring calls it. <b>Not found:</b> an assembly spread over two top-level
     * classes without a container (a fixture makes the part with {@code new} and the test makes the whole), and a part that one
     * method asks of a generic helper and another one hands on. Also refused, although it may assemble nothing: a class that
     * makes the two, or calls {@code getBean} for one, in different tests.
     *
     * @param all every class of the ledger, main and test code
     */
    public static ArchRule testsAssembleNoBeans(JavaClasses all) {
        Set<JavaClass> beans = beanTypes(all).stream()
                .filter(type -> type.getName().startsWith(OWN_PACKAGE) && !type.isRecord())
                .collect(Collectors.toSet());
        Set<String> spring = springPrograms(all);
        Set<JavaClass> present = new HashSet<>(all);
        Map<JavaClass, List<JavaClass>> families = all.stream()
                .collect(Collectors.groupingBy(type -> outermost(type, present)));
        return classes().should(new ArchCondition<>("put no beans together by hand") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                if (!java.util.Objects.equals(outermost(item, present), item)) {
                    return;
                }
                List<JavaAccess<?>> made = families.getOrDefault(item, List.of()).stream()
                        .flatMap(member -> member.getAccessesFromSelf().stream())
                        .filter(access -> makesAnInstance(access) && beans.contains(access.getTargetOwner())
                                && spring.contains(program(access.getTargetOwner()))
                                && mustBeGivenItsParts(access.getOriginOwner()))
                        .toList();
                Set<JavaClass> wholes = made.stream().map(JavaAccess::getTargetOwner).collect(Collectors.toSet());
                Set<JavaClass> fetched = families.getOrDefault(item, List.of()).stream()
                        .flatMap(member -> member.getCodeUnits().stream())
                        .flatMap(unit -> fetchedBy(unit, beans)).collect(Collectors.toSet());
                made.forEach(whole -> Stream.concat(fetched.stream(), askedFor(whole.getOrigin(), beans))
                        .filter(part -> !java.util.Objects.equals(part, whole.getTargetOwner())
                                && takes(whole.getTargetOwner(), part))
                        .findFirst()
                        .ifPresent(part -> events.add(SimpleConditionEvent.violated(whole, whole.getDescription()
                                + ": takes " + part.getSimpleName() + " that the test fetched from a container"))));
                made.forEach(part -> wholes.stream().filter(whole -> !java.util.Objects.equals(whole, part.getTargetOwner()))
                        // a fake is a class of the tests that is given to a bean of the product
                        .filter(whole -> (!isTestCode(part.getTargetOwner()) || isTestCode(whole))
                                && takes(whole, part.getTargetOwner()))
                        .findFirst()
                        .ifPresent(whole -> events.add(SimpleConditionEvent.violated(part, part.getDescription()
                                + ": a part of " + whole.getSimpleName() + ", which the container assembles"))));
            }
        });
    }

    /**
     * The beans that the code of a test takes from a container: the classes it names where it calls {@code getBean}, and what
     * a helper of the tests that fetches from a container answers.
     */
    private static Stream<JavaClass> fetchedBy(JavaCodeUnit unit, Set<JavaClass> beans) {
        Stream<JavaClass> named = callsGetBean(unit)
                ? unit.getReferencedClassObjects().stream().map(ReferencedClassObject::getValue)
                : Stream.of();
        Stream<JavaClass> answered = unit.getAccessesFromSelf().stream()
                .flatMap(access -> testCodeCalled(access).stream())
                .filter(called -> fetches(called, new HashSet<>()))
                .map(JavaCodeUnit::getRawReturnType);
        return Stream.concat(named, answered).filter(beans::contains);
    }

    /**
     * The beans that the code asks a generic helper of the tests for: the classes it names on the lines that call one. Only of
     * these lines, for a method that asks for one bean names other classes too, such as the one it mocks.
     */
    private static Stream<JavaClass> askedFor(JavaCodeUnit unit, Set<JavaClass> beans) {
        Set<Integer> asking = unit.getAccessesFromSelf().stream()
                .filter(access -> testCodeCalled(access)
                        .filter(called -> answersTheClassAskedFor(called) && fetches(called, new HashSet<>()))
                        .isPresent())
                .map(JavaAccess::getLineNumber)
                .collect(Collectors.toSet());
        return unit.getReferencedClassObjects().stream().filter(named -> asking.contains(named.getLineNumber()))
                .map(ReferencedClassObject::getValue).filter(beans::contains);
    }

    private static Optional<JavaCodeUnit> testCodeCalled(JavaAccess<?> access) {
        if (access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target) {
            return target.resolveMember().<JavaCodeUnit>map(member -> member).filter(called -> isTestCode(called.getOwner()));
        }
        return Optional.empty();
    }

    /** Whether the code calls {@code getBean}, itself or through generic helpers of the tests. */
    private static boolean fetches(JavaCodeUnit unit, Set<JavaCodeUnit> seen) {
        return seen.add(unit) && (callsGetBean(unit) || unit.getAccessesFromSelf().stream()
                .flatMap(access -> testCodeCalled(access).stream())
                .anyMatch(called -> answersTheClassAskedFor(called) && fetches(called, seen)));
    }

    /** Whether the code unit is a {@code <T> T name(Class<T> ...)}: it hands out what the caller names. */
    private static boolean answersTheClassAskedFor(JavaCodeUnit unit) {
        return unit.getReturnType() instanceof JavaTypeVariable<?>
                && unit.getRawParameterTypes().stream().anyMatch(type -> type.isEquivalentTo(Class.class));
    }

    private static boolean callsGetBean(JavaCodeUnit unit) {
        // a helper is asked about once for every call of it, so its answer is kept
        return ASKS_A_CONTAINER.computeIfAbsent(unit, asked -> asked.getAccessesFromSelf().stream()
                .anyMatch(access -> access.getTargetOwner().isAssignableTo(BEAN_FACTORY)
                        && access.getTarget().getName().startsWith("getBean")));
    }

    /** Whether a constructor of the whole asks for the part, as itself, as an interface of it or inside a generic type. */
    private static boolean takes(JavaClass whole, JavaClass part) {
        return whole.getConstructors().stream().flatMap(constructor -> constructor.getParameterTypes().stream())
                .flatMap(parameter -> parameter.getAllInvolvedRawTypes().stream())
                .anyMatch(asked -> asked.getName().startsWith(OWN_PACKAGE) && part.isAssignableTo(asked.getName()));
    }

    /** The outermost of the class and the classes that it is declared in, as far as they are among the classes given. */
    private static JavaClass outermost(JavaClass type, Set<JavaClass> present) {
        List<JavaClass> among = withEnclosing(type).filter(present::contains).toList();
        return among.isEmpty() ? type : among.getLast();
    }

    /** Whether the class was compiled from a source set other than main. */
    public static boolean isTestCode(JavaClass type) {
        String uri = type.getSource().map(source -> source.getUri().toString()).orElse("");
        return uri.contains("/build/classes/java/") && !uri.contains("/build/classes/java/main/");
    }

    /**
     * Whether the class is none of the shared tools of the tests. Those are in the packages of the test platform in a source set
     * that tests share (the database and browser parts of the platform, the test fixtures of a module), or in the main code of the
     * platform, which is no test code to these rules. A test class that is put into such a package of a test source set is not in
     * the place.
     */
    private static boolean isNoSharedTool(JavaClass type) {
        String uri = type.getSource().map(source -> source.getUri().toString()).orElse("");
        boolean ofThePlatform = type.getPackageName().startsWith("org.veridger.testing")
                || type.getPackageName().startsWith("org.veridger.testplatform");
        return !ofThePlatform || Stream.of("database", "browser", "testFixtures")
                .noneMatch(set -> uri.contains("/build/classes/java/" + set + "/"));
    }

    private static boolean isHttpOrJdbcClient(JavaClass type) {
        String name = type.getName();
        return name.startsWith("java.net.http.") || name.startsWith("org.apache.hc.")
                || "java.sql.Connection".equals(name) || "java.sql.DriverManager".equals(name);
    }

    /**
     * PSA in test code, for the packages whose services are bound to neither: a test calls HTTP and the database through the
     * shared tools, so what a request or a transaction is stands in one place. Refused is a call of a client or a connection
     * and a type of the test that is one. A test may hold such an object and hand it to the product.
     */
    public static ArchRule testsUseNoClientOfTheirOwn(String... packages) {
        return classes().that().resideInAnyPackage(packages)
                .and(DescribedPredicate.describe("are no shared tool", ArchitectureRules::isNoSharedTool))
                .should(makeNo("call no HTTP client and no connection",
                        access -> isHttpOrJdbcClient(access.getTargetOwner())))
                .andShould(ArchCondition.from(DescribedPredicate.describe("are no client themselves",
                        (JavaClass type) -> Stream.concat(type.getAllRawSuperclasses().stream(),
                                type.getAllRawInterfaces().stream()).noneMatch(ArchitectureRules::isHttpOrJdbcClient))));
    }

    /** As {@link #noHandMadeCommit}, for test code: only the shared tools commit or roll back by hand. */
    public static ArchRule testsCommitThroughTheSharedTools() {
        return classes().that(DescribedPredicate.describe("are no shared tool", ArchitectureRules::isNoSharedTool))
                .should(makeNo("commit or roll back nothing by hand", ArchitectureRules::commitsByHand));
    }

    private static boolean commitsByHand(JavaAccess<?> access) {
        return access.getTargetOwner().isAssignableTo(java.sql.Connection.class)
                && Set.of("commit", "rollback", "setAutoCommit").contains(access.getTarget().getName())
                || access.getTargetOwner().isAssignableTo("org.springframework.transaction.PlatformTransactionManager")
                        && Set.of("getTransaction", "commit", "rollback").contains(access.getTarget().getName());
    }

    /** Whether the access makes an instance; the call of a constructor of the same instance or its superclass makes none. */
    private static boolean makesAnInstance(JavaAccess<?> access) {
        return JavaConstructor.CONSTRUCTOR_NAME.equals(access.getTarget().getName())
                && !(access.getOrigin().isConstructor() && access.getOriginOwner().isAssignableTo(access.getTargetOwner().getName()));
    }

    /**
     * The code that may run when the unit runs: what it calls or refers to, the methods that override those, and what gave a field
     * that it reads its value.
     */
    private static Set<JavaCodeUnit> reachedFrom(JavaCodeUnit start) {
        Set<JavaCodeUnit> reached = new HashSet<>(Set.of(start));
        Deque<JavaCodeUnit> open = new ArrayDeque<>(reached);
        while (!open.isEmpty()) {
            nextUnits(open.pop()).stream().filter(reached::add).forEach(open::push);
        }
        return reached;
    }

    /** The code that may run directly from the unit, worked out once however many starts reach it. */
    private static List<JavaCodeUnit> nextUnits(JavaCodeUnit unit) {
        return NEXT_UNITS.computeIfAbsent(unit,
                from -> from.getAccessesFromSelf().stream().flatMap(ArchitectureRules::codeBehind).distinct().toList());
    }

    private static Stream<JavaCodeUnit> codeBehind(JavaAccess<?> access) {
        return switch (access.getTarget()) {
            case AccessTarget.FieldAccessTarget field -> field.resolveMember().stream()
                    .flatMap(read -> read.getAccessesToSelf().stream())
                    .filter(write -> write.getAccessType() == JavaFieldAccess.AccessType.SET).map(JavaAccess::getOrigin);
            case AccessTarget.CodeUnitAccessTarget unit -> Stream.concat(unit.resolveMember().stream(),
                    JavaConstructor.CONSTRUCTOR_NAME.equals(unit.getName()) ? Stream.of()
                            : overrides(unit).stream());
            default -> Stream.of();
        };
    }

    /** A method as a call names it: the type that it is called on, and its name with the types of its parameters. */
    private record Called(JavaClass owner, String signature) {
    }

    /** The methods of the subclasses that may run instead of the called one. */
    private static List<JavaCodeUnit> overrides(AccessTarget.CodeUnitAccessTarget target) {
        Called called = new Called(target.getOwner(), signature(target.getName(), target.getRawParameterTypes()));
        return OVERRIDES.computeIfAbsent(called, asked -> asked.owner().getAllSubclasses().stream()
                .<JavaCodeUnit>flatMap(type -> Optional.ofNullable(declaredMethods(type).get(asked.signature())).stream())
                .toList());
    }

    /** The methods of the class by their signature, so that looking one up does not go through them all. */
    private static Map<String, JavaMethod> declaredMethods(JavaClass type) {
        return DECLARED_METHODS.computeIfAbsent(type, declaring -> declaring.getMethods().stream()
                .collect(Collectors.toMap(method -> signature(method.getName(), method.getRawParameterTypes()),
                        method -> method, (first, _) -> first)));
    }

    private static String signature(String name, List<JavaClass> parameterTypes) {
        return parameterTypes.stream().map(JavaClass::getName).collect(Collectors.joining(",", name + "(", ")"));
    }

    private static final Set<String> JSON_MAPPERS = Set.of("tools.jackson.databind.json.JsonMapper",
            "tools.jackson.databind.ObjectMapper");
    private static final Set<String> MAKES_A_MAPPER = Set.of("builder", "shared", JavaConstructor.CONSTRUCTOR_NAME);

    /**
     * TXD-007 (principle 3.7 and 2.2 category 2): a Spring module makes no {@code JsonMapper} of its own, no
     * {@code JsonMapper.builder()}, no {@code JsonMapper.shared()} and no {@code new JsonMapper()}: the Spring Boot bean is
     * injected, so that every JSON is written and read with the same settings.
     */
    public static ArchRule noOwnJsonMapper() {
        return noClasses().should().accessTargetWhere(DescribedPredicate.describe("makes a JsonMapper",
                (JavaAccess<?> access) -> JSON_MAPPERS.contains(access.getTargetOwner().getName())
                        && MAKES_A_MAPPER.contains(access.getTarget().getName())));
    }

    private static final String TRANSACTIONAL = "org.springframework.transaction.annotation.Transactional";
    private static final String SERVICE = "org.springframework.stereotype.Service";

    /**
     * ARC-013 / TXD-005 (principle 4.4): nothing opens a transaction by hand. A transaction is declared with
     * {@code @Transactional} on a service method; {@code TransactionTemplate} (made with {@code new}, or injected) is not used.
     */
    public static ArchRule noTransactionTemplate() {
        return noClasses().should().dependOnClassesThat()
                .haveFullyQualifiedName("org.springframework.transaction.support.TransactionTemplate");
    }

    private static final Set<String> SAVEPOINT_OWNERS = Set.of("org.springframework.transaction.TransactionStatus",
            "org.springframework.transaction.SavepointManager");
    private static final Set<String> SAVEPOINT_METHODS = Set.of("createSavepoint", "rollbackToSavepoint",
            "releaseSavepoint");

    /**
     * TXF-001 (principle 4.4): no class manages a transaction or a savepoint by hand: {@code TransactionAspectSupport} (the
     * handle of the current transaction: {@code currentTransactionStatus()}, {@code setRollbackOnly()}) is not used, and neither
     * are the savepoint methods of {@code TransactionStatus} ({@code createSavepoint}, {@code rollbackToSavepoint},
     * {@code releaseSavepoint}). Nor is there a transaction by annotation that stands in for one made by hand: no
     * {@code Propagation.NESTED} (a savepoint), no {@code REQUIRES_NEW} and no {@code MANDATORY} anywhere in production code, which
     * {@code PrincipleRules.nonDefaultPropagation} (TXP-001) checks in every module. One use case is one service method and one
     * transaction (principle 4.4); a change that loses a race is not taken back alone and continued, it ends the call with the
     * translated error and the whole transaction is rolled back.
     */
    public static ArchRule noHandMadeTransactionControl() {
        // Spring is no dependency of this module (it knows no framework class), so the names are texts
        DescribedPredicate<JavaMethodCall> savepointCall = DescribedPredicate.describe(
                "call createSavepoint, rollbackToSavepoint or releaseSavepoint of TransactionStatus or SavepointManager",
                call -> SAVEPOINT_OWNERS.contains(call.getTargetOwner().getName())
                        && SAVEPOINT_METHODS.contains(call.getTarget().getName()));
        return noClasses().should().dependOnClassesThat()
                .haveFullyQualifiedName("org.springframework.transaction.interceptor.TransactionAspectSupport")
                .orShould().callMethodWhere(savepointCall);
    }

    private static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";

    /**
     * TXD-010 (principles 3.9 and 4.4): no class makes its own database plumbing: no {@code JdbcClient.create(..)}, no
     * {@code new TransactionTemplate(..)} and no {@code new DataSourceTransactionManager(..)} in production code outside a
     * {@code @Configuration} class. The {@code JdbcClient} and the transaction manager are beans of the container (Spring Boot's,
     * or a {@code @Bean} method of a configuration for a second data source), and a transaction is {@code @Transactional}.
     *
     * @param allowedClassNames classes that still do, each to be named in the test with its reason (a finding if there are
     *                          more than the test says)
     */
    public static ArchRule noOwnJdbcPlumbing(String... allowedClassNames) {
        java.util.Set<String> allowed = java.util.Set.of(allowedClassNames);
        DescribedPredicate<JavaClass> notAConfiguration = DescribedPredicate.describe(
                "are no @Configuration class and not one of the named exceptions",
                type -> !type.isAnnotatedWith(CONFIGURATION) && !allowed.contains(type.getName()));
        DescribedPredicate<JavaMethodCall> createsJdbcClient = DescribedPredicate.describe("call JdbcClient.create(..)",
                call -> "org.springframework.jdbc.core.simple.JdbcClient".equals(call.getTargetOwner().getName())
                        && "create".equals(call.getTarget().getName()));
        DescribedPredicate<JavaConstructorCall> createsTransactionPlumbing = DescribedPredicate.describe(
                "call a constructor of TransactionTemplate or DataSourceTransactionManager",
                call -> "org.springframework.transaction.support.TransactionTemplate".equals(call.getTargetOwner().getName())
                        || "org.springframework.jdbc.datasource.DataSourceTransactionManager"
                                .equals(call.getTargetOwner().getName()));
        return noClasses().that(notAConfiguration).should().callMethodWhere(createsJdbcClient)
                .orShould().callConstructorWhere(createsTransactionPlumbing);
    }

    /**
     * ARC-013 / TXD-005: the transaction boundary is the service layer. A class that is no {@code @Service} (a repository, a
     * controller, a command, a tool, a configuration) is not annotated with {@code @Transactional}.
     */
    public static ArchRule transactionalOnlyOnServiceClasses() {
        return noClasses().that().areNotAnnotatedWith(SERVICE).should().beAnnotatedWith(TRANSACTIONAL);
    }

    /** ARC-013 / TXD-005: the same for a method: only a method of a {@code @Service} is {@code @Transactional}. */
    public static ArchRule transactionalOnlyOnServiceMethods() {
        return noMethods().that().areDeclaredInClassesThat().areNotAnnotatedWith(SERVICE).should()
                .beAnnotatedWith(TRANSACTIONAL);
    }

    /** ARC-019 / ARC-024: no time without the injected Clock, no default zone, no old date classes. */
    public static ArchRule noAmbientTime(String... allowedPackages) {
        DescribedPredicate<JavaMethodCall> nowWithoutClock = DescribedPredicate.describe(
                "calls a java.time now(..) overload that does not take a Clock",
                call -> "now".equals(call.getTarget().getName())
                        && "java.time".equals(call.getTargetOwner().getPackageName())
                        && call.getTarget().getRawParameterTypes().stream()
                                .noneMatch(p -> p.isAssignableTo(Clock.class)));
        return noClasses().that().resideOutsideOfPackages(allowedPackages)
                .should().callMethodWhere(nowWithoutClock)
                .orShould().callMethod(java.time.ZoneId.class, "systemDefault")
                .orShould().callMethod(Clock.class, "systemDefaultZone")
                .orShould().callMethod(TimeZone.class, "getDefault")
                .orShould().callMethod(TimeZone.class, "setDefault", TimeZone.class)
                .orShould().callMethod(java.util.Calendar.class, "getInstance")
                .orShould().callMethod(System.class, "currentTimeMillis")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(Date.class.getName());
    }

    /** ARC-022 / DOM-035: aggregates are records, enums or interfaces. */
    public static ArchRule modelTypesAreRecordsEnumsOrInterfaces() {
        return modelTypesAreRecordsEnumsOrInterfaces("org.veridger.domain.model");
    }

    /**
     * The same rule for another package (the negative control points it at a fixture package). Classes the compiler generates
     * (synthetic, such as the switch map {@code X$1} of a {@code switch} over an enum, or anonymous) are not handwritten
     * model types and are skipped; a handwritten plain class is still refused.
     */
    public static ArchRule modelTypesAreRecordsEnumsOrInterfaces(String packageName) {
        return com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that()
                .resideInAPackage(packageName)
                .should(new com.tngtech.archunit.lang.ArchCondition<>("be a record, an enum or an interface") {
                    @Override
                    public void check(JavaClass item, com.tngtech.archunit.lang.ConditionEvents events) {
                        boolean generated = item.getModifiers().contains(com.tngtech.archunit.core.domain.JavaModifier.SYNTHETIC)
                                || item.isAnonymousClass();
                        boolean ok = generated || item.isRecord() || item.isEnum() || item.isInterface();
                        events.add(new com.tngtech.archunit.lang.SimpleConditionEvent(item, ok,
                                item.getName() + (ok ? " is fine" : " is not a record, enum or interface")));
                    }
                });
    }

    /** ARC-022 / DOM-035: no boolean or zone-bearing time component in an aggregate (batch operations excepted). */
    public static ArchRule aggregatesHaveNoBooleanNorLocalTime() {
        return noFields().that().areDeclaredInClassesThat().resideInAPackage("org.veridger.domain.model")
                .and().areDeclaredInClassesThat().haveNameNotMatching(".*BatchOp.*")
                .should().haveRawType(boolean.class)
                .orShould().haveRawType(Boolean.class)
                .orShould().haveRawType(java.time.LocalDateTime.class)
                .orShould().haveRawType(java.time.ZonedDateTime.class)
                .orShould().haveRawType(java.time.OffsetDateTime.class)
                .orShould().haveRawType(java.time.ZoneId.class);
    }
}
