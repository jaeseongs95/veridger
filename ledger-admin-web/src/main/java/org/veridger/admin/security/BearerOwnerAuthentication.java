// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import java.io.Serial;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * The admin token that was checked in the {@code Authorization: Bearer} header of this very request. It is a type of its own, so
 * that it is never mistaken for a session that signed in with the same token, and only {@link AdminTokenProvider} makes one. It
 * is not kept in a session.
 *
 * <p>Spring Security adds the authorities of a session to a bearer authentication of the same name when that type can be rebuilt
 * ({@code toBuilder}); this one cannot, so a request has the authorities of the token it presents and of nothing else.
 */
public final class BearerOwnerAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private BearerOwnerAuthentication(Stream<String> authorities) {
        super(authorities.map(SimpleGrantedAuthority::new).toList());
        super.setAuthenticated(true);
    }

    /** The token of a server whose owner signs in another way: it reads. */
    static BearerOwnerAuthentication reading() {
        return new BearerOwnerAuthentication(Stream.of(AdminTokenProvider.API_READ_AUTHORITY));
    }

    /** The token of a server whose owner signs in with it: it reads and writes. */
    static BearerOwnerAuthentication writing() {
        return new BearerOwnerAuthentication(
                Stream.of(AdminTokenProvider.API_READ_AUTHORITY, AdminTokenProvider.API_WRITE_AUTHORITY));
    }

    /** Whether the token writes, so it is the credential that the owner signs in with. */
    public boolean writes() {
        return getAuthorities().contains(new SimpleGrantedAuthority(AdminTokenProvider.API_WRITE_AUTHORITY));
    }

    /** The token is not kept after it was checked. */
    @Override
    public @Nullable Object getCredentials() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return "owner";
    }
}
