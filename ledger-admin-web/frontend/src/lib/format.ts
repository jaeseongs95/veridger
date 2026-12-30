// SPDX-License-Identifier: AGPL-3.0-or-later
import { locale, t } from "./i18n";

export const timeZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone;

/** The exact time, for a tooltip and for the page of one record. */
export function fullTime(instant: string): string {
  return new Intl.DateTimeFormat(locale(), { dateStyle: "medium", timeStyle: "short" }).format(new Date(instant));
}

/** A short time for a list: the time of day today, the day this year, else the date. */
export function shortTime(instant: string, now = new Date()): string {
  const date = new Date(instant);
  if (date.toDateString() === now.toDateString()) {
    // a time alone reads as a date that is missing: today says so
    return t("ui.today", new Intl.DateTimeFormat(locale(), { timeStyle: "short" }).format(date));
  }
  const year = date.getFullYear() === now.getFullYear() ? undefined : ("numeric" as const);
  return new Intl.DateTimeFormat(locale(), { year, month: "short", day: "numeric" }).format(date);
}

export const count = (value: number) => value.toLocaleString(locale());

export function bytes(size: number): string {
  if (size < 1024) return t("ui.bytes", size);
  const units = ["KB", "MB", "GB"];
  let value = size;
  let unit = -1;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return `${value.toLocaleString(locale(), { maximumFractionDigits: 1 })} ${units[unit]}`;
}

/** The first line with words of a Markdown text, without its signs: the name of a record that has no title of its own. */
export const firstLine = (text: string): string =>
  text
    .split("\n")
    .map((line) => line.replace(/^[#>\-\s]+/, "").replaceAll(/[*`]/g, "").trim())
    .find(Boolean) ?? "";
