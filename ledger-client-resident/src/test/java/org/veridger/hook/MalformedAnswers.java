// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import static org.assertj.core.api.Assertions.assertThat;

/** The answer a host gets to malformed input (HK-008), shared by the tests of the hook in process and of the built jar. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class MalformedAnswers {

    /** The run answered as the host expects malformed input to be answered: its exit code, standard output and standard error. */
    static void assertMalformedAnswer(HostScenario host, Run run) {
        HostScenario.Malformed expected = host.malformedInput();
        assertThat(run.exit()).as("exit code").isEqualTo(expected.exit());
        assertThat(run.document()).as("stdout").isEqualTo(expected.stdout());
        assertThat(run.err()).as("stderr").isEqualTo(expected.stderr());
    }
}
