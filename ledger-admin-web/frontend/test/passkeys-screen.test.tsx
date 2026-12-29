// SPDX-License-Identifier: AGPL-3.0-or-later
// The passkeys of the owner: the managed list, and the enrolment of a session of a one-time code.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test, vi } from "vitest";
import type { Device } from "@/lib/types";
import { openPage } from "./page";

veridgerKind("UNIT");

const passkey = (credentialId: string, label: string) => ({ credentialId, label, fingerprint: `fp-${label}`, registeredAt: "2026-12-01T00:00:00Z" });
const bytes = new Uint8Array([1, 2, 3]).buffer;

afterEach(() => {
  vi.restoreAllMocks();
  Reflect.deleteProperty(window, "PublicKeyCredential");
  Reflect.deleteProperty(navigator, "credentials");
});

test.each<Device>(["desktop", "tablet", "phone"])("without a passkey the page says so and how one is added on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8537", async (device) => {
  await openPage("passkeys", { device });
  expect(screen.getByText("No passkey is registered yet.")).toBeTruthy();
  expect(document.body.textContent).toContain("run the command below on the server");
  expect(screen.getByText("ledger-server-tool passkey-code")).toBeTruthy();
}));

test("a registered passkey closes the registration and names the command that replaces it, in the language of the page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8538", async () => {
  const props = { registrationOpen: false, passkeys: [passkey("a", "laptop")] };
  await openPage("passkeys", { props });
  expect(document.body.textContent).toContain("Only one passkey can be registered");
  expect(document.body.textContent).toContain("The last active passkey cannot be revoked here.");
  await openPage("passkeys", { props, app: { locale: "ko" } });
  expect(document.body.textContent).toContain("패스키는 하나만 등록할 수 있고");
}));

test("a passkey is revoked only after the question", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8539", async () => {
  const { sent, user } = await openPage("passkeys", { props: { passkeys: [passkey("a", "laptop"), passkey("b", "phone")] } });
  await user.click(screen.getAllByRole("button", { name: "More actions" })[0] as HTMLElement);
  await user.click(await screen.findByRole("menuitem", { name: "Revoke laptop…" }));
  const question = await screen.findByRole("alertdialog", { name: "Revoke passkey?" });
  expect(sent).toEqual([]);
  await user.click(within(question).getByRole("button", { name: "Revoke passkey" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/passkeys/revoke", form: { credentialId: "a" } });
}));

test("the enrolment shows its steps and offers no menu and no revocation", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8540", async () => {
  await openPage("passkeys", { props: { enrolling: true, passkeys: [passkey("a", "laptop")] } });
  const current = within(screen.getByRole("list", { name: "Register a passkey" })).getAllByRole("listitem").filter((step) => step.getAttribute("aria-current") === "step");
  expect(current.map((step) => step.textContent)).toEqual(["2Register passkey"]);
  expect(screen.queryByRole("navigation")).toBeNull();
  expect(screen.queryByRole("button", { name: "More actions" })).toBeNull();
}));

test("after the registration the way on is a new sign-in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8541", async () => {
  const { sent, user } = await openPage("passkeys", { props: { enrolling: true, registered: true, registrationOpen: false } });
  await user.click(screen.getByRole("button", { name: "Go to sign in" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/logout" });
}));

test("a registration sends the signed passkey with its label and tells when the server does not take it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8542", async () => {
  Object.defineProperty(window, "PublicKeyCredential", { configurable: true, value: class {} });
  const create = () =>
    Promise.resolve({
      id: "key",
      rawId: bytes,
      type: "public-key",
      authenticatorAttachment: null,
      getClientExtensionResults: () => ({}),
      response: { attestationObject: bytes, clientDataJSON: bytes, getTransports: () => ["internal"] },
    });
  Object.defineProperty(navigator, "credentials", { configurable: true, value: { create } });
  const fetched = vi.spyOn(globalThis, "fetch").mockImplementation((path) =>
    Promise.resolve(Response.json(String(path).endsWith("/options") ? { challenge: "AQID", user: { id: "AQID" } } : { success: false })),
  );
  const { user } = await openPage("passkeys", { props: { enrolling: true } });
  const label = screen.getByRole("textbox", { name: "Label" });
  await user.clear(label);
  await user.type(label, "laptop");
  await user.click(screen.getByRole("button", { name: "Register" }));
  expect((await screen.findByRole("alert")).textContent).toContain("The passkey could not be used.");
  const [path, request] = fetched.mock.calls[1] ?? [];
  expect(path).toBe("/webauthn/register");
  expect(request?.headers).toMatchObject({ "X-CSRF-TOKEN": "csrf-token" });
  expect(JSON.parse(String(request?.body))).toMatchObject({ publicKey: { label: "laptop", credential: { id: "key", rawId: "AQID", response: { transports: ["internal"] } } } });
}));
