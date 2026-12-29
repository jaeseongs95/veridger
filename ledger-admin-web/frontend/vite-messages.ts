// SPDX-License-Identifier: AGPL-3.0-or-later
import { readFileSync } from "node:fs";
import type { Plugin } from "vite";

const PREFIX = "virtual:messages/";
/** The refusals of the domain and the texts of the admin web that the server reads or names; the pages own the rest. */
const BUNDLES = ["../../ledger-domain/src/main/resources/messages/ledger-errors", "../src/main/resources/messages/admin"];

/** Reads a Java .properties file in UTF-8: comments, continued lines and the escapes that the bundles use. */
export function parseProperties(text: string): Record<string, string> {
  const messages: Record<string, string> = {};
  const lines = text.replace(/\r\n?/g, "\n").replace(/\\\n[ \t]*/g, "").split("\n");
  for (const line of lines) {
    const entry = line.trimStart();
    if (entry === "" || entry.startsWith("#") || entry.startsWith("!")) continue;
    const match = /^((?:\\.|[^\\=:\s])+)\s*[=:]?\s*(.*)$/.exec(entry);
    if (match) messages[unescape(match[1]!)] = unescape(match[2]!);
  }
  return messages;
}

function unescape(text: string): string {
  return text.replace(/\\(?:u([0-9a-fA-F]{4})|(.))/g, (_, code: string | undefined, char: string) =>
    code ? String.fromCharCode(parseInt(code, 16)) : (({ n: "\n", t: "\t", r: "\r" }) as Record<string, string>)[char] ?? char);
}

const readText = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

/** The texts that only the pages use. */
const pageTexts = (language: string) => JSON.parse(readText(`./src/messages/${language}.json`)) as Record<string, string>;

/** Every text of a language. A key has one place, and the pages have the same keys in both languages. */
function textsOf(language: "en" | "ko"): Record<string, string> {
  const suffix = language === "ko" ? "_ko" : "";
  const [english, korean] = [pageTexts("en"), pageTexts("ko")];
  const unpaired = [...Object.keys(english).filter((key) => !(key in korean)), ...Object.keys(korean).filter((key) => !(key in english))];
  if (unpaired.length > 0) throw new Error(`only one of src/messages/en.json and ko.json has: ${unpaired.join(", ")}`);

  const all: Record<string, string> = {};
  const sources = [
    ...BUNDLES.map((bundle) => parseProperties(readText(`${bundle}${suffix}.properties`))),
    language === "ko" ? korean : english,
  ];
  for (const source of sources) {
    const twice = Object.keys(source).filter((key) => Object.hasOwn(all, key));
    if (twice.length > 0) throw new Error(`a text has one place, but these keys of ${language} stand in two sources: ${twice.join(", ")}`);
    Object.assign(all, source);
  }
  return all;
}

/** `virtual:messages/en` and `virtual:messages/ko`: the message bundles of the server and the texts of the pages. */
export function messages(): Plugin {
  return {
    name: "veridger-messages",
    resolveId: (id) => (id.startsWith(PREFIX) ? `\0${id}` : undefined),
    load(id) {
      if (!id.startsWith(`\0${PREFIX}`)) return undefined;
      return `export default ${JSON.stringify(textsOf(id.endsWith("/ko") ? "ko" : "en"))};`;
    },
  };
}
