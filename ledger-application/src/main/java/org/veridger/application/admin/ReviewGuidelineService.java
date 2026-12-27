// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.ReviewGuidelinesRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;

/** The guidelines that the owner wants a reviewer to follow. Only the console changes them: no MCP tool does. */
@Service
@Transactional
@RequiredArgsConstructor
public class ReviewGuidelineService {

    private static final String SUBJECT = "review-guidelines";

    private final ReviewGuidelinesRepository guidelines;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    /** The newest version, also when its text is empty; none before the owner saved one. */
    @Transactional(readOnly = true)
    public Optional<ReviewGuidelines> newest() {
        return guidelines.newest();
    }

    /**
     * Saves {@code raw} as the next version; an empty text takes the guidelines out of effect. The text that is in effect already
     * makes no new version.
     *
     * @param expectedVersion the version that the owner read, 0 when there was none
     * @throws ConflictException VERSION_CONFLICT when somebody saved another version since
     */
    public void save(@Nullable String raw, long expectedVersion, OwnerIdentity actor) {
        String given = VisibleText.text("guidelines", raw, true, false, ReviewGuidelines.MAX_LENGTH);
        // a text of white space only would tell reviewers to read nothing: it is no guidelines
        String text = given != null && VisibleText.hasVisibleGlyph(given) ? given : "";
        // the number of the audit row is the first write: two savings at the same moment take turns, and the second reads the first
        audit.recordFirstIf(actor, OwnerAction.REVIEW_GUIDE_SET, SUBJECT, () -> {
            ReviewGuidelines current = guidelines.newest().orElse(null);
            long version = current == null ? 0 : current.version();
            if (version != expectedVersion) {
                throw new ConflictException(ConflictCode.VERSION_CONFLICT,
                        List.of("review_guidelines", SUBJECT, Long.toString(expectedVersion), Long.toString(version)));
            }
            if (Objects.equals(text, current == null ? "" : current.text())) {
                return false;
            }
            guidelines.insert(new ReviewGuidelines(version + 1, text, actor.value(), clock.instant()));
            return true;
        }, "version=" + (expectedVersion + 1) + " characters=" + text.length());
    }
}
