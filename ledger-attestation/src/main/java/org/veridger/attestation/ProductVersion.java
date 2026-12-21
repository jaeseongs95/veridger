// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A release version of Veridger, {@code MAJOR.MINOR.PATCH} (Semantic Versioning 2.0.0, without pre-release or build parts),
 * and the one rule of compatibility between two programs of the product: they work together when their major versions are
 * the same, whatever their minor and patch versions are (see {@code docs/compatibility.md}).
 *
 * <p>The version of the running program is the version of its build, which the build writes into the resource
 * {@code product-version.properties} of this package; the hook, {@code ledger-cli} and the server all depend on this module,
 * so they read their version in the same way and cannot disagree about what it is.
 */
public record ProductVersion(int major, int minor, int patch) {

    /** The longest text that is read as a version at all (a real one is far shorter). */
    static final int MAX_LENGTH = 32;

    private static final Pattern FORM = Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");
    private static final String RESOURCE = "product-version.properties";

    public ProductVersion {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException("a version has no negative part");
        }
    }

    /**
     * Reads the canonical text {@code MAJOR.MINOR.PATCH}: decimal numbers without leading zeros, nothing before or after;
     * any other text, {@code null} included, is empty.
     */
    public static Optional<ProductVersion> parse(@Nullable String text) {
        if (text == null || text.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        Matcher matcher = FORM.matcher(text);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(new ProductVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3))));
    }

    /** Whether the text is a canonical version ({@link #parse} reads it). */
    public static boolean isVersion(@Nullable String text) {
        return parse(text).isPresent();
    }

    /**
     * The version of this build.
     *
     * @throws IllegalStateException when the build wrote no version or one that is not a version (a broken build)
     */
    public static ProductVersion current() {
        return Holder.CURRENT;
    }

    /** Whether a program of version {@code other} works with this one: the same major version. */
    public boolean compatibleWith(ProductVersion other) {
        return major == other.major;
    }

    /** {@code MAJOR.MINOR.PATCH}, the text that {@link #parse} reads back. */
    public String text() {
        return major + "." + minor + "." + patch;
    }

    @Override
    public String toString() {
        return text();
    }

    static ProductVersion read(@Nullable InputStream resource) {
        if (resource == null) {
            throw new IllegalStateException("The build wrote no " + RESOURCE);
        }
        Properties properties = new Properties();
        try (resource) {
            properties.load(resource);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        String text = properties.getProperty("version");
        return parse(text).orElseThrow(() -> new IllegalStateException("The build version is not MAJOR.MINOR.PATCH: " + text));
    }

    /** Read once, when first asked for (the class of the holder is loaded then). */
    private static final class Holder {
        static final ProductVersion CURRENT = read(ProductVersion.class.getResourceAsStream(RESOURCE));
    }
}
