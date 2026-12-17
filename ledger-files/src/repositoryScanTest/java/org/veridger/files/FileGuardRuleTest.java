// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.fileguard.samples.AsksTheViews;
import org.veridger.fileguard.samples.ChangesThePermissions;
import org.veridger.fileguard.samples.MakesAPermissionAttribute;
import org.veridger.fileguard.samples.NamesTheViews;
import org.veridger.fileguard.samples.ReadsTheAttributes;
import org.veridger.fileguard.samples.UsesTheFilesModule;
import org.veridger.testing.ArchitectureRules;

/**
 * ARC-033: the structure rule that keeps the questions about the kind of a file system in this module, checked on itself. It refuses
 * each way a class outside the module decides by the kind (and names the class), and it lets pass what a class does with the module:
 * a rule that finds nothing would pass the very code it is made to refuse.
 */
class FileGuardRuleTest {

    private static final ArchRule RULE = ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly();

    static Stream<Class<?>> theCallersTheRuleRefuses() {
        return Stream.of(AsksTheViews.class, NamesTheViews.class, ReadsTheAttributes.class, MakesAPermissionAttribute.class,
                ChangesThePermissions.class);
    }

    @ParameterizedTest
    @MethodSource("theCallersTheRuleRefuses")
    @VeridgerCase(testRef = "org.veridger.files.FileGuardRuleTest.aCallerThatDecidesByTheKindIsRefused(Class)")
    @DisplayName("a class outside the module that asks the views, names a view or the attributes of a kind, makes a permission "
            + "attribute or sets permissions is refused, and the message names it")
    void aCallerThatDecidesByTheKindIsRefused(Class<?> caller) {
        assertThatThrownBy(() -> RULE.check(new ClassFileImporter().importClasses(caller))).isInstanceOf(AssertionError.class)
                .hasMessageContaining(caller.getName());
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileGuardRuleTest.aCallerOfTheFilesModulePasses()")
    @DisplayName("a class that takes the kind, the creation attributes and the protection from the module, reads basic attributes and "
            + "the owner and holds a mode as a value passes")
    void aCallerOfTheFilesModulePasses() {
        RULE.check(new ClassFileImporter().importClasses(UsesTheFilesModule.class));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileGuardRuleTest.theFilesModuleIsNotASubject()")
    @DisplayName("the module itself, which asks, names and makes all of it, is not a subject of the rule")
    void theFilesModuleIsNotASubject() {
        var module = ArchitectureRules.productionClasses("org.veridger.files");

        assertThat(module.contain(FileKind.class)).isTrue();
        RULE.allowEmptyShould(true).check(module);
    }
}
