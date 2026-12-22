// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.system.InstalledProduct;

/** The tests of the purposes stay outside the product: what they see is what people and agents see. */
class PurposePackageTest {

    /** A class of the product, or one that leads to its database, as compiled code names it. */
    private static final Pattern INSIDE = Pattern.compile("org/veridger/[\\w/$]+|javax?/sql/\\w+|org/postgresql/\\w+");

    @Test
    @DisplayName("the tests of the purposes use no class of the product and no database")
    void theTestsStayOutsideTheProduct() throws IOException, URISyntaxException {
        String own = PurposePackageTest.class.getPackageName().replace('.', '/') + "/";
        Path classes = Path.of(PurposePackageTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).resolve(own);
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.list(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                for (PoolEntry entry : ClassFile.of().parse(file).constantPool()) {
                    if (entry instanceof Utf8Entry text) {
                        INSIDE.matcher(text.stringValue()).results().map(MatchResult::group).forEach(used::add);
                    }
                }
            }
        }

        assertThat(used).as("the scan reads the classes").contains(own + "Session");
        assertThat(used.stream().filter(name -> !name.startsWith(own)))
                .containsExactly(InstalledProduct.class.getName().replace('.', '/'));
    }
}
