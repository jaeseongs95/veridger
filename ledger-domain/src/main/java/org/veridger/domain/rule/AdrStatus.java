// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import org.veridger.domain.value.Token;

/**
 * The status of an architecture decision record. A record is proposed, then accepted or rejected; an accepted record is
 * later superseded by another accepted record or deprecated. Rejected, superseded and deprecated are final. Only a
 * proposed record has text that may still change: a decided record is kept as it was decided.
 */
public enum AdrStatus implements Token {
    PROPOSED,
    ACCEPTED,
    REJECTED,
    SUPERSEDED,
    DEPRECATED;

    /** The statuses a record is "in force" or about to be: the default filter of the lists. */
    public static final Set<AdrStatus> VALID = Collections.unmodifiableSet(EnumSet.of(PROPOSED, ACCEPTED));

    @Override
    public String token() {
        return name();
    }

    /** Whether the record may move from this status to {@code to}. */
    public boolean allows(AdrStatus to) {
        return switch (this) {
            case PROPOSED -> to == ACCEPTED || to == REJECTED;
            case ACCEPTED -> to == SUPERSEDED || to == DEPRECATED;
            case REJECTED, SUPERSEDED, DEPRECATED -> false;
        };
    }

    /** Whether the title and the text of a record in this status may still change. */
    public boolean editable() {
        return this == PROPOSED;
    }

    /** The statuses that can be reached from this one, in the order of the constants. */
    public Set<AdrStatus> next() {
        Set<AdrStatus> out = EnumSet.noneOf(AdrStatus.class);
        for (AdrStatus to : values()) {
            if (allows(to)) {
                out.add(to);
            }
        }
        return out;
    }
}
