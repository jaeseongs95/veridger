// SPDX-License-Identifier: AGPL-3.0-or-later
// The compressed forms that the build writes beside its files.
import { brotliDecompressSync, gunzipSync } from "node:zlib";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { compressed } from "../vite-precompress";

veridgerKind("UNIT");

test("each compressed form of a file gives back its bytes, and the same bytes give the same forms", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8920", () => {
  const bytes = Buffer.from("export const word = \"장부\";\n".repeat(200));

  const forms = compressed(bytes);

  expect(brotliDecompressSync(forms[".br"])).toEqual(bytes);
  expect(gunzipSync(forms[".gz"])).toEqual(bytes);
  expect(compressed(bytes)).toEqual(forms);
}));
