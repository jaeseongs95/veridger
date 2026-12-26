// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.veridger.application.admin.PasskeyService;
import org.veridger.database.repository.PasskeyCodeRepository;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.TestSql;

/**
 * A one-time registration code for a test that is about the enrolment session (the sign-in with the code, its narrow reach, the
 * budget of the credential checks) and not about the registration. {@code PasskeyService.issueCode} issues no code while a
 * passkey is live, and the contexts of these tests have the one passkey of {@link TestPasskeys#OWNER}. So the code is stored
 * directly, the way the service stores it (the SHA-256 of the code, the earlier open code ended, {@link PasskeyService#CODE_TTL}).
 * The tests of the registration itself run in a context without that passkey and ask the service for their code.
 */
@RequiredArgsConstructor
public final class EnrolmentCodes {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int GROUPS = 5;
    private static final int GROUP = 4;
    private static final String ISSUER = "cli:test";

    private final PasskeyCodeRepository codes;
    private final TestSql jdbc;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    /** A new code that signs in an enrolment session once (any earlier open code ends). */
    public synchronized String issue() {
        StringBuilder code = new StringBuilder();
        for (int group = 0; group < GROUPS; group++) {
            if (group > 0) {
                code.append('-');
            }
            for (int i = 0; i < GROUP; i++) {
                code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            }
        }
        Instant now = clock.instant();
        jdbc.inTransaction(() -> {
            codes.expireOpen(now);
            codes.insert(Sha256.ofText(code.toString().replace("-", "").toUpperCase(Locale.ROOT)).hex(), ISSUER, now,
                    now.plus(PasskeyService.CODE_TTL));
        });
        return code.toString();
    }
}
