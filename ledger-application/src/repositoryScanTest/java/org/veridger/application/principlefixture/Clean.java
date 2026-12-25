// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.principlefixture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

/** ARC-PRN-07: the clean counterparts of {@link Planted}; no rule finds anything here. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Clean {

    /** An Optional is the answer of a method. */
    public static class Answer implements Supplier<Optional<String>> {
        @Override
        public Optional<String> get() {
            return Optional.of("x");
        }
    }

    /** An Optional is mapped, never taken apart. */
    public static class Mapped implements Supplier<String> {
        @Override
        public String get() {
            return new Answer().get().map(String::strip).orElse("");
        }
    }

    /** A service whose use case is one method with the default propagation (TXP-001). */
    @Transactional
    public static class Registrations implements Supplier<String> {
        @Override
        @Transactional(readOnly = true)
        public String get() {
            return "x";
        }
    }

    /** A transaction that reads a file and writes none. */
    public static class ReadsOnly implements Function<Path, String> {
        @Override
        @Transactional
        public String apply(Path file) {
            try {
                return Files.readString(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
