// SPDX-License-Identifier: AGPL-3.0-or-later
// The texts of the pages: the message bundles of the server and the texts that only the pages use (src/messages), bundled by vite-messages.ts.
import { numberFormat } from "./intl";

let bundle: Record<string, string> = {};
let language = "en";

/** Loads the texts of a language; the page starts after it. */
export async function loadMessages(locale: string): Promise<void> {
  language = locale === "ko" ? "ko" : "en";
  bundle = (language === "ko" ? await import("virtual:messages/ko") : await import("virtual:messages/en")).default;
}

export const locale = () => language;

/** True when there is a text for the key. */
export const hasText = (key: string) => key in bundle;

/** The text of a choice: `limit#text` from the limit on, `limit<text` above it; below the first limit the first text. */
function chosen(value: number, choices: string): string {
  let text = "";
  for (const [index, choice] of choices.split("|").entries()) {
    const [, limit, sign, words] = /^([^#<]*)([#<])(.*)$/.exec(choice) ?? ["", "0", "#", choice];
    if (index === 0 || (sign === "<" ? value > Number(limit) : value >= Number(limit))) text = words ?? "";
  }
  return text;
}

/**
 * The text of a key with its arguments, by the rules of java.text.MessageFormat that the bundles use: a doubled quote is a quote,
 * {0} is a value with the digits grouped, {0,number,#} is a value without grouping, and {0,choice,0#none|1#one|1<{0} many} is the
 * text of the last limit that the value reaches. A text without arguments is taken as it
 * stands, as the server does.
 */
export function t(key: string, ...args: unknown[]): string {
  const text = bundle[key] ?? key;
  if (args.length === 0) return text;
  return text
    .replace(/''/g, "\u0000")
    .replace(/'([^']*)'/g, "$1")
    .replace(/\{(\d+),choice,((?:[^{}]|\{\d+})*)}/g, (_, index: string, choices: string) => chosen(Number(args[Number(index)]), choices))
    .replace(/\{(\d+)(,number,#)?}/g, (_, index: string, plain: string | undefined) => {
      const value = args[Number(index)];
      if (typeof value === "number") return plain ? String(value) : numberFormat(language).format(value);
      return value === null || value === undefined ? "" : String(value);
    })
    .replaceAll("\u0000", "'");
}
