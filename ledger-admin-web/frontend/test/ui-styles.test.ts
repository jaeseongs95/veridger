// SPDX-License-Identifier: AGPL-3.0-or-later
// Things of the style sheet that a person relies on: the bar of a gate is seen, every border has the color of a line, and
// motion can be turned off.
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

test(
  "a border that only the style draws has the color of a line, not that of the text",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1731", () => {
    const sheet = readFileSync("src/styles.css", "utf8");
    const rule = /([^{}]*)\{\s*border-color:\s*var\(--line\);\s*\}/.exec(sheet)![1]!;
    const selectors = rule.slice(rule.lastIndexOf("*/") + 2).split(",").map((one) => one.trim());
    expect(selectors).toEqual(expect.arrayContaining(["*", "::before", "::after"]));
  }),
);

test(
  "what one family of devices needs stands in the sheet of that family, which the shared sheet imports",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-NEWX22", () => {
    const shared = readFileSync("src/styles.css", "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
    for (const device of ["desktop", "tablet", "phone"]) {
      expect(shared, device).toContain(`@import "./devices/${device}/styles.css";`);
      expect(readFileSync(`src/devices/${device}/styles.css`, "utf8"), device).toContain(`[data-device="${device}"]`);
    }
    // only the variant for touch pages names a device in the shared sheet
    expect(shared.split("\n").filter((line) => line.includes("data-device") && !line.startsWith("@custom-variant"))).toEqual([]);
  }),
);
