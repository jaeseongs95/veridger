// SPDX-License-Identifier: AGPL-3.0-or-later
// The common codes: their groups, their editor and the change of their state.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { dialog, type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("INT");

type Code = { group: string; code: string; nameKo: string; nameEn: string; state: string };

const codesOf = (page: PageData) => page.props.codes as Code[];
const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });

async function rowAction(user: Opened["user"], text: string, action: string) {
  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(text, { exact: true }));
  if (!row) throw new Error(`there is no row with ${text}`);
  await user.click(within(row).getByRole("button", { name: t("ui.more") }));
  await user.click(await screen.findByRole("menuitem", { name: action }));
}

const firstOf = (page: PageData, group: string) => codesOf(page).find((code) => code.group === group)!;

test("the editor of a new code has ten attribute inputs and sends them with the code", veridgerCase("PG_LEDGER_MCP-TC-INT-10526", async () => {
  const { user, sent } = await openPage("codes");

  await user.click(screen.getByRole("button", { name: t("codes.modal.addTitle") }));
  const editor = await dialog(t("codes.modal.addTitle"));
  expect(editor.querySelectorAll('input[name="atrb"]')).toHaveLength(10);
  await user.type(within(editor).getByRole("textbox", { name: t("codes.code") }), "NEW");
  await user.type(within(editor).getByRole("textbox", { name: t("codes.nameKo") }), "새 코드");
  await user.click(within(editor).getByRole("button", { name: t("codes.submit") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ code: "NEW", nameKo: "새 코드", version: "" });
  expect(sent[0]!.form.atrb).toHaveLength(10);
}));

test("a change of an operating attribute tells how many projects it reaches and asks to confirm it", veridgerCase("PG_LEDGER_MCP-TC-INT-10527", async () => {
  const page = await sample("codes");
  const code = codesOf(page).find((one) => one.group === "PROJECT_KIND" && one.code === "software")!;
  const groups = page.props.groups as string[];
  const shown = withProps(page, { groups: [...new Set([...groups, "PROJECT_KIND"])] });
  const { user, sent } = await openPage(shown);

  await user.click(screen.getByRole("button", { name: new RegExp(`^${label("codeGroup", "PROJECT_KIND")}`) }));
  await rowAction(user, code.code, t("codes.edit"));
  const editor = await dialog(t("codes.modal.editTitle"));
  expect(editor.textContent).toContain(t("codes.affectedProjectsNotice", 2));
  expect(within(editor).queryByRole("checkbox", { name: t("codes.confirmImpact") })).toBeNull();
  await user.type(editor.querySelector<HTMLInputElement>('input[name="atrb"]')!, "x");

  expect(within(editor).getByText(t("codes.impactSummary", 2))).toBeTruthy();
  await user.click(within(editor).getByRole("checkbox", { name: t("codes.confirmImpact") }));
  await user.click(within(editor).getByRole("button", { name: t("codes.submit") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form.confirmImpact).toBe("yes");
}));

test("a code is retired with the version that the page showed, and its state is told as text", veridgerCase("PG_LEDGER_MCP-TC-INT-10528", async () => {
  const page = await sample("codes");
  const code = firstOf(page, "ISSUE_CATEGORY");
  const versions = page.props.codeVersions as Record<string, number>;
  const { user, sent } = await openPage(page);

  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(code.code, { exact: true }))!;
  expect(within(row).getByText(label("codeState", "ACTIVE"))).toBeTruthy();
  await rowAction(user, code.code, t("codes.deactivate"));
  const asked = await dialog(t("codes.modal.deactivateTitle"));
  await user.click(within(asked).getByRole("button", { name: t("codes.modal.deactivateSubmit") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ code: code.code, state: "INACTIVE", version: String(versions[`${code.group}/${code.code}`]) });
}));

test("a retired code is told as inactive and is used again only once that is confirmed", veridgerCase("PG_LEDGER_MCP-TC-INT-10529", async () => {
  const page = await sample("codes");
  const code = firstOf(page, "ISSUE_CATEGORY");
  const { user, sent } = await openPage(withProps(page, { codes: codesOf(page).map((one) => (one === code ? { ...one, state: "INACTIVE" } : one)) }));

  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(code.code, { exact: true }))!;
  expect(within(row).getByText(label("codeState", "INACTIVE"))).toBeTruthy();
  await rowAction(user, code.code, t("codes.reactivate"));
  const asked = await dialog(t("codes.modal.reactivateTitle"));
  const send = within(asked).getByRole("button", { name: t("codes.modal.reactivateSubmit") }) as HTMLButtonElement;
  expect(send.disabled).toBe(true);
  await user.click(within(asked).getByRole("checkbox", { name: t("codes.confirmReactivation") }));
  await user.click(send);

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ state: "ACTIVE", confirmReactivation: "yes" });
}));

test("the directions of a relation are named", veridgerCase("PG_LEDGER_MCP-TC-INT-10530", async () => {
  const page = await sample("codes");
  const { user } = await openPage(page);

  await user.click(screen.getByRole("button", { name: new RegExp(`^${label("codeGroup", "RELATION_KIND")}`) }));
  await rowAction(user, firstOf(page, "RELATION_KIND").code, t("codes.edit"));
  const editor = await dialog(t("codes.modal.editTitle"));
  const direction = within(editor).getByRole("combobox", { name: t("codes.direction") });
  for (const value of page.props.directions as string[]) expect(within(direction).getByRole("option", { name: label("codeDirection", value) })).toBeTruthy();
}));

test("a phone shows the groups first and then the codes of the chosen one", veridgerCase("PG_LEDGER_MCP-TC-INT-10531", async () => {
  const page = await sample("codes");
  await openPage(page, { device: "phone" });
  const groups = screen.getByRole("navigation", { name: t("codes.filter.groupLabel") });
  expect(within(groups).getByRole("link", { name: new RegExp(label("codeGroup", "ISSUE_CATEGORY")) }).getAttribute("href")).toContain("group=ISSUE_CATEGORY");

  await openPage({ ...page, url: "/codes?group=ISSUE_CATEGORY" }, { device: "phone" });
  expect(screen.getByText(firstOf(page, "ISSUE_CATEGORY").nameEn)).toBeTruthy();
}));

test("a search without a match leaves no code, and the page opens on a tablet", veridgerCase("PG_LEDGER_MCP-TC-INT-10532", async () => {
  const { user } = await openPage("codes", { device: "tablet" });

  await user.type(screen.getByRole("textbox", { name: t("codes.search.label") }), "nothing like this");
  expect(screen.getByText(t("common.rowCount", 0))).toBeTruthy();
}));
