// SPDX-License-Identifier: AGPL-3.0-or-later
// How a refused or a dangerous action of the sessions behaves.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { dialog, openPage, type PageData, sample, settled } from "./page";

veridgerKind("UNIT");

const DETAIL = "Some entries need a change. Check the marked fields below.";
const FIELD = "Enter a lifetime between 15 minutes and 30 days.";

async function refused(extra: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("sessions");
  return {
    ...page,
    props: { ...page.props, formErrorDetail: DETAIL, formErrorCode: "VALIDATION_FAILED", fieldErrors: { ttlValue: FIELD }, ...extra },
  };
}

async function refusedPolicy(extra: Record<string, unknown> = {}) {
  const opened = await openPage("sessions");
  const answer = await refused(extra);
  opened.answer(() => ({ page: answer }));
  await opened.user.click(screen.getByRole("button", { name: "Set the expiry" }));
  const box = await dialog("Session expiration policy");
  await opened.user.click(within(box).getByRole("button", { name: "Save policy" }));
  await within(box).findByText(FIELD);
  await settled();
  return { ...opened, box };
}

test(
  "one refusal is one alert: the sentence next to an input describes it and is no alert of its own",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7082", async () => {
    const { box } = await refusedPolicy();
    const alerts = screen.getAllByRole("alert", { hidden: true });
    expect(alerts.map((alert) => alert.textContent)).toEqual([DETAIL]);
    const input = within(box).getByRole("spinbutton", { name: "Duration" });
    expect(input.getAttribute("aria-invalid")).toBe("true");
    expect(input.getAttribute("aria-describedby")?.split(" ").map((id) => document.getElementById(id)?.textContent)).toContain(FIELD);
  }),
);

test(
  "a refusal after a change of somebody else offers the latest content and makes the dialog ask before it is closed",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7966", async () => {
    const { box, user } = await refusedPolicy({ formOutdated: true });
    expect(within(box).getByRole("button", { name: "Load the present content" })).toBeTruthy();
    await user.click(within(box).getByRole("button", { name: "Close" }));
    expect(await screen.findByRole("alertdialog")).toBeTruthy();
  }),
);

test(
  "a question about a dangerous action opens on its cancel button, so Enter pressed again never sends it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7083", async () => {
    const { sent, user } = await openPage("sessions");
    await user.click(screen.getByRole("button", { name: "Sign out all devices" }));
    const question = await screen.findByRole("alertdialog", { name: "Revoke all active sessions?" });
    await waitFor(() => expect(document.activeElement).toBe(within(question).getByRole("button", { name: "Cancel" })));
    await user.keyboard("{Enter}");
    expect(sent).toEqual([]);
  }),
);
