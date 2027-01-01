// SPDX-License-Identifier: AGPL-3.0-or-later
// Lists and records: empty lists, the pager, the filters, the parts of one record and the fresh sign-in.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { describe, expect, test } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import { closeDialog, dialog, openPage, openPanel, openPart, openRow, sample, takeAction, withProps } from "./page";

veridgerKind("UNIT");

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  test("a list that the filters emptied offers to reset them, and one without records does not", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8571", async () => {
    const page = await sample("issues");
    const list = page.props.page as object;
    const empty = { ...list, items: [], matchingCount: 0 };

    await openPage(withProps(page, { page: empty, hasFilters: true }), { device });
    expect(screen.getByText(t("common.noMatch"))).toBeTruthy();
    expect(screen.getByRole("link", { name: t("common.resetFilters") })).toBeTruthy();

    await openPage(withProps(page, { page: empty, hasFilters: false }), { device });
    expect(screen.getByText(t("common.noRows"))).toBeTruthy();
    expect(screen.queryByRole("link", { name: t("common.resetFilters") })).toBeNull();
  }));

  test("a list without a project sends the person to the projects", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8572", async () => {
    const page = await sample("issues");
    await openPage(withProps(page, { choice: { ...(page.props.choice as object), selected: null, projects: [], hasInactiveProjects: false } }), { device });

    expect(screen.getByText(t("common.noProject"))).toBeTruthy();
    expect(screen.getAllByRole("link", { name: t("nav.projects") }).length).toBeGreaterThan(0);
  }));

  test("another number of rows starts from the first page, and the next page is a link", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8573", async () => {
    const page = await sample("issues");
    const { user, sent, answer } = await openPage(page, { device });
    // as the server does, the answer has the address that was asked for
    answer((request) => ({ page: { ...page, url: request.url } }));

    expect(screen.getByRole("link", { name: t("paging.next") }).getAttribute("href")).toContain("cursor=");
    expect(screen.getByRole("button", { name: t("paging.previous") })).toHaveProperty("disabled", true);
    await user.selectOptions(screen.getByRole("combobox", { name: t("paging.size") }), "25");

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("limit=25");
    expect(sent[0]!.url).not.toContain("cursor");
  }));

  test("an issue shows its properties, and its milestones are linked and unlinked from its dialog", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8574", async () => {
    const page = await sample("issue");
    const { user, sent, answer } = await openPage(page, { device });
    const [linked] = page.props.linkedMilestones as { name: string }[];
    const [available] = page.props.availableMilestones as { name: string }[];
    answer(() => ({ status: 409, page: withProps(page, { formErrorDetail: "Changed meanwhile.", milestoneFormFailed: true }) }));
    const links = await openPanel(user, t("milestones.title"));

    await user.selectOptions(within(links).getByRole("combobox", { name: t("milestones.link") }), available!.name);
    await within(links).findByText("Changed meanwhile.");
    await user.click(within(links).getByRole("button", { name: t("milestones.unlinkNamed", linked!.name) }));

    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[0]!.form).toMatchObject({ name: available!.name });
    expect(sent[1]!.form).toMatchObject({ name: linked!.name, remove: "true" });
  }));
});

test("a range of dates is applied and cleared from its popover", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8575", async () => {
  const { user, sent } = await openPage("issues");

  await user.click(screen.getByRole("button", { name: t("dates.range") }));
  const popover = await screen.findByRole("dialog", { name: t("dates.range") });
  await user.type(within(popover).getByLabelText(t("dates.from")), "2026-01-02");
  await user.selectOptions(within(popover).getByRole("combobox", { name: t("dates.field") }), "updated");
  await user.click(within(popover).getByRole("button", { name: t("ui.apply") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).toContain("dateFrom=2026-01-02");
  expect(sent[0]!.url).toContain("dateField=updated");
  expect(sent[0]!.url).toContain("dateZone=");
}));

test("an applied filter can be reset, and a search is cleared with its button", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8576", async () => {
  const page = await sample("issues");
  const { user, sent } = await openPage(withProps(page, { filter: { ...(page.props.filter as object), q: "claude", status: "OPEN" }, dates: { ...(page.props.dates as object), dateFrom: "2026-01-01", dateField: "created" } }));

  await user.click(screen.getByRole("button", { name: t("ui.clearSearch") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).not.toContain("q=");
  await user.click(screen.getByRole("button", { name: t("common.resetFilters") }));
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.url).not.toContain("status=");
  expect(sent[1]!.url).not.toContain("dateFrom");
}));

