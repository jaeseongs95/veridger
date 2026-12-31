// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The entries of {@code TestBeans} for the classes of this package, which only the package can name. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CiTestBeans {

    /** The parts of the product that a class is connected with. */
    public static final Map<Class<?>, List<Class<?>>> PARTS = Map.ofEntries(
            Map.entry(CiOidcExchangeService.class, List.of(CiOidcExchangeSteps.class, ExchangeRateLimitConfiguration.class)));
}
