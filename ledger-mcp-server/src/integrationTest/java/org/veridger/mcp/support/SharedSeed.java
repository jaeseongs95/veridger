// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

/**
 * The {@link Seed} that the read-only tests of one application context share: it is created once, by the first test that asks for
 * it, and no test changes it. A test takes it as a parameter ({@link McpExtension}), and fails when the project of the seed has
 * another number of history rows after it than before ({@link SharedSeeds}). It gives no {@link Scenario}, so a test has nothing
 * to set the project up with; a test that writes creates a {@link Seed} in a project of its own.
 *
 * @param data      the seeded records
 * @param writeOnly an author with write scopes on the project of the seed, but not {@code read}
 */
public record SharedSeed(Seed data, String writeOnly) {
}
