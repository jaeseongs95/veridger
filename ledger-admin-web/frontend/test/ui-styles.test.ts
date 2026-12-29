// SPDX-License-Identifier: AGPL-3.0-or-later
// Two things of the style sheet that a person relies on: the bar of a gate is seen, and motion can be turned off.
import { readFileSync } from "node:fs";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { contrast, THEMES, tokens } from "./ui-colors";

veridgerKind("CLI");

test(
  "the filled part of a progress bar has 3:1 on its empty part and on the card, light and dark",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1662", () => {
    for (const theme of THEMES) {
      const color = tokens(theme);
      expect(contrast(color("good"), color("sunken")), `${theme}: on the empty part`).toBeGreaterThanOrEqual(3);
      expect(contrast(color("good"), color("surface")), `${theme}: on the card`).toBeGreaterThanOrEqual(3);
    }
  }),
);

test(
  "with reduced motion every transition and animation ends at once",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1666", () => {
    const sheet = readFileSync("src/styles.css", "utf8");
    const reduced = sheet.slice(sheet.indexOf("@media (prefers-reduced-motion: reduce)"));
    expect(sheet).toContain("@media (prefers-reduced-motion: reduce)");
    expect(reduced).toMatch(/\*[^{]*\{[^}]*transition-duration:\s*0s\s*!important/);
    expect(reduced).toMatch(/animation-duration:\s*1ms\s*!important/);
  }),
);
