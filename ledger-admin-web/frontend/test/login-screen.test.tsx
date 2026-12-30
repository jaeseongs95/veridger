// SPDX-License-Identifier: AGPL-3.0-or-later
// The sign-in page.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test, vi } from "vitest";
import type { Device } from "@/lib/types";
import { openPage, sample } from "./page";

veridgerKind("UNIT");

afterEach(() => {
  vi.restoreAllMocks();
  Reflect.deleteProperty(window, "PublicKeyCredential");
  Reflect.deleteProperty(navigator, "credentials");
});

function browserWithPasskeys(failure: DOMException) {
  Object.defineProperty(window, "PublicKeyCredential", { configurable: true, value: class {} });
  Object.defineProperty(navigator, "credentials", { configurable: true, value: { get: () => Promise.reject(failure) } });
}

test.each<Device>(["desktop", "tablet", "phone"])("the sign-in takes the admin token on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8506", async (device) => {
  const { sent, user } = await openPage("login", { device });
  expect(screen.getByRole("heading", { level: 1, name: "Sign in" })).toBeTruthy();
  await user.type(screen.getByLabelText("Admin token"), "secret");
  await user.click(screen.getByRole("button", { name: "Sign in" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/login", form: { username: "owner", token: "secret" } });
}));

test("a refused token is told beside the form", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8507", async () => {
  const { answer, user } = await openPage("login");
  const page = await sample("login");
  answer(() => ({ page: { ...page, props: { ...page.props, formErrorDetail: "The token is wrong." } } }));
  await user.type(screen.getByLabelText("Admin token"), "wrong");
  await user.click(screen.getByRole("button", { name: "Sign in" }));
  expect((await screen.findByRole("alert")).textContent).toContain("The token is wrong.");
}));

test("the providers are links to their sign-in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8508", async () => {
  await openPage("login", { props: { providers: [{ id: "mock", name: "Mock provider" }] } });
  expect(screen.getByRole("link", { name: "Sign in with Mock provider" }).getAttribute("href")).toBe("/oauth2/authorization/mock");
}));

test("after a failed sign-in the reason is told and a one-time code can be typed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8509", async () => {
  const { sent, user } = await openPage("login", { props: { errorKey: "login.error.oidcExpired", enrollment: true } });
  expect(screen.getByRole("alert").textContent).toContain("The sign-in expired");
  await user.type(screen.getByRole("textbox", { name: "One-time code" }), "code-1");
  await user.click(screen.getByRole("button", { name: "Continue" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/login/ott", form: { token: "code-1" } });
}));

test("the page tells of a sign-out and of the setup mode with the command that ends it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8510", async () => {
  await openPage("login", { props: { loggedOut: true, setupMode: true, tokenSignIn: false, enrollment: false } });
  expect(document.body.textContent).toContain("You are signed out.");
  expect(document.body.textContent).toContain("driver-register");
  expect(screen.queryByLabelText("Admin token")).toBeNull();
}));

test.each([
  ["en", "Sign in with a passkey"],
  ["ko", "패스키로 로그인"],
])("the passkey sign-in is named in the language %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8511", async (locale, name) => {
  await openPage("login", { props: { passkeySignIn: true }, app: { locale } });
  expect(screen.getByRole("button", { name })).toBeTruthy();
}));

test("a browser without passkeys says so and offers no ceremony", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8512", async () => {
  await openPage("login", { props: { passkeySignIn: true } });
  expect((screen.getByRole("button", { name: "Sign in with a passkey" }) as HTMLButtonElement).disabled).toBe(true);
  expect(screen.getByRole("alert").textContent).toContain("This browser does not support passkeys");
}));

test("a ceremony that was canceled is told as canceled", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8513", async () => {
  browserWithPasskeys(new DOMException("no", "NotAllowedError"));
  vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ challenge: "AQID" }));
  const { user } = await openPage("login", { props: { passkeySignIn: true } });
  await user.click(screen.getByRole("button", { name: "Sign in with a passkey" }));
  expect((await screen.findByRole("alert")).textContent).toContain("Passkey sign-in or registration was canceled.");
}));

test.each([
  [401, "This passkey was not recognized or has been revoked."],
  [403, "The session or security token expired."],
  [500, "The passkey could not be used."],
])("a ceremony that the server refuses with %i is told", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8514", async (status, text) => {
  browserWithPasskeys(new DOMException("no", "UnknownError"));
  vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response("{}", { status }));
  const { user } = await openPage("login", { props: { passkeySignIn: true } });
  await user.click(screen.getByRole("button", { name: "Sign in with a passkey" }));
  expect((await screen.findByRole("alert")).textContent).toContain(text);
}));

test.each([
  ["en", "Source code"],
  ["ko", "소스 코드"],
])("the source of the product is linked in the language %s without telling it about this page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8515", async (locale, name) => {
  await openPage("login", { app: { locale } });
  const link = within(document.body).getByRole("link", { name });
  expect(link.getAttribute("href")).toBe("https://github.com/jaeseongs95/veridger");
  expect(link.getAttribute("rel")).toBe("noopener noreferrer");
}));
