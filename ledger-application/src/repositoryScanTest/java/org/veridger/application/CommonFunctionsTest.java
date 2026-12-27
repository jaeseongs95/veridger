// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.McpCallerResolver;
import org.veridger.application.gate.ReadGate;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.TestJobs;
import org.veridger.application.write.WriteCommand;
import org.veridger.testing.ArchitectureRules;

/**
 * The functions that every service call has in common (the proof of the caller, the grants, the operation key and the reason, the
 * acknowledgement of the work rules, the history) are tested where they are written. These tests check that no service call goes
 * without them, so that the tests of a service need not. The console calls name an owner who has signed in
 * ({@code OwnerIdentity}) and are no part of this, and neither are the gates.
 */
@VeridgerKind("UNIT")
class CommonFunctionsTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.application");
    private static final String WRITE_OPERATION = "org.veridger.application.write.WriteOperation";

    /**
     * Whether the method, or a method of this module that it calls (those of an anonymous class that it makes too), calls one of the
     * {@code targets}.
     */
    private static boolean reaches(JavaMethod start, Predicate<AccessTarget> targets) {
        Set<JavaMethod> seen = new HashSet<>(Set.of(start));
        Deque<JavaMethod> open = new ArrayDeque<>(seen);
        while (!open.isEmpty()) {
            JavaMethod method = open.remove();
            List<AccessTarget> called = Stream.<JavaAccess<?>>concat(method.getMethodCallsFromSelf().stream(),
                    method.getMethodReferencesFromSelf().stream()).<AccessTarget>map(JavaAccess::getTarget).toList();
            if (called.stream().anyMatch(targets)) {
                return true;
            }
            Stream<JavaMethod> ofAnonymousClasses = method.getConstructorCallsFromSelf().stream()
                    .map(JavaAccess::getTargetOwner).filter(JavaClass::isAnonymousClass)
                    .flatMap(type -> type.getMethods().stream());
            Stream.concat(called.stream().flatMap(target -> target.resolveMember().stream())
                            .filter(JavaMethod.class::isInstance).map(JavaMethod.class::cast), ofAnonymousClasses)
                    .filter(next -> MAIN.contain(next.getOwner().getName())).filter(seen::add).forEach(open::add);
        }
        return false;
    }

    private static Predicate<AccessTarget> of(Class<?> owner, String... names) {
        return target -> target.getOwner().isAssignableTo(owner)
                && Arrays.stream(names).anyMatch(name -> target.getName().startsWith(name));
    }

    /** The public methods of the components with a parameter that {@code parameter} takes. */
    private static List<JavaMethod> entries(Predicate<java.lang.reflect.Parameter> parameter) {
        return MAIN.stream().filter(type -> type.isMetaAnnotatedWith(Component.class))
                .flatMap(type -> type.getMethods().stream())
                .filter(method -> method.getModifiers().contains(JavaModifier.PUBLIC)
                        && !method.getModifiers().contains(JavaModifier.SYNTHETIC))
                .filter(method -> Arrays.stream(method.reflect().getParameters()).anyMatch(parameter))
                .toList();
    }

    private static List<JavaClass> writeOperations() {
        return MAIN.stream().filter(type -> type.isAssignableTo(WRITE_OPERATION)
                && !type.getModifiers().contains(JavaModifier.ABSTRACT)).toList();
    }

    private static boolean noneReaches(JavaClass type, Predicate<AccessTarget> targets) {
        return type.getMethods().stream().noneMatch(method -> reaches(method, targets));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7885")
    @Test
    @DisplayName("every service call that is given the attestation of its caller has it proven, and all but whoami look at the grants of the caller")
    void everyCallerIsProvenAndNeedsAGrant() {
        List<JavaMethod> calls = entries(parameter -> parameter.getType() == String.class
                && "actor".equals(parameter.getName())).stream()
                .filter(call -> !call.getOwner().getPackage().equals(MAIN.get(WriteGate.class).getPackage())).toList();
        Predicate<AccessTarget> grants = of(ReadGate.class, "open").or(of(WriteGate.class, "open", "requireLive",
                "requireAnyLive", "authorize"));

        assertThat(calls).as("the calls that take an attestation").isNotEmpty();
        assertSoftly(softly -> {
            softly.assertThat(calls).filteredOn(call -> !reaches(call, of(McpCallerResolver.class, "verify", "prove")))
                    .as("calls that do not prove their caller").isEmpty();
            softly.assertThat(calls)
                    .filteredOn(call -> !call.getOwner().isEquivalentTo(WhoamiService.class) && !reaches(call, grants))
                    .as("calls that ask for no grant").isEmpty();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7886")
    @Test
    @DisplayName("every service call that is given a write command runs it through the one course of a write: the gate, the reason, the operation key and its receipt")
    void everyCommandTakesTheCourseOfAWrite() {
        // these two only accept a call for later; its work is carried out by TestJobs.carryOut
        Set<String> accepting = Set.of("TestJobs", "TestJobSteps");
        List<JavaMethod> calls = entries(parameter -> WriteCommand.class.isAssignableFrom(parameter.getType())).stream()
                .filter(call -> !accepting.contains(call.getOwner().getSimpleName())).toList();
        Predicate<AccessTarget> course = target -> target.getOwner().isAssignableTo(WRITE_OPERATION)
                && target.getName().startsWith("run");

        assertThat(calls).as("the calls that take a write command").isNotEmpty();
        assertThat(calls).filteredOn(call -> !reaches(call, course)).as("writes that go round the course").isEmpty();
        assertThat(MAIN.get(TestJobs.class).getMethods()).filteredOn(method -> "carryOut".equals(method.getName()))
                .as("the work of a call that was accepted for later").hasSize(1).allMatch(method -> reaches(method, course));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7887")
    @Test
    @DisplayName("every write operation asks for the grants of its targets, writes its history, and is held to the work rules by the write context or by itself; only the acknowledgement of the rules is not")
    void everyWriteOperationIsAuthorizedHeldToTheRulesAndRecorded() {
        List<JavaClass> operations = writeOperations();

        assertThat(operations).as("one operation for each write command")
                .hasSameSizeAs(WriteCommand.class.getPermittedSubclasses());
        assertSoftly(softly -> {
            softly.assertThat(operations).filteredOn(type -> noneReaches(type, of(WriteGate.class, "authorize")))
                    .as("operations that ask for no grant").isEmpty();
            softly.assertThat(operations).filteredOn(type -> noneReaches(type, of(HistoryWriter.class, "append")))
                    .as("operations without a history").isEmpty();
            softly.assertThat(operations).filteredOn(type -> type.getMethods().stream()
                            .anyMatch(method -> "enforceRulesAck".equals(method.getName()))
                            && type.getMethodCallsFromSelf().stream().map(JavaAccess::getTarget)
                                    .noneMatch(of(WorkRuleAckGate.class, "requireAcknowledged")))
                    .as("operations that the work rules do not hold").extracting(JavaClass::getSimpleName)
                    .containsExactly("RulesAckOperation");
        });
    }
}
