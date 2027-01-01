// SPDX-License-Identifier: AGPL-3.0-or-later
// What fetching a page ahead promises: it costs nothing where data is paid for, starts nothing, and never stands in the way.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, expect, test, vi } from "vitest";
import { AHEAD_GAP_MS, fetchAhead, startsSomething } from "@/lib/fetch-ahead";
import { t } from "@/lib/i18n";
import type { BaseProps } from "@/lib/types";
import app from "./app.json";
import { held, openPage, sample } from "./page";

veridgerKind("UNIT");

const menuLink = (name: string) => within(screen.getByRole("navigation", { name: t("nav.label") })).getByRole("link", { name });

const onNetwork = (connection: object) => Object.defineProperty(navigator, "connection", { configurable: true, value: connection });

afterEach(() => void Reflect.deleteProperty(navigator, "connection"));

/** A screen with a pointer that can rest on a link. */
function withPointer(): void {
  vi.spyOn(window, "matchMedia").mockImplementation((query) => ({ matches: query === "(hover: hover)", media: query, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList);
}

test("a link under the pointer is fetched; one that fails is silent and does not stand in the way of the click", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8891", async () => {
  withPointer();
  const tasks = await sample("tasks");
  const { user, sent, answer, answered } = await openPage("issues");
  answer(() => Promise.reject(new Error("connection lost")));

  await user.hover(menuLink(t("nav.tasks")));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.headers["Purpose"]).toBe("prefetch");
  await answered();
  expect(screen.queryByRole("alert")).toBeNull();

  answer(() => ({ page: tasks }));
  await user.click(menuLink(t("nav.tasks")));
  expect(await screen.findByRole("heading", { level: 1, name: t("nav.tasks") })).toBeTruthy();
}));

test.each([
  ["wifi", false, 1],
  ["ethernet", false, 1],
  ["cellular", false, 0],
  ["wifi", true, 0],
])("a touch on a link fetches it only on a network of one's own (%s, saving data %s)", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8892", async (type, saveData, requests) => {
  onNetwork({ type, saveData });
  const { sent } = await openPage("issues");

  fireEvent.touchStart(menuLink(t("nav.tasks")));
  await act(async () => {});

  await waitFor(() => expect(sent).toHaveLength(requests));
}));

test("an address that starts something is never fetched ahead", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8893", () => {
  for (const address of ["/reauth/oidc?returnTo=/", "/api/search", "/logout", "/attachments/1/download", "/updates", "/oauth/complete?handoff=1"]) expect(startsSomething(address)).toBe(true);
  expect(startsSomething("/tasks?project=STUDIO")).toBe(false);
}));

test("on a desktop the pages of the menu are fetched one after the other", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8894", async () => {
  const issues = await sample("issues");
  const { sent, answer } = await openPage(issues);
  const first = held();
  answer(() => first.reply);
  vi.useFakeTimers();
  const stop = fetchAhead({ ...issues.props, app, errors: {} } as unknown as BaseProps, "desktop", []);

  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 3));
  expect(sent).toHaveLength(1);

  first.release({ page: issues });
  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 2));
  expect(sent.length).toBeGreaterThan(1);
  stop();
}));
