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
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;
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
        Set<JavaClass> made = all.stream().flatMap(type -> type.getMethods().stream()).filter(method -> method.isAnnotatedWith(BEAN))
                .flatMap(method -> Stream.concat(Stream.of(method.getRawReturnType()), reachedFrom(method).stream()
                        .flatMap(unit -> unit.getAccessesFromSelf().stream()).filter(ArchitectureRules::makesAnInstance)
                        .map(JavaAccess::getTargetOwner)
                        .filter(type -> type.isAssignableTo(method.getRawReturnType().getName()))))
                .collect(Collectors.toSet());
        return classes().that(DescribedPredicate.describe("are beans",
                type -> type.isAnnotatedWith(COMPONENT) || type.isMetaAnnotatedWith(COMPONENT) || made.contains(type)))
                .should(ArchCondition.from(DescribedPredicate.describe("have one constructor at most",
                        type -> type.getConstructors().size() <= 1)));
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
            open.pop().getAccessesFromSelf().stream().flatMap(ArchitectureRules::codeBehind).filter(reached::add).forEach(open::push);
        }
        return reached;
    }

    private static Stream<JavaCodeUnit> codeBehind(JavaAccess<?> access) {
        return switch (access.getTarget()) {
            case AccessTarget.FieldAccessTarget field -> field.resolveMember().stream()
                    .flatMap(read -> read.getAccessesToSelf().stream())
                    .filter(write -> write.getAccessType() == JavaFieldAccess.AccessType.SET).map(JavaAccess::getOrigin);
            case AccessTarget.CodeUnitAccessTarget unit -> Stream.concat(unit.resolveMember().stream(),
                    JavaConstructor.CONSTRUCTOR_NAME.equals(unit.getName()) ? Stream.of()
                            : unit.getOwner().getAllSubclasses().stream().flatMap(type -> type.tryGetMethod(unit.getName(),
                                    unit.getRawParameterTypes().stream().map(JavaClass::getName).toArray(String[]::new)).stream()));
            default -> Stream.of();
        };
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
