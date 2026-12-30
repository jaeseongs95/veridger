// SPDX-License-Identifier: AGPL-3.0-or-later
// The CI access of a project: its tokens and the runners that it trusts.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { dialog, type Opened, openPage, openPart, sample } from "./page";

veridgerKind("INT");

async function rowAction(user: Opened["user"], text: string, action: string) {
  const row = screen.getAllByRole("row").find((one) => one.textContent?.includes(text));
  if (!row) throw new Error(`there is no row with ${text}`);
  await user.click(within(row).getByRole("button", { name: t("ui.more") }));
  await user.click(await screen.findByRole("menuitem", { name: action }));
}

test("a token is issued with its name, milestone and days", veridgerCase("PG_LEDGER_MCP-TC-INT-10592", async () => {
  const { user, sent } = await openPage("project-ci");

  await user.click(screen.getByRole("button", { name: t("ci.tokens.issue") }));
  const form = await dialog(t("ci.tokens.issue"));
  await user.type(within(form).getByRole("textbox", { name: t("ci.tokens.label") }), "Nightly");
  // the range is chosen by name: the widest one does not stand chosen at the start
  const issue = within(form).getByRole("button", { name: t("ci.tokens.issue") }) as HTMLButtonElement;
  expect(issue.disabled).toBe(true);
  await user.selectOptions(within(form).getByRole("combobox", { name: (name) => name.startsWith(t("ci.tokens.milestone")) }), t("ci.tokens.allMilestones"));
  await user.click(issue);

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toEqual({ label: "Nightly", milestoneId: "", ttlDays: "30" });
}));

test("a new token is shown until the owner says it is stored", veridgerCase("PG_LEDGER_MCP-TC-INT-10593", async () => {
  const createdCiToken = { id: "cit_new", label: "Nightly", prefix: "vci_1234", rawToken: "vci_1234-only-once" };
  const { user } = await openPage("project-ci", { props: { createdCiToken } });
  const close = screen.getByRole("button", { name: t("common.close") }) as HTMLButtonElement;

  expect(screen.getByText("vci_1234-only-once")).toBeTruthy();
  expect(close.disabled).toBe(true);
  await user.click(screen.getByRole("checkbox", { name: t("ci.created.saved") }));
  await user.click(close);
  await waitFor(() => expect(screen.queryByText("vci_1234-only-once")).toBeNull());
}));

test("a token is revoked only after it is confirmed", veridgerCase("PG_LEDGER_MCP-TC-INT-10594", async () => {
  const page = await sample("project-ci");
  const token = (page.props.ciTokens as { id: string; label: string }[])[0]!;
  const { user, sent } = await openPage(page);

  await rowAction(user, token.label, t("ci.tokens.revokeAction"));
  const asked = await screen.findByRole("alertdialog");
  expect(sent).toHaveLength(0);
  await user.click(within(asked).getByRole("button", { name: t("confirm.ciToken.submit") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toEqual({ tokenId: token.id });
}));

test("a trusted runner is read in full, and pausing it waits for a fresh sign-in", veridgerCase("PG_LEDGER_MCP-TC-INT-10595", async () => {
  const page = await sample("project-ci");
  const policy = (page.props.oidcPolicies as { id: string; label: string; subjectPattern: string; version: number }[])[0]!;
  const { user, sent } = await openPage(page);

  await openPart(user, t("ci.oidc.title"));
  await user.click(screen.getByRole("button", { name: policy.label }));
  const details = await dialog(policy.label);
  expect(details.textContent).toContain(policy.subjectPattern);
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  await rowAction(user, policy.label, t("ci.oidc.pause"));
  const asked = await screen.findByRole("alertdialog");
  expect(within(asked).queryByRole("button", { name: t("ci.oidc.pause") })).toBeNull();
  expect(sent).toHaveLength(0);
}));

test("after a fresh sign-in a runner is added, and its state is changed with the version that was shown", veridgerCase("PG_LEDGER_MCP-TC-INT-10596", async () => {
  const page = await sample("project-ci");
  const policy = (page.props.oidcPolicies as { id: string; label: string; version: number }[])[0]!;
  const { user, sent } = await openPage(page, { props: { stepUpVerified: true } });

  await openPart(user, t("ci.oidc.title"));
  await rowAction(user, policy.label, t("ci.oidc.pause"));
  await user.click(within(await screen.findByRole("alertdialog")).getByRole("button", { name: t("ci.oidc.pause") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toEqual({ policyId: policy.id, version: String(policy.version), state: "PAUSED" });
  await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());

  await user.click(screen.getByRole("button", { name: t("ci.oidc.add") }));
  const form = await dialog(t("ci.oidc.add"));
  await user.type(within(form).getByRole("textbox", { name: t("ci.oidc.label") }), "Releases");
  await user.click(within(form).getByRole("button", { name: t("ci.oidc.save") }));
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.form).toMatchObject({ label: "Releases" });
}));

test("a project without tokens and runners says so on each device", veridgerCase("PG_LEDGER_MCP-TC-INT-10597", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user } = await openPage("project-ci", { device, props: { ciTokens: [], oidcPolicies: [] } });
    expect(screen.getByText(t("ci.tokens.none"))).toBeTruthy();
    await openPart(user, t("ci.oidc.title"));
    expect(screen.getByText(t("ci.oidc.none"))).toBeTruthy();
    await openPage("project-ci", { device });
    expect(screen.getAllByRole("heading").length).toBeGreaterThan(0);
  }
}));
