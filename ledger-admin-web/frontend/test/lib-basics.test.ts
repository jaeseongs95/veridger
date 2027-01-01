// SPDX-License-Identifier: AGPL-3.0-or-later
// The small rules that every page takes from the library code.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test, vi } from "vitest";
import { deviceOf } from "@/lib/device";
import { bytes, count, fullTime, shortTime, timeZone } from "@/lib/format";
import { hasText, loadMessages, locale, t } from "@/lib/i18n";
import { label, localName, namesOf, stateLabel } from "@/lib/labels";
import { dateFormat, numberFormat } from "@/lib/intl";
import { href, isHttp, recordHref } from "@/lib/links";
import { formEncoded } from "@/lib/requests";
import { setTheme } from "@/lib/theme";
import type { AppInfo } from "@/lib/types";
import { resolvePage } from "@/pages/resolve";
import { parseProperties } from "../vite-messages";
import app from "./app.json";

veridgerKind("UNIT");

afterEach(async () => {
  await loadMessages("en");
  vi.restoreAllMocks();
  localStorage.clear();
  document.documentElement.removeAttribute("data-theme");
});

test("an iPad that calls itself a Mac gets the tablet pages unless the person chose a device", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8491", () => {
  const ipad = { userAgent: "Mozilla/5.0 (Macintosh)", maxTouchPoints: 5 };

  expect(deviceOf({ device: "desktop", deviceChosen: false }, ipad)).toBe("tablet");
  expect(deviceOf({ device: "desktop", deviceChosen: true }, ipad)).toBe("desktop");
  expect(deviceOf({ device: "desktop", deviceChosen: false }, { ...ipad, maxTouchPoints: 0 })).toBe("desktop");
  expect(deviceOf({ device: "phone", deviceChosen: false }, ipad)).toBe("phone");
}));

test("a size is told in the largest unit that keeps it readable", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8492", async () => {
  await loadMessages("en");

  expect(bytes(0)).toBe(t("ui.bytes", 0));
  expect(bytes(1536)).toBe("1.5 KB");
  expect(bytes(5 * 1024 * 1024)).toBe("5 MB");
  expect(bytes(3 * 1024 ** 3)).toBe("3 GB");
  expect(bytes(2048 * 1024 ** 3)).toBe("2,048 GB");
  expect(count(12345)).toBe("12,345");
}));

test("a short time names the hour today, the day this year and the year before that", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8493", async () => {
  await loadMessages("en");
  const now = new Date(2026, 5, 15, 18, 0);
  const at = (date: Date) => shortTime(date.toISOString(), now);

  expect(at(new Date(2026, 5, 15, 9, 5))).toMatch(/9:05/);
  expect(at(new Date(2026, 0, 2, 9, 5))).toBe("Jan 2");
  expect(at(new Date(2024, 0, 2, 9, 5))).toBe("Jan 2, 2024");
  expect(fullTime(new Date(2026, 0, 2, 9, 5).toISOString())).toContain("2026");
  expect(timeZone()).not.toBe("");
}));

test("a text takes its arguments by the rules of the server: doubled quotes, grouped numbers and plain numbers", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8494", async () => {
  await loadMessages("ko");
  expect(locale()).toBe("ko");
  await loadMessages("fr");
  expect(locale()).toBe("en");

  expect(t("no.such.key")).toBe("no.such.key");
  expect(t("it''s {0} of {1,number,#} '{x}'", 1234, 1234)).toBe("it's 1,234 of 1234 {x}");
  expect(t("[{0}{1}{2}]", null, undefined, "a")).toBe("[a]");
  expect(hasText("common.save")).toBe(true);
  expect(hasText("no.such.key")).toBe(false);
}));

test("a value of a closed set has its name, and one without a name is shown as it is", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8495", async () => {
  await loadMessages("en");

  expect(label("issueStatus", "OPEN")).toBe(t("issue.status.OPEN"));
  expect(label("issueStatus", "NOT_A_STATE")).toBe("NOT_A_STATE");
  expect(label("issueStatus", null)).toBe("");
  expect(stateLabel("issue", "OPEN")).toBe(t("issue.status.OPEN"));
  expect(stateLabel("unknown", "X")).toBe("X");
  expect(stateLabel("unknown", null)).toBe("");
  expect(localName("이름", "Name")).toBe("Name");
  expect(localName(null, null, "fallback")).toBe("fallback");
}));

