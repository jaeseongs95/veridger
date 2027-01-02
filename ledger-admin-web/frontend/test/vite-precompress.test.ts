// SPDX-License-Identifier: AGPL-3.0-or-later
// The compressed forms that the build writes beside its files.
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { brotliDecompressSync, gunzipSync } from "node:zlib";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { compressed, precompress } from "../vite-precompress";

veridgerKind("UNIT");

test("each compressed form of a file gives back its bytes, and the same bytes give the same forms", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8920", () => {
  const bytes = Buffer.from("export const word = \"장부\";\n".repeat(200));

  const forms = compressed(bytes);

  expect(brotliDecompressSync(forms[".br"])).toEqual(bytes);
  expect(gunzipSync(forms[".gz"])).toEqual(bytes);
  expect(compressed(bytes)).toEqual(forms);
}));

test("the build writes a compressed form only where it is smaller than the file", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWC08", () => {
  const folder = mkdtempSync(join(tmpdir(), "veridger-precompress-"));
  try {
    mkdirSync(join(folder, "assets"));
    writeFileSync(join(folder, "assets", "words.js"), "export const word = 1;\n".repeat(200));
    // digests of a counter: no compression makes them smaller, and every run has the same ones
    const noise = Array.from({ length: 64 }, (_, block) => createHash("sha256").update(String(block)).digest());
    writeFileSync(join(folder, "assets", "noise.js"), Buffer.concat(noise));
    const written = precompress().writeBundle as unknown as (options: { dir: string }, bundle: object) => void;

    written({ dir: folder }, { "assets/words.js": {}, "assets/noise.js": {} });

    expect(readdirSync(join(folder, "assets")).sort()).toEqual(["noise.js", "words.js", "words.js.br", "words.js.gz"]);
  } finally {
    rmSync(folder, { recursive: true, force: true });
  }
}));