test("the test cases asked for a work can be withdrawn with a reason", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8577", async () => {
  const page = await sample("issue");
  const card = page.props.testsCard as object;
  const asked = { historyId: 7, caseId: "STUDIO-TC-UNIT-0001", title: "An asked case", askedBy: "passkey:owner", askedAt: "2026-01-01T00:00:00Z", reason: "Asked for the fix.", met: false };
  const full = {
    ...card,
    supported: true,
    hasScope: true,
    members: 2,
    met: 1,
    unmet: 1,
    milestoneName: "2.1.0",
    milestoneId: "studio-ms-5",
    milestoneLeft: true,
    asked: [asked],
    unmetCases: [{ caseId: "STUDIO-TC-UNIT-0002", title: "An unmet case", standing: "NO_TEST" }],
    items: [{ no: 1, text: "An item", caseIds: ["STUDIO-TC-UNIT-0002"], standing: "NO_CASE" }],
    metCases: [{ caseId: "STUDIO-TC-UNIT-0003", title: "STUDIO-TC-UNIT-0003", standing: "MET" }],
    droppedItems: ["A dropped item"],
    dropped: [{ caseId: "STUDIO-TC-UNIT-0004", title: "A dropped case", droppedBy: "passkey:owner", droppedAt: "2026-01-01T00:00:00Z", reason: "Not needed." }],
    links: [{ linkNo: 1, mode: "INCLUDE", kind: "TAG", pattern: "SAVE", itemText: "An item", recheck: true }],
    completionWaivers: [{ reason: "Waived once.", waivedAt: "2026-01-01T00:00:00Z" }],
  };
  const { user, sent } = await openPage(withProps(page, { testsCard: full }));

  const withdraw = await openPanel(user, t("testsCard.title"));
  expect(within(withdraw).getByRole("progressbar", { name: t("ui.progress", 1, 2) })).toBeTruthy();
  await user.click(within(withdraw).getByRole("tab", { name: new RegExp(`^${t("testsCard.tab.items")}`) }));
  expect(within(withdraw).getByText("A dropped item")).toBeTruthy();
  await user.click(within(withdraw).getByRole("tab", { name: new RegExp(`^${t("testsCard.tab.missing")}`) }));
  await takeAction(user, withdraw, t("testsCard.asked.withdraw.of", asked.caseId));
  await user.type(within(withdraw).getByRole("textbox", { name: t("testsCard.asked.withdraw.reason") }), "The case is not needed here.");
  await user.click(within(withdraw).getByRole("button", { name: t("testsCard.asked.withdraw") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).toContain("/cases/withdraw");
  expect(sent[0]!.form).toMatchObject({ historyId: "7", caseId: asked.caseId, reason: "The case is not needed here." });
  await waitFor(() => expect(within(withdraw).queryByRole("textbox")).toBeNull());
}));

test("the files of a record open and download, and a file list that is gone says so", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8578", async () => {
  const page = await sample("issue");
  const issue = page.props.issue as object;
  const item = { id: 3, kind: "COMMIT", deliverableRef: "abc", location: "https://example.org/c", summary: "Done.", checkRef: "local", checkResult: "PASS", attachmentId: "att", by: "passkey:owner", at: "2026-01-01T00:00:00Z" };
  const { user } = await openPage(withProps(page, { issue: { ...issue, deliverables: [item, { ...item, id: 4, summary: "Lost.", attachmentId: "gone" }] }, attachedFiles: { att: [{ seq: 1, fileName: "log.txt" }] } }));

  await openPart(user, t("deliverables.title"));
  const done = within(await openRow(user, "Done."));
  expect(done.getByRole("link", { name: "log.txt" }).getAttribute("href")).toBe("/attachments/att/view?seq=1");
  expect(done.getByRole("link", { name: `${t("history.attachment.download")}: log.txt` }).getAttribute("href")).toBe("/attachments/att/download?seq=1");
  await closeDialog(user);
  await openRow(user, "Lost.");
  expect(screen.getByText(t("history.attachment.unavailable"))).toBeTruthy();
}));

test("a sensitive action asks for the fresh sign-in in the way the person signed in", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8579", async () => {
  for (const method of ["token", "passkey", "oidc"]) {
    const { user } = await openPage("oauth-connections", { props: { stepUpVerified: false, stepUpMethod: method } });
    // what ends every connection waits in the menu of the tools of the list
    await takeAction(user, screen.getByRole("button", { name: /^Revoke selected/ }).parentElement!, t("oauth.families.revokeAllOpen"));
    const all = await dialog(t("oauth.confirm.revokeAllTitle"));
    const reauth = within(all).getByRole("region", { name: t("reauth.title") });

    if (method === "token") expect(within(reauth).getByLabelText(t("reauth.token.label"))).toBeTruthy();
    if (method === "passkey") expect(within(reauth).getByRole("button", { name: t("reauth.passkey.button") })).toBeTruthy();
    if (method === "oidc") expect(within(reauth).getByRole("link", { name: t("reauth.oidc.button") }).getAttribute("href")).toContain("/reauth/oidc?returnTo=");
    expect(within(all).queryByRole("button", { name: t("oauth.families.revokeAllSubmit") })).toBeNull();
  }
}));
