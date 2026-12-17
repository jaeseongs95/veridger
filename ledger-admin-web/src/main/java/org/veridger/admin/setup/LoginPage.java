// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.domain.error.AdminCode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

/**
 * The login page: the sign-in the owner chose ({@code ledger.admin.sign-in}) and the one-time code of the owner's shell that
 * reaches the registration of a passkey. With the token it has the token form; with OpenID Connect it has one link per
 * registered provider; with a passkey it has the passkey button. In setup mode (no database, so no passkey) it only says how to
 * register the JDBC driver. What the page shows is fixed when the application starts; it reads nothing of the ledger.
 */
public final class LoginPage {

    private static final Map<String, String> OIDC_ERROR_KEYS = Map.of(
            "OIDC_CANCELLED", "login.error.oidcCancelled",
            "OIDC_EMAIL_UNVERIFIED", "login.error.oidcEmailUnverified",
            "OIDC_NOT_OWNER", "login.error.oidcNotOwner");

    /** A configured OpenID Connect provider: the registration id (the path of its sign-in) and its display name. */
    public record Provider(String id, String name) {
    }

    private final List<Provider> providers = new ArrayList<>();
    private final boolean passkeySignIn;
    private final boolean tokenSignIn;
    private final boolean enrollment;
    private final boolean setup;

    LoginPage(ObjectProvider<ClientRegistrationRepository> clients, LedgerAdminProperties properties, AdminMode mode) {
        this.setup = mode == AdminMode.SETUP;
        boolean oidc = properties.effectiveSignIn() == SignInMethod.OIDC;
        this.passkeySignIn = !setup && properties.effectiveSignIn() == SignInMethod.PASSKEY;
        this.tokenSignIn = !setup && properties.effectiveSignIn() == SignInMethod.TOKEN;
        this.enrollment = !setup;
        if (!setup && oidc && clients.getIfAvailable() instanceof Iterable<?> registrations) {
            for (Object registration : registrations) {
                if (registration instanceof ClientRegistration client) {
                    providers.add(new Provider(client.getRegistrationId(), client.getClientName()));
                }
            }
        }
    }

    Map<String, Object> model(AdminCode error, String logout) {
        return modelWithErrorKey(error == null ? null : error.messageKey(), logout);
    }

    Map<String, Object> model(String rawError, HttpServletRequest request) {
        return modelWithErrorKey(resolveErrorKey(rawError), hasQueryFlag(request, "logout") ? "1" : null);
    }

    Map<String, Object> modelWithErrorKey(String errorKey, String logout) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("providers", providers);
        model.put("passkeySignIn", passkeySignIn);
        model.put("tokenSignIn", tokenSignIn);
        model.put("enrollment", enrollment);
        model.put("setupMode", setup);
        String effectiveError = (setup && Objects.equals(AdminCode.UNAUTHORIZED.messageKey(), errorKey))
                ? null : errorKey;
        model.put("errorKey", effectiveError);
        model.put("loggedOut", logout != null);
        return model;
    }

    private static String resolveErrorKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String token = raw.strip();
        String mapped = OIDC_ERROR_KEYS.get(token);
        if (mapped != null) {
            return mapped;
        }
        try {
            return AdminCode.valueOf(token).messageKey();
        } catch (IllegalArgumentException ignored) {
            return "login.error.generic";
        }
    }

    static boolean hasQueryFlag(HttpServletRequest request, String name) {
        if (request.getParameterMap().containsKey(name)) {
            return true;
        }
        String qs = request.getQueryString();
        if (qs == null || qs.isEmpty()) {
            return false;
        }
        for (String part : qs.split("&")) {
            int eq = part.indexOf('=');
            if (Objects.equals(name, eq >= 0 ? part.substring(0, eq) : part)) {
                return true;
            }
        }
        return false;
    }
}
