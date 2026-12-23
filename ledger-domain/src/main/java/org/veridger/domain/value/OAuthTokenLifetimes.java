// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.time.Duration;
import java.util.List;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/** The lifetimes of the OAuth tokens that the owner sets ({@code oauth_token_policy}): both in range, the refresh token's longer. */
public record OAuthTokenLifetimes(Duration access, Duration refresh) implements SelfConsistent {

    public static final Duration MIN_ACCESS = Duration.ofSeconds(60);
    public static final Duration MAX_ACCESS = Duration.ofDays(1);
    public static final Duration MIN_REFRESH = Duration.ofMinutes(5);
    public static final Duration MAX_REFRESH = Duration.ofDays(365);

    /** The paths are the names of the fields of the form. */
    @Override
    public List<ValidationIssue> inconsistencies() {
        boolean accessOut = access.compareTo(MIN_ACCESS) < 0 || access.compareTo(MAX_ACCESS) > 0;
        boolean refreshOut = refresh.compareTo(MIN_REFRESH) < 0 || refresh.compareTo(MAX_REFRESH) > 0;
        return new Inconsistencies()
                .when(accessOut, "accessTokenTtl", ValidationReason.OUT_OF_RANGE, DurationText.format(MIN_ACCESS),
                        DurationText.format(MAX_ACCESS))
                .when(refreshOut, "refreshTokenTtl", ValidationReason.OUT_OF_RANGE, DurationText.format(MIN_REFRESH),
                        DurationText.format(MAX_REFRESH))
                .when(!accessOut && !refreshOut && refresh.compareTo(access) <= 0, "refreshTokenTtl",
                        ValidationReason.MUST_EXCEED, DurationText.format(access))
                .list();
    }
}
