// SPDX-License-Identifier: AGPL-3.0-or-later
// The sessions of the owner: the list, the expiry and the sign-outs.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import type { Device } from "@/lib/types";
import { dialog, openPage, sample } from "./page";

veridgerKind("UNIT");

test.each<Device>(["desktop", "tablet", "phone"])("the sessions are listed with the current one marked on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8552", async (device) => {
  await openPage("sessions", { device });
  expect(screen.getByRole("heading", { level: 1, name: "Admin sessions" })).toBeTruthy();
  expect(document.body.textContent).toContain("A session ends 1 days after the sign-in.");
  expect(screen.getByText("Current")).toBeTruthy();
  expect(screen.getByText("Unknown device")).toBeTruthy();
  expect(screen.getAllByRole("button", { name: "More actions" }).length).toBeGreaterThanOrEqual(4);
}));

test("a new expiry is sent with what was shown", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8553", async () => {
  const { sent, user } = await openPage("sessions");
  await user.click(screen.getByRole("button", { name: "Set the expiry" }));
  const box = await dialog("Session expiration policy");
  const value = within(box).getByRole("spinbutton", { name: "Duration" });
  await user.clear(value);
  await user.type(value, "2");
  await user.selectOptions(within(box).getByRole("combobox", { name: "Unit" }), "days");
  await user.click(within(box).getByRole("button", { name: "Save policy" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/sessions/policy", form: { ttlValue: "2", ttlUnit: "days" } });
  expect(sent[0]?.form.shown).toBeTruthy();
}));

test("one session is signed out only after the question", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8554", async () => {
  const { sent, user } = await openPage("sessions");
  await user.click(screen.getAllByRole("button", { name: "More actions" }).at(-1) as HTMLElement);
  await user.click(await screen.findByRole("menuitem", { name: "Revoke session Safari / iOS" }));
  const question = await screen.findByRole("alertdialog", { name: "Revoke admin session?" });
  expect(question.textContent).toContain("The session for Safari / iOS will be signed out immediately.");
  expect(sent).toEqual([]);
  await user.click(within(question).getByRole("button", { name: "Revoke session" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/sessions/revoke", form: { familyId: "19fc4b17-103e-4287-bcc6-a5863afe7756" } });
}));

test("all devices are signed out only after the question, and a refusal is told in it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8555", async () => {
  const { sent, answer, user } = await openPage("sessions");
  const page = await sample("sessions");
  answer(() => ({ page: { ...page, props: { ...page.props, formErrorDetail: "Refused." } } }));
  await user.click(screen.getByRole("button", { name: "Sign out all devices" }));
  const question = await screen.findByRole("alertdialog", { name: "Revoke all active sessions?" });
  await user.click(within(question).getByRole("button", { name: "Revoke all sessions" }));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/sessions/revoke-all" });
  expect((await within(question).findByRole("alert")).textContent).toContain("Refused.");
}));

test("an empty list says that no session is active", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8556", async () => {
  await openPage("sessions", { props: { overview: { policy: {}, activeSessions: [] }, activeSessions: [] } });
  expect(screen.getByText("No persistent owner sessions are active right now.")).toBeTruthy();
}));
