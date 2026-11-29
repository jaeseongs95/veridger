// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.fileguard.samples.AsksTheViews;
import org.veridger.fileguard.samples.ChangesThePermissions;
import org.veridger.fileguard.samples.MakesAPermissionAttribute;
import org.veridger.fileguard.samples.NamesTheViews;
import org.veridger.fileguard.samples.ReadsTheAttributes;
import org.veridger.fileguard.samples.UsesTheFilesModule;
import org.veridger.testing.ArchitectureRules;

/**
 * R9-D0091 R9-D0092 (D-0045): the structure guard {@link ArchitectureRules#fileSystemCapabilityIsProbedInFilesOnly()} on itself. It
 * finds each way a class outside {@code ledger-files} asks for the kind of a file system or makes the permissions of a file (and
 * names the class), and it lets pass what a class does with the module: a guard that finds nothing would pass the very code it is
 * made to refuse.
 */
class FileGuardRuleTest {

    private static final ArchRule RULE = ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly();

    private static JavaClasses classes(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }

    static Stream<Class<?>> theCallersTheRuleRefuses() {
        return Stream.of(AsksTheViews.class, NamesTheViews.class, ReadsTheAttributes.class, MakesAPermissionAttribute.class,
                ChangesThePermissions.class);
    }

    @ParameterizedTest
    @MethodSource("theCallersTheRuleRefuses")
    @DisplayName("R9-D0091 R9-D0092 a class outside ledger-files that asks the views, names a view or an attribute set of a kind of file system, makes a permission attribute or sets permissions is refused, and the message names it")
    void aCallerThatDecidesByTheKindIsRefused(Class<?> caller) {
        assertThatThrownBy(() -> RULE.check(classes(caller))).isInstanceOf(AssertionError.class)
                .hasMessageContaining(caller.getName());
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a class that takes the kind, the creation attributes and the protection from ledger-files, reads basic attributes and the owner and holds a mode as a value passes")
    void aCallerOfTheFilesModulePasses() {
        RULE.check(classes(UsesTheFilesModule.class));
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 the module ledger-files itself (which asks, names and makes all of it) is not a subject of the rule")
    void theFilesModuleIsNotASubject() {
        JavaClasses files = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.veridger.files");
        assertThat(files.stream().anyMatch(type -> type.getName().equals(FileKind.class.getName()))).isTrue();
        // no class outside the module is in the import: the rule has nothing to check, which is the answer (and not a failure)
        RULE.allowEmptyShould(true).check(files);
    }
}
