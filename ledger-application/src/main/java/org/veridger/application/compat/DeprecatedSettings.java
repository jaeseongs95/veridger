// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.compat;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecations;

/**
 * The log of the deprecated settings (docs/compatibility.md): when a service starts, each deprecated setting
 * ({@link Deprecations}) that its configuration sets is logged at WARN once, with the release that deprecated it, the major
 * version that removes it and the setting that replaces it. The setting keeps working until then; the log is how an operator
 * learns about it before the upgrade that removes it.
 */
@Component
public class DeprecatedSettings {

    private static final Logger LOG = LoggerFactory.getLogger(DeprecatedSettings.class);

    private final List<String> warnings;

    @Autowired
    public DeprecatedSettings(Environment environment) {
        this(environment, Deprecations.PRODUCT);
    }

    /** The same with another list of deprecations than the one of this release (the tests of the log). */
    public DeprecatedSettings(Environment environment, Deprecations deprecations) {
        this.warnings = deprecations.of(Deprecation.Kind.SETTING).stream()
                .filter(deprecated -> environment.containsProperty(deprecated.name()))
                .map(deprecated -> "the setting " + deprecated.name() + " is deprecated since " + deprecated.since()
                        + " and will be removed in " + deprecated.removedIn() + ".0.0; use " + deprecated.replacement()
                        + " instead")
                .toList();
        warnings.forEach(LOG::warn);
    }

    /** What was logged: one sentence for each deprecated setting that is set. */
    public List<String> warnings() {
        return warnings;
    }
}
