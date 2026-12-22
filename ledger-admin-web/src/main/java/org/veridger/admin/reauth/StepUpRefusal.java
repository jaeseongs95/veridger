// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Why the callback of an OpenID Connect step-up was refused. The name is the value of the query parameter
 * {@value #PARAMETER} the browser returns to its page with, and {@link #messageKey()} the sentence the page shows for it.
 */
public enum StepUpRefusal {

    /** The ID token does not prove an authentication made for this step-up ({@code auth_time} missing, old or repeated). */
    OIDC_AUTH_TIME_STALE("reauth.oidc.authTimeStale"),
    /** The provider signed in another identity than the one that is re-authenticating. */
    OIDC_OTHER_ACCOUNT("reauth.oidc.otherAccount");

    /** The query parameter that carries the name of the refusal. */
    public static final String PARAMETER = "reauthError";

    private final String messageKey;

    StepUpRefusal(String messageKey) {
        this.messageKey = messageKey;
    }

    /** The key of the sentence of this refusal in the message bundle. */
    public String messageKey() {
        return messageKey;
    }

    /** The message key of the refusal {@code parameter} names, or null when it names none. */
    public static @Nullable String messageKeyOf(@Nullable String parameter) {
        for (StepUpRefusal refusal : values()) {
            if (Objects.equals(refusal.name(), parameter)) {
                return refusal.messageKey;
            }
        }
        return null;
    }
}
