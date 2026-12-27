// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.value.VisibleText;

/**
 * The one expiry and note that the console shows for all live grants of a session on a project: the earliest expiry and the
 * first note that is not blank. The edit form is filled with them, so a form that comes back with the same values asks for
 * no change of them, also when the grants differ ({@code mixedExpiry}). {@code grantIds} names the grants that were shown, in
 * order and separated by commas: a changed grant is a new row, so equal ids are the same grants with the same terms.
 */
public record ProjectGrantTerms(@Nullable Instant expiresAt, boolean mixedExpiry, @Nullable String note, String grantIds) {

    public static ProjectGrantTerms of(Collection<SessionGrant> grants) {
        List<Instant> expiries = grants.stream().map(SessionGrant::expiresAt).filter(Objects::nonNull).sorted().toList();
        List<String> notes = grants.stream().map(SessionGrant::note).filter(Objects::nonNull)
                .filter(text -> !VisibleText.token(text).isEmpty()).toList();
        boolean mixed = grants.stream().map(SessionGrant::expiresAt).distinct().count() > 1;
        return new ProjectGrantTerms(expiries.isEmpty() ? null : expiries.getFirst(), mixed,
                notes.isEmpty() ? null : notes.getFirst(),
                grants.stream().map(SessionGrant::id).sorted().map(String::valueOf).collect(Collectors.joining(",")));
    }
}
