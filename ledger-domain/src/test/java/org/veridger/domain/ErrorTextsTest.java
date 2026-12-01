// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.rule.ToolContract;

/**
 * DOM-051 (docs/testing/TEST_CASES.md): the error texts that reach an agent say what the code does. PROJECT_MOVE_FORBIDDEN is
 * thrown for an issue that names a project on edit, for a specification with a server-issued id or with child specifications, and for
 * a task with a server-issued id; VERIFY_NEEDS_REVIEWER_LOGIN is thrown for a verification, a withdrawal or a correction of one through
 * the author tools, and the tools that the agent has to use are named.
 */
class ErrorTextsTest {

    private static final Pattern TOOL = Pattern.compile("\\b(?:ledger|artifact)_[a-z][a-z0-9_]*");

    private static ResourceBundle errors(Locale locale) {
        return ResourceBundle.getBundle("messages/ledger-errors", locale);
    }

    private static ResourceBundle reasons(Locale locale) {
        return ResourceBundle.getBundle("messages/ledger-reasons", locale);
    }

    @Test
    @DisplayName("DOM-051: PROJECT_MOVE_FORBIDDEN names the issue, the issued ids of a specification and a task, and the specification with children")
    void projectMoveForbiddenSaysWhichRecordsCannotMove() {
        String english = errors(Locale.ROOT).getString("error.PROJECT_MOVE_FORBIDDEN");
        String korean = errors(Locale.of("ko")).getString("error.PROJECT_MOVE_FORBIDDEN");

        assertThat(english).contains("an issue never moves", "<PROJECT_CODE>-S-NNNN", "<PROJECT_CODE>-T-NNNN",
                "specification or task", "child specifications");
        assertThat(korean).contains("이슈는 옮길 수 없고", "<PROJECT_CODE>-S-NNNN", "<PROJECT_CODE>-T-NNNN", "명세·작업",
                "자식 명세");
    }

    @Test
    @DisplayName("DOM-051: VERIFY_NEEDS_REVIEWER_LOGIN and the reason of a verification name ledger_review and ledger_review_correct, not a channel")
    void verificationTextsNameTheReviewTools() {
        for (Locale locale : List.of(Locale.ROOT, Locale.of("ko"))) {
            String error = errors(locale).getString("error.VERIFY_NEEDS_REVIEWER_LOGIN");
            String reason = reasons(locale).getString("reason.VERIFICATION_NEEDS_REVIEWER_CHANNEL");

            assertThat(error).as(locale.toString()).contains("ledger_review", "ledger_review_correct", "verify",
                    "ledger_transition", "ledger_correct", "ledger_batch");
            assertThat(reason).as(locale.toString()).contains("ledger_review", "ledger_review_correct");
            assertThat(error + reason).as(locale.toString()).doesNotContain("channel").doesNotContain("채널");
            assertThat(TOOL.matcher(error + " " + reason).results().map(match -> match.group()).distinct().toList())
                    .as(locale.toString()).isNotEmpty().contains("ledger_review", "ledger_review_correct")
                    .isSubsetOf(ToolContract.WRITE);
        }
    }
}
