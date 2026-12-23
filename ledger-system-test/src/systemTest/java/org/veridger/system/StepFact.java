// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * What a step of a test class with ordered steps leaves for the later ones. A later step that asks for a fact nobody made fails
 * with the name of the step that makes it, instead of a null pointer.
 */
final class StepFact<T> {

    private final String step;
    private @Nullable T value;

    /** A fact that is not there yet; {@code step} names the step that makes it. */
    StepFact(String step) {
        this.step = step;
    }

    void set(T made) {
        value = made;
    }

    T get() {
        T made = value;
        if (made == null) {
            throw new AssertionError("the fact of " + step + " is missing: that case did not run or failed");
        }
        return made;
    }

    /** The fact, if it is there; from now on it is not. */
    Optional<T> take() {
        Optional<T> made = Optional.ofNullable(value);
        value = null;
        return made;
    }
}
