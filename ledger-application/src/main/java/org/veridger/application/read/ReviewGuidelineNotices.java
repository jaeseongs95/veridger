// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Clock;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.ReviewGuidelinesRepository;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;

/**
 * Tells a session that may give verdicts that the owner has guidelines for that. Nothing is remembered about who was told: the reads
 * that come before a verdict tell it each time, so it is there again after the conversation of the session was shortened.
 */
@Component
@RequiredArgsConstructor
public class ReviewGuidelineNotices {

    /** The two sentences that a reviewer is shown; what the guidelines say is not among them. */
    public static final String NOTICE = "The owner of this server has guidelines for reviews. Before you give a verdict, read all of "
            + "them with ledger_review_guidelines, every part in full and not as a summary.";

    private final GrantStateRepository grants;
    private final ReviewGuidelinesRepository guidelines;
    private final Clock clock;

    /** What {@code author} is told: the notice for a reviewer when there are guidelines, and nothing for anybody else. */
    public @Nullable String forAuthor(AuthorId author) {
        return forGrants(grants.findLive(author, clock.instant()));
    }

    /** As {@link #forAuthor(AuthorId)}, for an author whose live grants were read already. */
    public @Nullable String forGrants(Collection<SessionGrant> live) {
        return mayReview(live) && guidelines.inEffect() ? NOTICE : null;
    }

    /** Whether the live grants let their session read and give verdicts in one project, whichever it is. */
    public static boolean mayReview(Collection<SessionGrant> live) {
        Set<ProjectId> reading = live.stream().filter(grant -> grant.scope() == Scope.READ).map(SessionGrant::projectId)
                .collect(Collectors.toSet());
        return live.stream().anyMatch(grant -> grant.scope() == Scope.VERIFY && reading.contains(grant.projectId()));
    }
}
