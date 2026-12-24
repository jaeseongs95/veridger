// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.principlefixture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ARC-PRN-07: classes that break the architecture rules of the development principles on purpose. Each nested class does one thing
 * that a rule must refuse, so a test can show for every sample that its rule finds it. Nothing in the product uses this package, and
 * the rules of the modules look at production classes only.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Planted {

    /**
     * A class with a {@code @Bean} method of a type of ours. It is not annotated {@code @Configuration}, so that the component
     * scan of the other tests of this module never makes a bean of it.
     */
    public static class Wiring {

        @Bean
        TakenApart takenApart() {
            return new TakenApart();
        }
    }

    /** An Optional that is stored. */
    public static class Stored implements Supplier<String> {

        private final Optional<String> maybe = Optional.of("x");

        @Override
        public String get() {
            return maybe.orElse("");
        }
    }

    /** An Optional that is passed. */
    public static class Passed implements Consumer<Optional<String>> {
        @Override
        public void accept(Optional<String> given) {
            throw new UnsupportedOperationException(String.valueOf(given));
        }
    }

    /** An Optional that is taken apart with get(). */
    public static class TakenApart implements Supplier<String> {
        @Override
        public String get() {
            return Optional.of("x").get();
        }
    }

    /** A transaction that writes a file itself. */
    public static class DirectWrite implements ThrowingConsumer<Path> {
        @Override
        @Transactional
        public void accept(Path file) throws IOException {
            Files.writeString(file, "x");
        }
    }

    /** A transaction that writes a file through a method of ours. */
    public static class IndirectWrite implements ThrowingConsumer<Path> {
        @Override
        @Transactional
        public void accept(Path file) throws IOException {
            deleteIt(file);
        }

        private static void deleteIt(Path file) throws IOException {
            Files.delete(file);
        }
    }

    /**
     * A transaction that registers a write for later in a lambda. ArchUnit attributes the calls of a lambda body to the method
     * that holds it, so the rule finds this one too: a write that is meant to run after the commit says so on the allow list.
     */
    public static class WriteInALambda implements Function<Path, Runnable> {
        @Override
        @Transactional
        public Runnable apply(Path file) {
            return () -> {
                try {
                    Files.writeString(file, "x");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            };
        }
    }

    /**
     * A transaction that is opened by hand with a {@code TransactionTemplate}, and writes a file in its lambda: the method has
     * no {@code @Transactional}, so only the template call tells that its lambda is a transaction (TXF-006).
     */
    public static class WriteInATemplate implements BiConsumer<TransactionTemplate, Path> {
        @Override
        public void accept(TransactionTemplate template, Path file) {
            template.executeWithoutResult(_ -> {
                try {
                    Files.writeString(file, "x");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

    /** A savepoint that is made by hand with the handle of the current transaction (TXF-001). */
    public static class SavepointByHand implements Supplier<Object> {
        @Override
        public Object get() {
            return TransactionAspectSupport.currentTransactionStatus().createSavepoint();
        }
    }

    /** A write that runs in a savepoint (TXP-001). */
    public static class Nested implements Runnable {
        @Override
        @Transactional(propagation = Propagation.NESTED)
        public void run() {
            throw new UnsupportedOperationException("planted");
        }
    }

    /** A write that runs in a transaction of its own (TXP-001). */
    public static class RequiresNew implements Runnable {
        @Override
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void run() {
            throw new UnsupportedOperationException("planted");
        }
    }

    /** A method that demands a transaction of its caller (TXP-001). */
    public static class Mandatory implements Runnable {
        @Override
        @Transactional(propagation = Propagation.MANDATORY)
        public void run() {
            throw new UnsupportedOperationException("planted");
        }
    }

    /** A bean that exists to give another service a transaction, named for that role (TXP-003). */
    @Transactional
    public static class PlantedWriter {
    }

    /** The same under the second name of that role. */
    @Transactional
    public static class PlantedRecorder {
    }

    /** The same under the third name of that role. */
    @Transactional
    public static class PlantedEntry {
    }

    /** The same under the fourth name of that role. */
    @Transactional
    public static class PlantedCoordinator {
    }
}
