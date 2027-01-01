// SPDX-License-Identifier: AGPL-3.0-or-later
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { realpathSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { configDefaults, defineConfig } from "vitest/config";
import { messages } from "./vite-messages.ts";
import { precompress } from "./vite-precompress.ts";

/**
 * A path in the case that the disk has, with the drive letter as it was given, as Vite writes its root. This file is read before
 * that happens: from a folder typed in another case, the modules under "@" were loaded a second time under another path.
 */
function onDisk(path: string): string {
  const real = realpathSync.native(path);
  return real[0]?.toLowerCase() === path[0]?.toLowerCase() ? path.slice(0, 1) + real.slice(1) : real;
}

/** The number of pages from which on a module is common. */
const SHARED_BY = 30;

export default defineConfig({
  base: "/app/",
  plugins: [react(), tailwindcss(), messages(), precompress()],
  resolve: { alias: { "@": onDisk(fileURLToPath(new URL("./src", import.meta.url))) } },
  build: {
    outDir: "../build/frontend/app",
    emptyOutDir: true,
    manifest: "manifest.json",
    // the licenses of the packages in the bundle go with it
    license: { fileName: "licenses.md" },
    // the content security policy allows data: addresses for images only
    assetsInlineLimit: 0,
    target: ["chrome111", "safari16.4", "firefox128"],
    rolldownOptions: {
      input: "src/main.tsx",
      output: {
        // what many pages use goes in two files instead of some thirty small ones: the packages, which change with a new version of
        // one only, and the parts of the console
        codeSplitting: {
          groups: [
            { name: "packages", test: /[\\/]node_modules[\\/].*\.[cm]?js$/, minShareCount: SHARED_BY, priority: 2 },
            { name: "console", test: /[\\/]src[\\/].*\.tsx?$/, minShareCount: SHARED_BY, priority: 1 },
          ],
        },
      },
    },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["test/setup.ts"],
    // a spy of one test never reaches the next one
    restoreMocks: true,
    // whole pages are drawn and used in them, while the build runs its other tests on the same processors: half are left to those
    maxWorkers: "50%",
    testTimeout: 30_000,
    // files and tests in a random order: a test that starts from what another one left fails in some run; the seed is printed, and
    // VERIDGER_TEST_SEED runs that order again
    sequence: { shuffle: true, ...(process.env.VERIDGER_TEST_SEED ? { seed: Number(process.env.VERIDGER_TEST_SEED) } : {}) },
    // it writes the results of the numbered tests where VERIDGER_RESULTS_OUT says, and nothing without it
    reporters: ["default", "@jaeseongs95/veridger-test-adapter/veridger-vitest-reporter.js"],
    // the rules of use walk every screen of a device, which takes minutes: a project for each device runs them side by side
    projects: [
      { extends: true, test: { name: "pages", exclude: [...configDefaults.exclude, "test/ux-rules.test.tsx"] } },
      ...["phone", "tablet", "desktop"].map((device) => ({
        extends: true as const,
        test: { name: device, include: ["test/ux-rules.test.tsx"], env: { UX_DEVICE: device } },
      })),
    ],
    coverage: { provider: "v8", reporter: [["lcov", { projectRoot: ".." }], "text-summary"], reportsDirectory: "../build/reports/frontend-coverage", include: ["src/**"] },
  },
});
