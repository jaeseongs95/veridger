// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.veridger.admin.app.LedgerAdminProperties;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Who may sign in with OpenID Connect: the owner is <em>one e-mail address</em> ({@code ledger.admin.oidc.owner-email}) that the
 * provider verified, at <em>one issuer</em> ({@code ledger.admin.oidc.issuer}). Spring Security has already validated the ID
 * token (issuer, audience, nonce, expiry, signature) and the {@code state} when this is called; this service only decides who
 * the owner is. An address is only meaningful inside the issuer that verified it (another provider can hand out the same address
 * to somebody else), so the address counts for its own issuer and no other. Anybody else, and an address the provider did not
 * verify, is refused, so no authenticated session exists. The provider is configuration
 * ({@code spring.security.oauth2.client.*}); no provider is named here. E-mail addresses are compared in lower case with
 * {@link Locale#ROOT}, so the default locale of the JVM cannot change the comparison.
 *
 * <p>The two refusals carry their own error codes ({@link #EMAIL_UNVERIFIED}, {@link #NOT_OWNER}), distinct from the
 * {@code access_denied} a provider answers when the person cancels, so the login page can say which one happened.
 */
@Component
public final class OwnerOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    /** The error code of a sign-in whose provider did not verify the e-mail address. */
    public static final String EMAIL_UNVERIFIED = "veridger_email_unverified";

    /** The error code of a sign-in of a verified address that is not the owner's at this issuer. */
    public static final String NOT_OWNER = "veridger_not_owner";

    /** The one person that may sign in: the e-mail address (lower case) and the issuer it counts for. */
    private record Owner(String issuer, String email) {
    }

    /** One element, or none when the sign-in is not OpenID Connect (it is not wired then, and nobody would be let in). */
    private final Set<Owner> owners;

    public OwnerOidcUserService(LedgerAdminProperties properties) {
        LedgerAdminProperties.Oidc oidc = properties.oidc();
        if (StringUtils.hasText(oidc.issuer()) && StringUtils.hasText(oidc.ownerEmail())) {
            this.owners = Set.of(new Owner(oidc.issuer().strip(), oidc.ownerEmail().strip().toLowerCase(Locale.ROOT)));
        } else {
            this.owners = Set.of();
        }
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        OidcIdToken token = request.getIdToken();
        String email = token.getEmail();
        if (!Boolean.TRUE.equals(token.getEmailVerified()) || !StringUtils.hasText(email)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(EMAIL_UNVERIFIED));
        }
        if (!owners.contains(new Owner(String.valueOf(token.getIssuer()), email.strip().toLowerCase(Locale.ROOT)))) {
            throw new OAuth2AuthenticationException(new OAuth2Error(NOT_OWNER));
        }
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority(AdminTokenProvider.OWNER_AUTHORITY)), token);
    }
}
