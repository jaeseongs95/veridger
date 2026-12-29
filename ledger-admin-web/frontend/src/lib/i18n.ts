// SPDX-License-Identifier: AGPL-3.0-or-later
// The texts of the pages: the message bundles of the server, bundled by vite-messages.ts.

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

/**
 * The text of a key with its arguments, by the rules of java.text.MessageFormat that the bundles use: a doubled quote is a quote,
 * {0} is a value with the digits grouped, and {0,number,#} is a value without grouping. A text without arguments is taken as it
 * stands, as the server does.
 */
export function t(key: string, ...args: unknown[]): string {
  const text = bundle[key] ?? key;
  if (args.length === 0) return text;
  return text
    .replace(/''/g, "\u0000")
    .replace(/'([^']*)'/g, "$1")
    .replace(/\{(\d+)(,number,#)?\}/g, (_, index: string, plain: string | undefined) => {
      const value = args[Number(index)];
      if (typeof value === "number") return plain ? String(value) : value.toLocaleString(language);
      return value === null || value === undefined ? "" : String(value);
    })
    .replace(/\u0000/g, "'");
}
