// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import java.io.Serial;
import java.util.Collection;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.veridger.admin.console.ApiController;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Authenticated owner principal restored transparently from a verified persistent session token before expiry.
 */
public final class RestoredOwnerAuthentication implements Authentication {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final List<GrantedAuthority> AUTHORITIES = List
            .of(new SimpleGrantedAuthority(AdminTokenProvider.OWNER_AUTHORITY));

    private final String ownerIdentityValue;
    private final String principalName;
    private final ApiController.SignIn signIn;

    public RestoredOwnerAuthentication(OwnerIdentity ownerIdentity, @Nullable String principalName,
            @Nullable AdminSignInMethod signInMethod) {
        this.ownerIdentityValue = ownerIdentity.value();
        this.principalName = principalName == null || principalName.isBlank() ? "owner" : principalName;
        this.signIn = toSignIn(signInMethod);
    }

    public OwnerIdentity ownerIdentity() {
        return OwnerIdentity.of(ownerIdentityValue);
    }

    public ApiController.SignIn signIn() {
        return signIn;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return AUTHORITIES;
    }

    @Override
    public @Nullable Object getCredentials() {
        return null;
    }

    @Override
    public @Nullable Object getDetails() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return principalName;
    }

    @Override
    public boolean isAuthenticated() {
        return true;
    }

    @Override
    public void setAuthenticated(boolean isAuthenticated) {
        if (isAuthenticated) {
            throw new IllegalArgumentException("RestoredOwnerAuthentication is always immutable");
        }
    }

    @Override
    public String getName() {
        return principalName;
    }

    private static ApiController.SignIn toSignIn(@Nullable AdminSignInMethod method) {
        if (method == null) {
            return ApiController.SignIn.PASSKEY;
        }
        return switch (method) {
            case OIDC -> ApiController.SignIn.OIDC;
            case TOKEN -> ApiController.SignIn.TOKEN;
            case PASSKEY -> ApiController.SignIn.PASSKEY;
        };
    }
}
