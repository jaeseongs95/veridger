// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

/**
 * The {@link Seed} that the tests of one application context share when they write nothing: the ones that read, and the ones whose
 * writes are all refused. It is created once, by the first test that asks for it. A test takes it as a parameter
 * ({@link McpExtension}), and fails when the server kept anything of a write after it: a history row of the project, or a receipt of
 * one of its authors ({@link SharedSeeds}). It gives no {@link Scenario}, so a test has nothing to set the project up with; a test
 * with a write that succeeds creates a {@link Seed} in a project of its own.
 *
 * <p>The authors with write scopes ({@link Seed#actors()}, {@code writeOnly}) belong to this project alone. {@link Scenario#AUTHOR},
 * whom the reads that name no author are signed for, can read it.
 *
 * @param data      the seeded records
 * @param writeOnly an author with write scopes on the project of the seed, but not {@code read}
 */
public record SharedSeed(Seed data, String writeOnly) {
}
