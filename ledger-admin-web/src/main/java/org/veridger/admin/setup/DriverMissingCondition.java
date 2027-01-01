// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import org.springframework.boot.autoconfigure.condition.NoneNestedConditions;
import org.springframework.context.annotation.Conditional;
import org.veridger.database.driver.DriverRegisteredCondition;

/** True when {@link DriverRegisteredCondition} is not: what exists only in setup mode. */
class DriverMissingCondition extends NoneNestedConditions {

    DriverMissingCondition() {
        super(ConfigurationPhase.PARSE_CONFIGURATION);
    }

    @Conditional(DriverRegisteredCondition.class)
    static class DriverRegistered {
    }
}
