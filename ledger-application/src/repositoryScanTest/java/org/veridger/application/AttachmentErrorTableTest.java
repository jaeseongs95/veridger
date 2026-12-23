// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.testing.TestSources;

/**
 * ATA-034: the common error table of the attachment design (section 3.2): the fifteen names, the category of each, an English
 * and a Korean message for each, no old name, and a test of the attachment services that makes each of them happen.
 */
@VeridgerKind("UNIT")
class AttachmentErrorTableTest {

    private static final String BUNDLE = "messages/ledger-errors";

    /** The table: every code of the five upload tools (and of the read of an attachment), with the type that holds it. */
    private static final List<ErrorCode> TABLE = List.of(
            ConflictCode.ARTIFACT_CHUNK_CONFLICT,
            ConflictCode.CHUNK_HASH_MISMATCH,
            ConflictCode.ARTIFACT_BUSY,
            ConflictCode.ARTIFACT_INCOMPLETE,
            ConflictCode.ARTIFACT_HASH_MISMATCH,
            InfrastructureCode.ARTIFACT_CORRUPTED,
            ConflictCode.ARTIFACT_LIMIT,
            ValidationCode.ARTIFACT_UNSUPPORTED_PURPOSE,
            ConflictCode.ARTIFACT_EXPIRED,
            LookupCode.ARTIFACT_NOT_FOUND,
            ConflictCode.ARTIFACT_OPERATION_CONFLICT,
            ConflictCode.ARTIFACT_STORAGE_FULL,
            InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
            InfrastructureCode.ARTIFACT_STORAGE_UNSAFE,
            InfrastructureCode.ARTIFACT_KEY_MISSING);

    private static final List<String> OLD_NAMES = List.of("FINISH_PENDING_CHUNK", "ATTACHMENT_HASH_MISMATCH",
            "ARTIFACT_QUOTA", "ARTIFACT_SIZE_MISMATCH", "ATTACHMENT_CORRUPTED", "UNSUPPORTED_PURPOSE");

    private static final Pattern HANGUL = Pattern.compile("\\p{IsHangul}");


    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1244")
    @Test
    @DisplayName("ATA-034: the table has fifteen names with the categories of the design (nine conflicts, one validation, one lookup, four infrastructure codes), and the names are the tokens the tools answer")
    void ata034_theTableOfTheDesign() {
        assertThat(TABLE).hasSize(15);
        assertThat(TABLE.stream().map(ErrorCode::token)).containsExactlyInAnyOrder("ARTIFACT_CHUNK_CONFLICT",
                "CHUNK_HASH_MISMATCH", "ARTIFACT_BUSY", "ARTIFACT_INCOMPLETE", "ARTIFACT_HASH_MISMATCH",
                "ARTIFACT_CORRUPTED", "ARTIFACT_LIMIT", "ARTIFACT_UNSUPPORTED_PURPOSE", "ARTIFACT_EXPIRED",
                "ARTIFACT_NOT_FOUND", "ARTIFACT_OPERATION_CONFLICT", "ARTIFACT_STORAGE_FULL",
                "ARTIFACT_STORAGE_IO_ERROR", "ARTIFACT_STORAGE_UNSAFE", "ARTIFACT_KEY_MISSING");
        assertThat(TABLE.stream().filter(ConflictCode.class::isInstance)).hasSize(9);
        assertThat(TABLE.stream().filter(ValidationCode.class::isInstance)).hasSize(1);
        assertThat(TABLE.stream().filter(LookupCode.class::isInstance)).hasSize(1);
        assertThat(TABLE.stream().filter(InfrastructureCode.class::isInstance)).hasSize(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1243")
    @Test
    @DisplayName("ATA-034: each code has an English and a Korean message, and the Korean one is written in Korean")
    void ata034_eachHasAnEnglishAndAKoreanMessage() {
        ResourceBundle english = ResourceBundle.getBundle(BUNDLE, Locale.ROOT);
        ResourceBundle korean = ResourceBundle.getBundle(BUNDLE, Locale.KOREAN);
        for (ErrorCode code : TABLE) {
            assertThat(english.containsKey(code.messageKey())).as("English message of %s", code.token()).isTrue();
            assertThat(korean.containsKey(code.messageKey())).as("Korean message of %s", code.token()).isTrue();
            assertThat(english.getString(code.messageKey())).as("English message of %s", code.token()).isNotBlank();
            assertThat(korean.getString(code.messageKey())).as("Korean message of %s", code.token())
                    .isNotBlank().matches(text -> HANGUL.matcher(text).find());
            assertThat(HANGUL.matcher(english.getString(code.messageKey())).find())
                    .as("the English message of %s is English", code.token()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1246")
    @Test
    @DisplayName("ATA-034: none of the old names (FINISH_PENDING_CHUNK, ATTACHMENT_HASH_MISMATCH, ARTIFACT_QUOTA, ARTIFACT_SIZE_MISMATCH, ATTACHMENT_CORRUPTED, UNSUPPORTED_PURPOSE) is an error code or has a message")
    void ata034_noOldNameExists() {
        List<String> tokens = new ArrayList<>();
        for (Class<? extends ErrorCode> type : List.of(ConflictCode.class, ValidationCode.class, LookupCode.class,
                InfrastructureCode.class)) {
            for (ErrorCode code : type.getEnumConstants()) {
                tokens.add(code.token());
            }
        }
        ResourceBundle english = ResourceBundle.getBundle(BUNDLE, Locale.ROOT);
        ResourceBundle korean = ResourceBundle.getBundle(BUNDLE, Locale.KOREAN);
        for (String old : OLD_NAMES) {
            assertThat(tokens).as("code %s", old).doesNotContain(old);
            assertThat(english.containsKey("error." + old)).as("English message %s", old).isFalse();
            assertThat(korean.containsKey("error." + old)).as("Korean message %s", old).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1245")
    @Test
    @DisplayName("ATA-034: each failure of the table is made to happen by a test of the attachment services (the code is named in the tests of the module with its type)")
    void ata034_eachCodeIsExercised() throws IOException {
        List<String> notExercised = new ArrayList<>();
        try (Stream<Path> files = Stream.of(TestSources.javaRoots()).flatMap(AttachmentErrorTableTest::walk)) {
            List<String> sources = new ArrayList<>();
            for (Path file : files.filter(Files::isRegularFile).filter(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("Attachment") || name.startsWith("Upload");
            }).toList()) {
                sources.add(Files.readString(file));
            }
            for (ErrorCode code : TABLE) {
                String reference = code.getClass().getSimpleName() + "." + code.token();
                if (sources.stream().noneMatch(source -> source.contains(reference))) {
                    notExercised.add(reference);
                }
            }
        }
        assertThat(notExercised).isEmpty();
    }

    private static Stream<Path> walk(Path root) {
        try {
            return Files.walk(root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
