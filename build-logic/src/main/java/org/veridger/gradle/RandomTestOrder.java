// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.Serializable;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.gradle.api.Action;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.TestDescriptor;
import org.gradle.api.tasks.testing.TestListener;
import org.gradle.api.tasks.testing.TestResult;

/**
 * Runs the test classes and the methods of each class of a test task in a random order, so that a test that starts from what
 * another one left fails in some run. Each run of a task takes a seed of its own and says it at the start and after a failure;
 * {@code -Pveridger.test.seed=N} runs that order again.
 */
final class RandomTestOrder {

    static final String PROPERTY = "veridger.test.seed";

    private static final String SEED = "junit.jupiter.execution.order.random.seed";

    private RandomTestOrder() {
    }

    static void apply(Project project, Test test) {
        Optional<String> given = Optional.ofNullable(project.getProviders().gradleProperty(PROPERTY).getOrNull());
        // a given seed is another run than the one before it, a chosen one is not a reason to run the same code again
        given.ifPresent(seed -> test.getInputs().property(PROPERTY, seed));
        test.systemProperty("junit.jupiter.testmethod.order.default", "org.junit.jupiter.api.MethodOrderer$Random");
        test.systemProperty("junit.jupiter.testclass.order.default", "org.junit.jupiter.api.ClassOrderer$Random");
        Seed seed = new Seed(given.map(Long::parseLong).orElse(null));
        test.doFirst(seed);
        test.addTestListener(seed);
    }

    /** The seed of one run of a test task: chosen when the task runs, so that a kept configuration does not keep it. */
    private static final class Seed implements Action<Task>, TestListener, Serializable {

        private static final long serialVersionUID = 1L;

        private final Long given;
        private long chosen;

        private Seed(Long given) {
            this.given = given;
        }

        @Override
        public void execute(Task task) {
            chosen = given != null ? given : ThreadLocalRandom.current().nextLong(Long.MAX_VALUE);
            ((Test) task).systemProperty(SEED, chosen);
            task.getLogger().lifecycle("{}: {}", task.getPath(), rerun());
        }

        private String rerun() {
            return "test order seed " + chosen + " (run this order again with -P" + PROPERTY + "=" + chosen + ")";
        }

        @Override
        public void afterSuite(TestDescriptor suite, TestResult result) {
            if (suite.getParent() == null && result.getResultType() == TestResult.ResultType.FAILURE) {
                org.gradle.api.logging.Logging.getLogger(RandomTestOrder.class).error("Tests failed with " + rerun());
            }
        }

        @Override
        public void beforeSuite(TestDescriptor suite) {
            // nothing to do before a suite
        }

        @Override
        public void beforeTest(TestDescriptor test) {
            // nothing to do before a test
        }

        @Override
        public void afterTest(TestDescriptor test, TestResult result) {
            // the failure of the whole task says the seed
        }
    }
}
