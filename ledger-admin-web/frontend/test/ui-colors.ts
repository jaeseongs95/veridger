// SPDX-License-Identifier: AGPL-3.0-or-later
// The color tokens of the two themes as the style sheet declares them.
import { readFileSync } from "node:fs";

export const THEMES = ["light", "dark"] as const;

export function tokens(theme: (typeof THEMES)[number]) {
  const sheet = readFileSync("src/styles.css", "utf8");
  const block = theme === "light" ? /^:root\s*\{([^}]*)\}/m.exec(sheet) : /^:root\[data-theme="dark"\]\s*\{([^}]*)\}/m.exec(sheet);
  const found = new Map([...(block?.[1] ?? "").matchAll(/--([\w-]+):\s*(#[0-9a-fA-F]{6})\s*;/g)].map((match) => [match[1]!, match[2]!]));
  const color = (name: string): string => {
    const value = found.get(name);
    if (!value) throw new Error(`the ${theme} theme has no color ${name}`);
    return value;
  };
  return Object.assign(color, { has: (name: string) => found.has(name) });
}

function luminance(color: string): number {
  const [red, green, blue] = [1, 3, 5].map((at) => {
    const channel = parseInt(color.slice(at, at + 2), 16) / 255;
    return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * red! + 0.7152 * green! + 0.0722 * blue!;
}

export function contrast(one: string, other: string): number {
  const [light, dark] = [luminance(one), luminance(other)].sort((a, b) => b - a);
  return (light! + 0.05) / (dark! + 0.05);
}