test("a session is named as it was at the time of the record, and the owner by the word for the owner", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8496", async () => {
  await loadMessages("en");
  const names = namesOf({
    ...(app as unknown as AppInfo),
    codes: [{ group: "G", code: "C", nameKo: "코드", nameEn: "Code" }],
    projects: { P: "Project" },
    sessions: [
      { author: "a", alias: "early", number: 1, openedAt: "2026-01-01T00:00:00Z", historyAfterId: 0 },
      { author: "a", alias: "late", number: 2, openedAt: "2026-03-01T00:00:00Z", historyAfterId: 100 },
    ],
  });

  expect(names.session("a", "2026-02-01T00:00:00Z")).toBe("early");
  expect(names.session("a")).toBe("late");
  expect(names.session("a", 50)).toBe("early");
  expect(names.session("a", 150)).toBe("late");
  expect(names.session("unknown")).toBe("unknown");
  expect(names.session("passkey:owner")).toBe(t("ui.owner"));
  expect(names.session(null)).toBe("");
  expect(names.code("G", "C")).toBe("Code");
  expect(names.code("G", "other")).toBe("other");
  expect(names.code("G", null)).toBe("");
  expect(names.project("P")).toBe("Project");
  expect(names.project("Q")).toBe("Q");
  expect(names.project(null)).toBe("");
}));

test("an address leaves out empty parameters, a record has its page and only web addresses become links", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8497", () => {
  expect(href("/a", { b: "", c: null, d: false, e: undefined })).toBe("/a");
  expect(href("/a", { b: 0, c: "x y" })).toBe("/a?b=0&c=x+y");
  expect(recordHref("Issue", "a/b")).toBe("/issues/a%2Fb");
  expect(recordHref("spec", "S")).toBe("/specs/detail?id=S");
  expect(recordHref("task", "T")).toBe("/tasks/detail?id=T");
  expect(recordHref("adr", "D")).toBe("/adrs/D");
  expect(recordHref("verification", "V")).toBe("/verifications/V");
  expect(recordHref("test_case", "C")).toBe("/tests/C");
  expect(recordHref("test_run", "R")).toBe("/tests/runs/R");
  expect(recordHref("milestone", "M")).toBeNull();
  expect(isHttp("https://example.org/a")).toBe(true);
  expect(isHttp("javascript:alert(1)")).toBe(false);
  expect(isHttp("https://example.org/a b")).toBe(false);
  expect(isHttp(null)).toBe(false);
}));

test("a form is encoded as the server reads it, a list as repeated fields and nothing as an empty text", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8498", () => {
  expect(formEncoded({ a: ["1", "2"], b: null, c: undefined, d: true })).toBe("a=1&a=2&b=&c=&d=true");
}));

test("a chosen theme is kept, and the system choice is forgotten again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8499", () => {
  setTheme("dark");
  expect(localStorage.getItem("veridger.theme")).toBe("dark");
  expect(document.documentElement.dataset.theme).toBe("dark");

  setTheme("system");
  expect(localStorage.getItem("veridger.theme")).toBeNull();
  expect(document.documentElement.dataset.theme).toBe("light");
}));

test("the theme is set before the first paint from what was chosen, also when the storage is blocked", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8500", async () => {
  // a module runs once, so every run asks for it under another address
  let runs = 0;
  const run = () => import(/* @vite-ignore */ `../public/theme-init.js?run=${++runs}`);

  localStorage.setItem("veridger.theme", "dark");
  await run();
  expect(document.documentElement.dataset.theme).toBe("dark");

  vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
    throw new DOMException("blocked", "SecurityError");
  });
  await run();
  expect(document.documentElement.dataset.theme).toBe("light");
}));

test("a page of a device is taken before the shared one, and a page that does not exist is an error", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8501", async () => {
  const page = () => Object.assign(() => null, {});
  const shared = page();
  const phone = page();
  const pages = { "./shared/a.tsx": () => Promise.resolve({ default: shared }), "./phone/a.tsx": () => Promise.resolve({ default: phone }) };

  expect(await resolvePage("a", "phone", pages)).toBe(phone);
  expect(await resolvePage("a", "desktop", pages)).toBe(shared);
  expect(shared).toHaveProperty("layout");
  await expect(resolvePage("b", "desktop", pages)).rejects.toThrow('there is no page "b" for the device "desktop"');
}));

test("a message bundle is read with its comments, continued lines and escapes", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8502", () => {
  const text = "# c\n! c\n\nplain=one\nspaced : two\r\njoined=a\\\n   b\nescaped\\ key=x\\ny\\u0041\\t";

  expect(parseProperties(text)).toEqual({ plain: "one", spaced: "two", joined: "ab", "escaped key": "x\nyA\t" });
}));

test("a formatter of dates or numbers is made once for a language and its options", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8940", () => {
  const day = dateFormat("en", { month: "short", day: "numeric" });
  expect(dateFormat("en", { month: "short", day: "numeric" })).toBe(day);
  expect(dateFormat("ko", { month: "short", day: "numeric" })).not.toBe(day);
  expect(dateFormat("en", { timeStyle: "short" })).not.toBe(day);

  const whole = numberFormat("en");
  expect(numberFormat("en")).toBe(whole);
  expect(numberFormat("en", { maximumFractionDigits: 1 })).not.toBe(whole);
  expect(whole.format(1234.5678)).toBe((1234.5678).toLocaleString("en"));
}));
