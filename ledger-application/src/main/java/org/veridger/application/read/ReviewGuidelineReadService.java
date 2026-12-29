// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.ReviewGuidelinesRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/** The review guidelines of the owner, for a session that may give verdicts and for no other. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ReviewGuidelineReadService {

    /**
     * One part of the guidelines as the owner wrote them; {@code part} counts from 1 to {@code parts}. Without guidelines
     * {@code parts} is 0, the text is empty, and there is no version.
     */
    public record Part(@Nullable Long version, @Nullable Instant savedAt, int part, int parts, String text) {
    }

    private final ReadGate readGate;
    private final GrantStateRepository grants;
    private final ReviewGuidelinesRepository guidelines;
    private final Clock clock;

    /**
     * The part {@code number} of the guidelines that are in effect, the first one when none is named.
     *
     * @throws TrustException SESSION_NOT_GRANTED when the session holds no live {@link Scope#READ} grant, or none of a project
     *         where it holds {@link Scope#VERIFY} as well
     */
    public Part part(@Nullable String actor, @Nullable Integer number) {
        AuthorId author = readGate.openAnyRead(actor).author();
        if (!ReviewGuidelineNotices.mayReview(grants.findLive(author, clock.instant()))) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of(author.value(), Scope.VERIFY.token(),
                    ErrorPhrase.ANY_GRANT.text()),
                    Map.of("author", List.of(author.value()), "scope", List.of(Scope.VERIFY.token()),
                    "project", List.of(ErrorPhrase.ANY_GRANT.text())));
        }
        int wanted = number == null ? 1 : number;
        ReviewGuidelines current = guidelines.newest().filter(ReviewGuidelines::inEffect).orElse(null);
        if (current == null) {
            return new Part(null, null, wanted, 0, "");
        }
        List<String> parts = current.parts();
        if (wanted < 1 || wanted > parts.size()) {
            throw ValidationException.invalid("part", ValidationReason.OUT_OF_RANGE, "1", Integer.toString(parts.size()));
        }
        return new Part(current.version(), current.savedAt(), wanted, parts.size(), parts.get(wanted - 1));
    }
}
