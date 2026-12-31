// SPDX-License-Identifier: AGPL-3.0-or-later
// What the build and the lint of the frontend hold.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { expect, test } from "vitest";

veridgerKind("UNIT");

const root = resolve(import.meta.dirname, "..");
const otherCase = root.toUpperCase();
// only a file system that takes a path in another case can show it
const takesAnotherCase = otherCase !== root && existsSync(otherCase);

test.runIf(takesAnotherCase)(
  "the alias of the sources has the case of the disk when the folder is typed in another one",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWY03", () => {
  // Node keeps the case that a file is asked for in, as the start of Vite from such a folder does
  const config = pathToFileURL(join(otherCase, "vite.config.ts")).href;
  const alias = execFileSync(
    process.execPath,
    ["--input-type=module", "-e", `console.log((await import("${config}")).default.resolve.alias["@"])`],
    { cwd: root, encoding: "utf8" },
  ).trim();

  // the drive letter stays as it was given, as Vite writes its root
  expect(alias.slice(1)).toBe(realpathSync.native(join(root, "src")).slice(1));
  }),
);

test(
  "the lint refuses what the browsers of the build targets do not have",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWY04", () => {
  const folder = mkdtempSync(join(tmpdir(), "veridger-lint-"));
  try {
    mkdirSync(join(folder, "src"));
    copyFileSync(join(root, ".oxlintrc.json"), join(folder, ".oxlintrc.json"));
    const uses = {
      "AbortSignal.any": "AbortSignal.any([]);",
      "URL.canParse": 'URL.canParse("/");',
      "Map.groupBy": "Map.groupBy([], String);",
      "Object.groupBy": "Object.groupBy([], String);",
      checkVisibility: "document.body.checkVisibility();",
      requestIdleCallback: "requestIdleCallback(() => {});",
    };
    for (const [name, use] of Object.entries(uses)) {
      writeFileSync(join(folder, "src", "probe.ts"), `${use}\n`);
      let told = "";
      try {
        execFileSync(process.execPath, [join(root, "node_modules/oxlint/bin/oxlint"), "-c", ".oxlintrc.json", "src"], {
          cwd: folder,
          encoding: "utf8",
          stdio: "pipe",
        });
      } catch (failure) {
        told = String((failure as { stdout: string }).stdout);
      }
      expect(told, name).toContain("no-restricted-");
    }
  } finally {
    rmSync(folder, { recursive: true, force: true });
  }
  }),
);
