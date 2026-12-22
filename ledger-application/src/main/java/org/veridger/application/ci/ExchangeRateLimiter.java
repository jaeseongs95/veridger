// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;

/**
 * The per-policy limit of issued exchanges. A policy uses its limit with the exchanges it issued in the last minute and with
 * those being issued now, at most one for each token: a token presented many times at once holds one place, not one per call.
 *
 * <p>Every read and change, and the instant it is made at, happens under one lock, so neither the limit of a policy nor the
 * number of tracked policies is ever exceeded. Nothing under the lock waits for the database or the network.
 */
final class ExchangeRateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);

    /** The exchanges of one policy that use its limit. */
    private static final class Usage {
        private final Deque<Instant> issued = new ArrayDeque<>();
        private final Set<String> inProgress = new HashSet<>();

        void forgetBefore(Instant cutoff) {
            while (!issued.isEmpty() && !issued.getFirst().isAfter(cutoff)) {
                issued.removeFirst();
            }
        }

        int size() {
            return issued.size() + inProgress.size();
        }
    }

    /** The place of one exchange in the limit of its policy: closing it gives the place back unless the exchange was issued. */
    final class Place implements AutoCloseable {
        private final String policyId;
        private final String jtiHash;

        private Place(String policyId, String jtiHash) {
            this.policyId = policyId;
            this.jtiHash = jtiHash;
        }

        /** The exchange was issued: it counts for the minute that starts now. */
        void issued() {
            synchronized (usages) {
                Usage usage = usages.get(policyId);
                if (usage != null && usage.inProgress.remove(jtiHash)) {
                    usage.issued.addLast(clock.instant());
                }
            }
        }

        @Override
        public void close() {
            synchronized (usages) {
                Usage usage = usages.get(policyId);
                if (usage != null) {
                    usage.inProgress.remove(jtiHash);
                    if (usage.size() == 0) {
                        usages.remove(policyId);
                    }
                }
            }
        }
    }

    private final Clock clock;
    private final int perMinute;
    private final int maxPolicies;
    private final Map<String, Usage> usages = new HashMap<>();

    ExchangeRateLimiter(Clock clock, int perMinute, int maxPolicies) {
        this.clock = clock;
        this.perMinute = perMinute;
        this.maxPolicies = maxPolicies;
    }

    /**
     * Takes a place in the limit of the policy for the exchange of one token, or refuses with {@code CI_OIDC_RATE_LIMITED};
     * empty when the same token is being exchanged under this policy right now.
     */
    Optional<Place> enter(String policyId, String jtiHash) {
        synchronized (usages) {
            Instant cutoff = clock.instant().minus(WINDOW);
            Usage usage = usages.get(policyId);
            if (usage == null) {
                if (usages.size() >= maxPolicies) {
                    forgetIdle(cutoff);
                }
                if (usages.size() >= maxPolicies) {
                    throw limited();
                }
                usage = new Usage();
                usages.put(policyId, usage);
            }
            if (usage.inProgress.contains(jtiHash)) {
                return Optional.empty();
            }
            usage.forgetBefore(cutoff);
            if (usage.size() >= perMinute) {
                throw limited();
            }
            usage.inProgress.add(jtiHash);
            return Optional.of(new Place(policyId, jtiHash));
        }
    }

    /** Drops the policies that use nothing of their limit; the policies in use keep what they used. */
    private void forgetIdle(Instant cutoff) {
        usages.values().removeIf(usage -> {
            usage.forgetBefore(cutoff);
            return usage.size() == 0;
        });
    }

    /** How many policies are tracked now. */
    int trackedPolicies() {
        synchronized (usages) {
            return usages.size();
        }
    }

    private static TrustException limited() {
        return new TrustException(TrustCode.CI_OIDC_RATE_LIMITED, List.of());
    }
}
