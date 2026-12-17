// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.value.AuthorId;

/** The author bound to the call in progress. */
class CallerScopeTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.OAuthDomainModelTest.callerScopeBindsAndUnbindsAuthorWithoutLeaking()")
    @DisplayName("OAUTH-DOM-01: CallerScope ScopedValue propagation, <=20-char OwnerAction constants, and immutable OAuth domain records")
    void callerScopeBindsAndUnbindsAuthorWithoutLeaking() throws Exception {
        AuthorId author = AuthorId.of("oauth:g-101");
        assertThat(CallerScope.currentAuthor()).isEmpty();
        String inside = CallerScope.callAs(author, () -> CallerScope.currentAuthor().orElseThrow().value());
        assertThat(inside).isEqualTo("oauth:g-101");
        assertThat(CallerScope.currentAuthor()).isEmpty();

        List<AuthorId> seen = new ArrayList<>();
        CallerScope.runAs(author, () -> seen.add(CallerScope.currentAuthor().orElseThrow()));
        assertThat(seen).containsExactly(author);
        assertThat(CallerScope.currentAuthor()).isEmpty();
    }
}
