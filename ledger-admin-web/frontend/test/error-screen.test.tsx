// SPDX-License-Identifier: AGPL-3.0-or-later
// The page of a request that did not succeed, and the state of the MCP server on the start page.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import type { Device } from "@/lib/types";
import { openPage, sample } from "./page";

veridgerKind("UNIT");

const way = () => screen.getByRole("link", { name: /^(Sign in|Back to the start)$/ });

test.each<Device>(["desktop", "tablet", "phone"])("a missing page tells what happened and leads to the start on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8484", async (device) => {
  await openPage("error-404", { device });
  expect(screen.getByRole("heading", { level: 1, name: "Page not found" })).toBeTruthy();
  expect(screen.getByRole("alert").textContent).toContain("없는 페이지입니다.");
  expect(document.body.textContent).toContain("404 · NOT_FOUND");
  expect(way().getAttribute("href")).toBe("/");
}));

test.each([
  [403, "You are not allowed to do this"],
  [409, "This clashes with another change"],
  [500, "The server ran into a problem"],
  [413, "The request failed"],
])("the status %i has its heading", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8485", async (status, title) => {
  await openPage("error-404", { props: { status } });
  expect(screen.getByRole("heading", { level: 1, name: title })).toBeTruthy();
}));

test("a trace id can be copied and the page before is one step back", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8486", async () => {
  window.history.pushState(null, "", "/before");
  Object.defineProperty(document, "referrer", { configurable: true, value: `${location.origin}/before` });
  const back = vi.spyOn(window.history, "back").mockImplementation(() => {});
  const { user } = await openPage("error-404", { props: { status: 500, traceId: "trace-1" } });
  expect(screen.getByText("trace-1")).toBeTruthy();
  await user.click(screen.getByRole("button", { name: "Go back" }));
  expect(back).toHaveBeenCalledOnce();
  back.mockRestore();
  Reflect.deleteProperty(document, "referrer");
}));

test("an anonymous visitor is led to the sign-in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8487", async () => {
  await openPage("error-404", { app: { signedIn: false } });
  expect(way().getAttribute("href")).toBe("/login");
}));

test("a missing sign-in leads to the sign-in even for a session that was signed in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8488", async () => {
  await openPage("error-404", { props: { status: 401, code: "UNAUTHORIZED" } });
  expect(way().getAttribute("href")).toBe("/login");
}));

test("a refused one-time code leads to the sign-in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8489", async () => {
  const page = await sample("error-404");
  await openPage({ ...page, url: "/login/ott" }, { props: { status: 403, code: "CSRF_REJECTED" } });
  expect(way().getAttribute("href")).toBe("/login");
}));

test("an MCP server that is down is told as an alert with its reason, and one that is up is no alert", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8490", async () => {
  const page = await sample("overview");
  const overview = page.props.overview as Record<string, unknown>;
  await openPage(page, { props: { overview: { ...overview, mcp: { state: "DOWN", reason: "TIMEOUT" } } } });
  const alert = screen.getAllByRole("alert").find((one) => one.textContent?.includes("MCP"));
  expect(alert?.textContent).toContain("MCP server: Down");
  expect(within(alert as HTMLElement).getByText(/the server did not answer in time/)).toBeTruthy();
  await openPage("overview");
  expect(screen.queryAllByRole("alert").filter((one) => one.textContent?.includes("MCP"))).toEqual([]);
}));
