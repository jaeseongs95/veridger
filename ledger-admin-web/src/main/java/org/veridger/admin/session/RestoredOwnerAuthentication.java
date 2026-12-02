// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.veridger.admin.console.ApiController;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Authenticated owner principal restored transparently from a verified persistent session token before expiry.
 */
public final class RestoredOwnerAuthentication implements Authentication {

    private static final long serialVersionUID = 1L;
    private static final List<GrantedAuthority> AUTHORITIES = List
            .of(new SimpleGrantedAuthority(AdminTokenProvider.OWNER_AUTHORITY));

    private final String ownerIdentityValue;
    private final String principalName;
    private final ApiController.SignIn signIn;

    public RestoredOwnerAuthentication(OwnerIdentity ownerIdentity, String principalName, String signInMethod) {
        this.ownerIdentityValue = ownerIdentity.value();
        this.principalName = principalName == null || principalName.isBlank() ? "owner" : principalName;
        this.signIn = parseSignIn(signInMethod);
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
    public Object getCredentials() {
        return null;
    }

    @Override
    public Object getDetails() {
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

    private static ApiController.SignIn parseSignIn(String method) {
        String normalized = method == null ? "" : method.strip().toUpperCase(Locale.ROOT);
        if ("OIDC".equals(normalized)) {
            return ApiController.SignIn.OIDC;
        }
        if ("TOKEN".equals(normalized)) {
            return ApiController.SignIn.TOKEN;
        }
        return ApiController.SignIn.PASSKEY;
    }
}
