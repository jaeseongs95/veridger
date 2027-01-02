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

/** What a test started, ended also when it failed (test/setup.ts gives the browser its connection back). */
const started: (() => void)[] = [];
afterEach(() => started.splice(0).forEach((end) => end()));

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
  started.push(fetchAhead({ ...issues.props, app, errors: {} } as unknown as BaseProps, "desktop", []));

  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 3));
  expect(sent).toHaveLength(1);

  first.release({ page: issues });
  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 2));
  expect(sent.length).toBeGreaterThan(1);
}));

const startAhead = (props: object) => started.push(fetchAhead({ ...props, app, errors: {} } as unknown as BaseProps, "desktop", []));

test("on a cellular network nothing is fetched ahead: not the menu, not under a pointer, not at a touch", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD15", async () => {
  withPointer();
  onNetwork({ type: "cellular" });
  const issues = await sample("issues");
  const { user, sent } = await openPage(issues);
  vi.useFakeTimers();
  startAhead(issues.props);

  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 3));
  vi.useRealTimers();
  fireEvent.touchStart(menuLink(t("nav.tasks")));
  await user.hover(menuLink(t("nav.tasks")));
  // longer than the delay of a hover
  await act(() => new Promise((done) => setTimeout(done, 150)));

  expect(sent).toHaveLength(0);
}));

test("a desktop that does not say which network it is on fetches the menu and what is under the pointer", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD16", async () => {
  withPointer();
  onNetwork({});
  const issues = await sample("issues");
  const { user, sent } = await openPage(issues);

  await user.hover(menuLink(t("nav.tasks")));
  await waitFor(() => expect(sent).toHaveLength(1));
  vi.useFakeTimers();
  startAhead(issues.props);
  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 2));

  expect(sent.length).toBeGreaterThan(1);
}));

test("a network that changes counts from the next fetch", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD17", async () => {
  const network = Object.assign(new EventTarget(), { type: "cellular" });
  onNetwork(network);
  const issues = await sample("issues");
  const { sent } = await openPage(issues);
  vi.useFakeTimers();
  startAhead(issues.props);
  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 3));
  expect(sent).toHaveLength(0);

  network.type = "wifi";
  network.dispatchEvent(new Event("change"));
  await act(() => vi.advanceTimersByTimeAsync(AHEAD_GAP_MS * 2));

  expect(sent.length).toBeGreaterThan(0);
}));
