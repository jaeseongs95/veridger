// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.ProjectId;

/**
 * What a write touches: the targets it needs grants for, the records it named by id in the order of the request, and the
 * failure at which the lookup ended, if any. A record that is not there is a value here and is not raised by the lookup:
 * the {@link WriteGate} first asks whether a record found before it is hidden from the caller, so that the answer for one
 * record does not depend on whether another one exists.
 *
 * @param targets what the write needs, as far as it was found out
 * @param found   the records that the request names by id and that exist
 * @param failure why the write cannot go on, or null
 */
public record Resolution(List<Target> targets, List<Found> found, @Nullable LedgerException failure) {

    /** A record that exists: its project, and the words with which a refusal names it ({@code what} and {@code id}). */
    public record Found(ProjectId project, String what, String id) {
    }

    public Resolution {
        targets = List.copyOf(targets);
        found = List.copyOf(found);
    }

    /** A write into projects that the request itself names; whether they exist is not asked here. */
    public static Resolution of(Target... targets) {
        return new Resolution(List.of(targets), List.of(), null);
    }

    /** A record found by its id, and the scopes that the write needs in its project. */
    public static Resolution found(ProjectId project, String what, String id, Scope... scopes) {
        return new Resolution(Arrays.stream(scopes).map(scope -> new Target(project, scope)).toList(),
                List.of(new Found(project, what, id)), null);
    }

    public static Resolution failed(LedgerException failure) {
        return new Resolution(List.of(), List.of(), failure);
    }

    /** This and what the request names after it; what follows a failure is left out. */
    public Resolution and(Resolution next) {
        return failure != null ? this : new Resolution(joined(targets, next.targets), joined(found, next.found), next.failure);
    }

    /** The same with every record named as {@code what} {@code id}: the caller gave that id and not those of the records. */
    public Resolution namedAs(String what, String id) {
        return new Resolution(targets, found.stream().map(record -> new Found(record.project(), what, id)).toList(), failure);
    }

    private static <T> List<T> joined(List<T> first, List<T> second) {
        return Stream.concat(first.stream(), second.stream()).toList();
    }
}
