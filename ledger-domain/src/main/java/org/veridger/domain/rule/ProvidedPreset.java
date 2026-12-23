// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.veridger.domain.value.Token;

/**
 * The sets of permissions that the product offers to choose from. A preset only fills the choice in: what is granted and
 * stored are its scopes. Each preset lists what it includes, so a new scope is in none of them until it is put there.
 */
public enum ProvidedPreset implements Token {
    /** Reading only. */
    VIEW("view"),
    /** Doing the work and reporting it, without judging it or changing the work rules. */
    AUTHOR("author", Scope.ISSUE_CREATE, Scope.ISSUE_UPDATE, Scope.SPEC_CREATE, Scope.SPEC_UPDATE,
            Scope.TASK_CREATE, Scope.TASK_UPDATE, Scope.CRITERION_CREATE, Scope.CRITERION_UPDATE, Scope.DELIVERABLE_ADD,
            Scope.DELIVERABLE_EDIT, Scope.MILESTONE_CREATE, Scope.MILESTONE_UPDATE, Scope.ADR_CREATE, Scope.ADR_UPDATE,
            Scope.VERIFICATION_REC, Scope.TEST_SYNC, Scope.TEST_UPLOAD, Scope.TEST_SCOPE),
    /** Judging the work of other sessions, and reporting what the review finds. */
    REVIEW("review", Scope.ISSUE_CREATE, Scope.VERIFICATION_REC, Scope.VERIFY, Scope.TEST_REVIEW);

    private final String token;
    private final List<Scope> scopes;

    /** @param more what the preset includes besides reading, which every preset does */
    ProvidedPreset(String token, Scope... more) {
        this.token = token;
        this.scopes = Stream.concat(Stream.of(Scope.READ), Arrays.stream(more)).toList();
    }

    @Override
    public String token() {
        return token;
    }

    /** The scopes of the preset, in the order of {@link Scope#assignable()}. */
    public List<Scope> scopes() {
        return scopes;
    }

    /** The tokens of the scopes, separated by commas. */
    public String scopeTokensCsv() {
        return scopes.stream().map(Scope::token).collect(Collectors.joining(","));
    }

    /** The preset that has exactly {@code chosen}, or none when a scope is missing or added. */
    public static Optional<ProvidedPreset> matching(Collection<Scope> chosen) {
        for (ProvidedPreset preset : values()) {
            if (chosen.size() == preset.scopes.size() && EnumSet.copyOf(preset.scopes).containsAll(chosen)) {
                return Optional.of(preset);
            }
        }
        return Optional.empty();
    }
}
