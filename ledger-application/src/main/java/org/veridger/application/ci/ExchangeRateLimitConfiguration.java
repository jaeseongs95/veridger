// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The one limit of issued exchanges of the application: its state lives as long as the context. */
@Configuration(proxyBeanMethods = false)
public class ExchangeRateLimitConfiguration {

    @Bean
    ExchangeRateLimiter exchangeRateLimiter(Clock clock) {
        return new ExchangeRateLimiter(clock, CiOidcExchangeService.RATE_LIMIT_PER_MINUTE,
                CiOidcExchangeService.MAX_TRACKED_POLICIES);
    }
}
