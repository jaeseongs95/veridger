// SPDX-License-Identifier: AGPL-3.0-or-later
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { brotliCompressSync, constants, gzipSync } from "node:zlib";
import type { Plugin } from "vite";

/** The files of text that the build names after their content; the fonts are compressed already. */
const TEXT = /^assets\/.+\.(?:js|css|svg)$/;
/** A smaller file goes as it is, as the server compresses no smaller answer either. */
const SMALLEST = 1024;

/** The compressed forms of a file, by the extension that the server looks for; the same bytes give the same forms. */
export function compressed(bytes: Uint8Array): Record<".br" | ".gz", Buffer> {
  const gz = gzipSync(bytes, { level: constants.Z_BEST_COMPRESSION });
  // the gzip header names the system it was made on: "unknown", so that every system writes the same file
  gz[9] = 255;
  const br = brotliCompressSync(bytes, {
    params: {
      [constants.BROTLI_PARAM_MODE]: constants.BROTLI_MODE_TEXT,
      [constants.BROTLI_PARAM_QUALITY]: constants.BROTLI_MAX_QUALITY,
      [constants.BROTLI_PARAM_SIZE_HINT]: bytes.length,
    },
  });
  return { ".br": br, ".gz": gz };
}

/**
 * Writes beside each script, style sheet and picture of the build its compressed forms, which the server sends as they are; a
 * form that is not smaller than the file is not written.
 */
export function precompress(): Plugin {
  return {
    name: "veridger-precompress",
    apply: "build",
    // after the files are on the disk, and not as assets of the bundle, so the manifest does not name them
    writeBundle(options, bundle) {
      for (const name of Object.keys(bundle).filter((file) => TEXT.test(file))) {
        const path = join(options.dir!, name);
        const bytes = readFileSync(path);
        if (bytes.length < SMALLEST) continue;
        for (const [extension, content] of Object.entries(compressed(bytes))) {
          if (content.length < bytes.length) writeFileSync(path + extension, content);
        }
      }
    },
  };
}
