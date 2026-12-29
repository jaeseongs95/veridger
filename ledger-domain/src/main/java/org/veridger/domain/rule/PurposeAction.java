// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.veridger.domain.value.Token;

/**
 * What a write does to a purpose of a project. An agent only proposes: a new purpose, a new text for a confirmed one, or its
 * retirement. The owner, at the admin console, confirms a proposal, refuses it, or retires a confirmed purpose.
 */
public enum PurposeAction implements Token {
    PROPOSE,
    PROPOSE_RETIRE,
    CONFIRM,
    REFUSE,
    RETIRE;

    @Override
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Whether only the owner at the admin console takes this action. */
    public boolean ownerOnly() {
        return this != PROPOSE && this != PROPOSE_RETIRE;
    }
}
