// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/**
 * One of the two ends of a relation between defects: {@link #A} is the defect named first, {@link #B} the other one. In a directed
 * relation kind the first is the subject: in {@code caused_by} it is caused by the other one. The token is the name of the argument
 * of the link tool that carries the defect.
 */
@RequiredArgsConstructor
public enum RelationEnd implements Token {
    A("a"), B("b");

    @Getter
    private final String token;
}
