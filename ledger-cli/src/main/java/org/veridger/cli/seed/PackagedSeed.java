// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.seed;

import java.util.List;
import java.util.Map;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.seed.SeedBundle;
import org.veridger.seed.SeedCode;
import org.veridger.seed.SeedUnavailableException;
import org.springframework.stereotype.Component;

/**
 * The seed that is packed with this program (the text files of {@code src/seed}, class path resources) as the commands see it:
 * the initial common codes and the defaults of an installation. It is read when a command first asks (a command that does not
 * need it never reads it), and a seed that cannot be read or holds a bad line is the refusal SEED_UNAVAILABLE. It is moved into
 * the ledger database by {@code setup} and read for its defaults by the deployment commands.
 */
@Component
public class PackagedSeed {

    private final SeedBundle bundle;

    public PackagedSeed() {
        this(SeedBundle.packaged());
    }

    /** A seed that comes from elsewhere (a test). */
    public PackagedSeed(SeedBundle bundle) {
        this.bundle = bundle;
    }

    /** The codes of the seed, in their sort order. */
    public List<SeedCode> codes() {
        try {
            return bundle.codes();
        } catch (SeedUnavailableException unavailable) {
            throw refused(unavailable);
        }
    }

    /** The digest of the codes of the seed. */
    public String digest() {
        try {
            return bundle.digest();
        } catch (SeedUnavailableException unavailable) {
            throw refused(unavailable);
        }
    }

    /** The defaults of the installation by name. */
    public Map<String, String> installDefaults() {
        try {
            return bundle.installDefaults();
        } catch (SeedUnavailableException unavailable) {
            throw refused(unavailable);
        }
    }

    private static FailureException refused(SeedUnavailableException unavailable) {
        return new FailureException(ErrorCode.SEED_UNAVAILABLE, unavailable, unavailable.getMessage());
    }
}
