// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.OperationKey;

/**
 * The operation key of a console form, under the rule of {@link OperationKey}: the page issues a key when it renders the
 * form, the form sends it back as the hidden input {@value OperationKey#WIRE_NAME}, and a second submission of the same form
 * replays the receipt of the first. The server never makes a key up when a form sends none.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FormOperationKey {

    /**
     * The key a form sent, for the write, under the one rule of {@link OperationKey} that the write tools and the CI API
     * follow too: a missing key is refused as {@link ValidationReason#REQUIRED} on {@value OperationKey#WIRE_NAME}, a blank
     * key or one longer than {@link OperationKey#MAX_LENGTH} characters as {@link ValidationReason#MUST_BE_CHARS_RANGE}.
     */
    public static String required(@Nullable String sent) {
        return OperationKey.parse(sent).value();
    }

    /**
     * The key a form shows: the key the form sent when it is one (a refused write does not consume its key, so sending the
     * form again is still one operation), otherwise a fresh key.
     */
    public static String forForm(@Nullable String sent) {
        return OperationKey.find(sent).map(OperationKey::value).orElseGet(FormOperationKey::fresh);
    }

    /** A fresh key for a form the page renders. */
    public static String fresh() {
        return UUID.randomUUID().toString();
    }
}
