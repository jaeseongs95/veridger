// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.platform.commons.support.AnnotationSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The capture of a log sees the events of its classes from its level on, and it isolates the test class that asks for it. */
@VeridgerKind("UNIT")
@CapturedLog.Of(value = CapturedLogTest.class, level = Level.DEBUG)
class CapturedLogTest {

    private static final Logger LOG = LoggerFactory.getLogger(CapturedLogTest.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6915")
    @Test
    @DisplayName("the events from the level on are captured in order, and the ones below it are not")
    void capturesFromTheLevelOn(CapturedLog log) {
        LOG.trace("below the level");
        LOG.debug("first {}", 1);
        LOG.info("second");

        assertThat(log.messages()).containsExactly("first 1", "second");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6916")
    @Test
    @DisplayName("a class with the annotation holds the global lock of JUnit, so no other test of the JVM runs beside it")
    void theClassIsIsolated() {
        assertThat(AnnotationSupport.findRepeatableAnnotations(CapturedLogTest.class, ResourceLock.class))
                .extracting(ResourceLock::value).containsExactly(Resources.GLOBAL);
    }
}
