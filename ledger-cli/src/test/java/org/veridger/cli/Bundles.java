// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.springframework.core.io.ClassPathResource;

/** The messages of the program: the bundles of both sides and the shared one, read together. */
public enum Bundles {
    ENGLISH(""),
    KOREAN("_ko");

    private final String suffix;

    Bundles(String suffix) {
        this.suffix = suffix;
    }

    public Properties load() {
        Properties messages = new Properties();
        for (String basename : LedgerCliApplication.program().basenames()) {
            try (InputStream stream = new ClassPathResource(basename + suffix + ".properties").getInputStream()) {
                messages.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(basename + " cannot be read", e);
            }
        }
        return messages;
    }
}
