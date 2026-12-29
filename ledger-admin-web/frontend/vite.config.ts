// SPDX-License-Identifier: AGPL-3.0-or-later
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";
import { messages } from "./vite-messages.ts";

export default defineConfig({
  base: "/app/",
  plugins: [react(), tailwindcss(), messages()],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  build: {
    outDir: "../build/frontend/app",
    emptyOutDir: true,
    manifest: "manifest.json",
    // the content security policy allows data: addresses for images only
    assetsInlineLimit: 0,
    target: ["chrome111", "safari16.4", "firefox128"],
    rollupOptions: { input: "src/main.tsx" },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["test/setup.ts"],
    coverage: { provider: "v8", reporter: [["lcov", { projectRoot: ".." }], "text-summary"], reportsDirectory: "../build/reports/frontend-coverage", include: ["src/**"] },
  },
});
