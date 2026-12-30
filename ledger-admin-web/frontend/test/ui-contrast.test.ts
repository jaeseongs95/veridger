// SPDX-License-Identifier: AGPL-3.0-or-later
// The colors of the two themes, read from the style sheet: WCAG 2.2 AA for text and for what tells a control apart.
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { contrast, THEMES, tokens } from "./ui-colors";

veridgerKind("UNIT");

const source = "src";

/** Every file below `folder` that draws something. */
const views = (folder: string): string[] =>
  readdirSync(folder, { withFileTypes: true }).flatMap((entry) => {
    const path = join(folder, entry.name);
    return entry.isDirectory() ? views(path) : path.endsWith(".tsx") ? [path] : [];
  });

const TEXT_PAIRS: [string, string[]][] = [
  ["ink", ["canvas", "surface", "sunken", "hover", "accent-soft", "good-soft", "warn-soft", "bad-soft", "info-soft"]],
  ["muted", ["canvas", "surface", "sunken", "hover"]],
  ["accent", ["canvas", "surface", "accent-soft"]],
  ["good", ["canvas", "surface", "good-soft"]],
  ["warn", ["canvas", "surface", "warn-soft"]],
  ["bad", ["canvas", "surface", "bad-soft"]],
  ["info", ["canvas", "surface", "info-soft"]],
  ["on-solid", ["solid"]],
];

test(
  "the colors of both themes give text 4.5:1 on what it stands on, and the borders of controls and the focus ring 3:1",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5986", () => {
    const low: string[] = [];
    for (const theme of THEMES) {
      const color = tokens(theme);
      const check = (front: string, back: string, least: number) => {
        const ratio = contrast(color(front), color(back));
        if (ratio < least) low.push(`${theme}: ${front} on ${back} is ${ratio.toFixed(2)}`);
      };
      for (const [front, backs] of TEXT_PAIRS) for (const back of backs) check(front, back, 4.5);
      for (const back of ["canvas", "surface"]) {
        check("control", back, 3);
        check("accent", back, 3);
      }
    }
    expect(low).toEqual([]);
  }),
);

test(
  "every list of classes that sets a text color and a background of the theme gives them 4.5:1, light and dark",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7031", () => {
    const low: string[] = [];
    let compared = 0;
    for (const file of views(source)) {
      for (const [, classes] of readFileSync(file, "utf8").matchAll(/"([^"\n]*)"/g)) {
        const words = classes!.split(/\s+/);
        for (const theme of THEMES) {
          const color = tokens(theme);
          const named = (start: string) => words.map((word) => (word.startsWith(start) ? word.slice(start.length) : "")).filter((name) => color.has(name));
          for (const back of named("bg-")) {
            for (const front of named("text-")) {
              compared += 1;
              if (contrast(color(front), color(back)) < 4.5) low.push(`${theme}: ${front} on ${back} in ${file}`);
            }
          }
        }
      }
    }
    expect(compared).toBeGreaterThan(20);
    expect(low).toEqual([]);
  }),
);

test(
  "only the theme tokens hold colors: the rest of the style sheet and the views name them",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7036", () => {
    const literal = /#[0-9a-fA-F]{3,8}\b|\b(?:rgb|rgba|hsl|hsla|oklch|oklab)\(/;
    const sheet = readFileSync(join(source, "styles.css"), "utf8")
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .split("\n")
      .filter((line) => !/^\s*--[\w-]+:\s*#[0-9a-fA-F]+;\s*$/.test(line));
    const written = sheet.filter((line) => literal.test(line) && !line.includes("--shadow"));
    for (const file of views(source)) {
      for (const line of readFileSync(file, "utf8").split("\n")) {
        if (/(?:bg|text|border|fill|stroke|ring|outline)-\[(?:#|rgb|hsl|oklch)|(?:color|background|backgroundColor):\s*["'](?:#|rgb|hsl)/.test(line)) written.push(`${file}: ${line.trim()}`);
      }
    }
    expect(written).toEqual([]);
  }),
);
