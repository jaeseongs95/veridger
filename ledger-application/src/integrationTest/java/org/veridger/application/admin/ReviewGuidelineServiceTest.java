// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.ReviewGuidelineNotices;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;

/**
 * The guidelines of the owner for the reviewers: every saving is a version, a page that showed an older version overwrites nothing,
 * and guidelines without text tell nobody anything. They are one for the whole server, so no other test runs meanwhile.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@Isolated
class ReviewGuidelineServiceTest {

    private static final String TEXT = "Open every attachment before a verdict.";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10370")
    @Test
    @DisplayName("each saving of other guidelines is a new version and the same text makes none; a saving from a page that showed an "
            + "older version is refused; a reviewer is told while there is text, and nobody is told without it")
    void everySavingIsAVersion(Scenario s) {
        ReviewGuidelineService service = s.bean(ReviewGuidelineService.class);
        ReviewGuidelineNotices notices = s.bean(ReviewGuidelineNotices.class);
        AuthorId reviewer = AuthorId.of(s.actorWith("read", "verify"));
        AuthorId author = AuthorId.of(s.actorWith("read", "issue_create"));
        long start = service.newest().map(ReviewGuidelines::version).orElse(0L);

        try {
            service.save(TEXT, start, TestOwners.OWNER);
            ReviewGuidelines first = service.newest().orElseThrow();
            assertThat(first.version()).isEqualTo(start + 1);
            assertThat(first.text()).isEqualTo(TEXT);
            assertThat(first.savedBy()).isEqualTo(TestOwners.OWNER.value());
            assertThat(notices.forAuthor(reviewer)).isEqualTo(ReviewGuidelineNotices.NOTICE);
            assertThat(notices.forAuthor(author)).isNull();

            service.save(TEXT, start + 1, TestOwners.OWNER);
            assertThat(service.newest().orElseThrow().version()).as("the same text again").isEqualTo(start + 1);
            Expect.fails(() -> service.save("Something else.", start, TestOwners.OWNER), ConflictCode.VERSION_CONFLICT);
            assertThat(service.newest().orElseThrow().text()).isEqualTo(TEXT);

            service.save(" \n\t ", start + 1, TestOwners.OWNER);
            ReviewGuidelines none = service.newest().orElseThrow();
            assertThat(none.version()).isEqualTo(start + 2);
            assertThat(none.inEffect()).as("white space only is no guidelines").isFalse();
            assertThat(notices.forAuthor(reviewer)).isNull();
        } finally {
            // the guidelines are one for the whole database: none stays in effect
            service.newest().filter(ReviewGuidelines::inEffect)
                    .ifPresent(left -> service.save("", left.version(), TestOwners.OWNER));
        }
    }
}
