// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.json.LedgerJson;

/** The entries of {@code TestBeans} for the classes of this package, which only the package can name. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OAuthTestBeans {

    /** The parts of the product that a class is connected with. */
    public static final Map<Class<?>, List<Class<?>>> PARTS = Map.ofEntries(
            Map.entry(AuthorizeRequests.class, List.of(LedgerJson.class)),
            Map.entry(OAuthConsentService.class, List.of(AuthorizeRequests.class, ConsentGrants.class)),
            Map.entry(OAuthScreens.class, List.of(SigningKeysTab.class, CiCredentialsTab.class)),
            Map.entry(SigningKeysTab.class, List.of(LedgerJson.class)));
}
