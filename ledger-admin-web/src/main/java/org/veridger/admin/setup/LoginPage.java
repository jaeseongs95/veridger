// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.web.QueryFlags;
import org.veridger.domain.error.AdminCode;

/**
 * The login page: the sign-in the owner chose ({@code ledger.admin.sign-in}) and the one-time code of the owner's shell that
 * reaches the registration of a passkey. With the token it has the token form; with OpenID Connect it has one link per
 * registered provider; with a passkey it has the passkey button. In setup mode (no database, so no passkey) it only says how to
 * register the JDBC driver. What the page shows is fixed when the application starts, but for the registration: the handler
 * says at each request whether a passkey is live, and the page offers the code only while none is.
 */
@Component
public final class LoginPage {

    private static final Map<String, String> LOGIN_ERROR_KEYS = Map.of(
            "OIDC_CANCELLED", "login.error.oidcCancelled",
            "OIDC_EMAIL_UNVERIFIED", "login.error.oidcEmailUnverified",
            "OIDC_NOT_OWNER", "login.error.oidcNotOwner",
            "OIDC_SIGN_IN_EXPIRED", "login.error.oidcExpired",
            "OIDC_FAILED", "login.error.oidcFailed",
            AdminCode.UNAUTHORIZED.token(), AdminCode.UNAUTHORIZED.messageKey(),
            AdminCode.AGENT_TOKEN_FORBIDDEN.token(), AdminCode.AGENT_TOKEN_FORBIDDEN.messageKey(),
            AdminCode.TOO_MANY_AUTH_FAILURES.token(), // shown only when an interrupted wait threw it
            AdminCode.TOO_MANY_AUTH_FAILURES.messageKey(), // shown only when an interrupted wait threw it
            AdminCode.PASSKEY_CODE_INVALID.token(), AdminCode.PASSKEY_CODE_INVALID.messageKey());

    /** A configured OpenID Connect provider: the registration id (the path of its sign-in) and its display name. */
    public record Provider(String id, String name) {
    }

    private final List<Provider> providers = new ArrayList<>();
    private final boolean passkeySignIn;
    private final boolean tokenSignIn;
    private final boolean setup;

    LoginPage(ObjectProvider<ClientRegistrationRepository> clients, LedgerAdminProperties properties, AdminMode mode) {
        this.setup = mode == AdminMode.SETUP;
        boolean oidc = properties.effectiveSignIn() == SignInMethod.OIDC;
        this.passkeySignIn = !setup && properties.effectiveSignIn() == SignInMethod.PASSKEY;
        this.tokenSignIn = !setup && properties.effectiveSignIn() == SignInMethod.TOKEN;
        if (!setup && oidc && clients.getIfAvailable() instanceof Iterable<?> registrations) {
            for (Object registration : registrations) {
                if (registration instanceof ClientRegistration client) {
                    providers.add(new Provider(client.getRegistrationId(), client.getClientName()));
                }
            }
        }
    }

    public Map<String, @Nullable Object> model(boolean passkeyRegistered, @Nullable String rawError,
            HttpServletRequest request) {
        return modelWithErrorKey(passkeyRegistered, resolveErrorKey(rawError), QueryFlags.has(request, "logout"));
    }

    private Map<String, @Nullable Object> modelWithErrorKey(boolean passkeyRegistered, @Nullable String errorKey,
            boolean logout) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("providers", providers);
        model.put("passkeySignIn", passkeySignIn);
        model.put("tokenSignIn", tokenSignIn);
        model.put("enrollment", !setup && !passkeyRegistered);
        model.put("setupMode", setup);
        String effectiveError = (setup && Objects.equals(AdminCode.UNAUTHORIZED.messageKey(), errorKey))
                ? null : errorKey;
        model.put("errorKey", effectiveError);
        model.put("loggedOut", logout);
        return model;
    }

    private static @Nullable String resolveErrorKey(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String token = raw.strip();
        String mapped = LOGIN_ERROR_KEYS.get(token);
        if (mapped != null) {
            return mapped;
        }
        return "login.error.generic";
    }
}
