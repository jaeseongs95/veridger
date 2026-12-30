// SPDX-License-Identifier: AGPL-3.0-or-later
// Enter that ends a composed letter in a list that is narrowed by typing, the modal dialogs, and the actions at their feet.
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test, vi } from "vitest";
import { kit } from "@/devices/desktop/kit";
import { KitContext } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Choices } from "@/ui/choices";
import { dialog, held, openPage, openPart, openRow, rowAction, sample, withProps } from "./page";

veridgerKind("UI");

const posted: Event[] = [];
/** The browser would leave the page to send the form; here the form is only counted. */
const browser = (event: Event) => {
  if (!event.defaultPrevented) posted.push(event);
  event.preventDefault();
};
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  window.removeEventListener("submit", browser);
  posted.length = 0;
});

/** The Enter that Safari sends just after a composition has ended, without isComposing (WebKit bug 165004). */
function safariEnter(input: HTMLElement) {
  fireEvent.compositionEnd(input);
  fireEvent.keyDown(input, { key: "Enter" });
}

/** An Enter long enough after the last composition to be a key of its own. */
const later = () => act(() => new Promise<void>((done) => setTimeout(done, 60)));

/** The part of a dialog that scrolls. */
const scrolled = (element: Element) => element.closest(".overflow-y-auto");
const precedes = (first: Element, second: Element) => !!(first.compareDocumentPosition(second) & Node.DOCUMENT_POSITION_FOLLOWING);

test("Enter that only ends a composed letter opens nothing from the search, and the Enter after it does", veridgerCase("PG_LEDGER_MCP-TC-UI-0199", async () => {
  const hit = { entity: "issue", id: "STUDIO-I-0002", title: "The export loses a second", state: "VERIFIED" };
  vi.spyOn(globalThis, "fetch").mockImplementation(async () => Response.json({ items: [hit], more: false }));
  const { user, sent, answer } = await openPage("issues");
  const issue = await sample("issue");
  answer(() => ({ page: issue }));
  fireEvent.keyDown(document.body, { key: "/" });
  const box = within(await dialog(t("ui.find")));
  const input = box.getByRole("combobox", { name: t("ui.find") });
  await user.type(input, "second");
  await box.findByRole("option", { name: /The export loses a second/ });

  fireEvent.keyDown(input, { key: "Enter", isComposing: true });
  safariEnter(input);
  expect(screen.queryByRole("dialog"), "the search stays open").not.toBeNull();
  expect(sent).toHaveLength(0);

  await later();
  fireEvent.keyDown(input, { key: "Enter" });
  await waitFor(() => expect(sent.at(-1)?.url).toContain("/issues/STUDIO-I-0002"));
}));

test("Enter that only ends a composed letter chooses nothing from a long list of choices", veridgerCase("PG_LEDGER_MCP-TC-UI-0200", async () => {
  const chosen = vi.fn();
  const choices = Array.from({ length: 11 }, (_, index) => ({ label: `project ${index}`, onSelect: chosen }));
  const user = userEvent.setup({ delay: null });
  render(<Choices label="Project" trigger={<button type="button">Project</button>} choices={choices} />, { wrapper: ({ children }) => <KitContext value={kit}>{children}</KitContext> });
  await user.click(screen.getByRole("button", { name: "Project" }));
  const input = await screen.findByRole("combobox", { name: "Project" });
  await user.type(input, "project 1");
  await user.keyboard("{ArrowDown}");

  fireEvent.keyDown(input, { key: "Enter", isComposing: true });
  safariEnter(input);
  expect(chosen).not.toHaveBeenCalled();

  await later();
  fireEvent.keyDown(input, { key: "Enter" });
  expect(chosen).toHaveBeenCalledOnce();
}));

test("the search and the question of a way back tell that they are modal", veridgerCase("PG_LEDGER_MCP-TC-UI-0201", async () => {
  const { user } = await openPage("grants-session");
  fireEvent.keyDown(document.body, { key: "k", ctrlKey: true });
  expect((await dialog(t("ui.find"))).getAttribute("aria-modal")).toBe("true");
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

  await user.click(screen.getByRole("button", { name: "Add project" }));
  const form = await dialog("Add project permissions");
  await openPart(user, t("grants.scopes"));
  await user.click(within(form).getByRole("button", { name: t("grants.presets.saveCurrent") }));
  const preset = await dialog(t("grants.presets.editor.addTitle"));
  await user.type(within(preset).getByRole("textbox", { name: t("grants.presets.field.name") }), "Half a name");
  await user.click(within(preset).getByRole("button", { name: t("common.cancel") }));
  const question = await screen.findByRole("alertdialog", { name: t("modal.dirtyMessage") });
  expect(question.getAttribute("aria-modal")).toBe("true");
}));

test("the preset of the consent page is added from the foot of its dialog, which stays while the form is on its way", veridgerCase("PG_LEDGER_MCP-TC-UI-0202", async () => {
  await openPage("oauth-consent", { props: { consentPreset: { name: "Mine", project: "" }, formErrorDetail: "taken" } });
  const user = userEvent.setup({ delay: null });
  const box = await dialog(t("grants.presets.editor.addTitle"));
  const name = within(box).getByRole<HTMLInputElement>("textbox", { name: t("grants.presets.field.name") });
  const cancel = within(box).getByRole<HTMLButtonElement>("button", { name: t("common.cancel") });
  const add = within(box).getByRole<HTMLButtonElement>("button", { name: t("grants.presets.submit.add") });
  expect(scrolled(add)).toBeNull();
  expect(scrolled(cancel)).toBeNull();
  expect(precedes(cancel, add), "the way back comes first").toBe(true);
  expect(add.form).toBe(name.form);

  window.addEventListener("submit", browser);
  await user.click(add);
  expect(posted).toHaveLength(1);
  expect(cancel.disabled).toBe(true);
  expect(add.getAttribute("aria-busy")).toBe("true");
  await user.click(within(box).getByRole("button", { name: t("common.close") }));
  await user.keyboard("{Escape}");
  expect(screen.queryByRole("alertdialog")).toBeNull();
  expect(screen.queryByRole("dialog")).not.toBeNull();

  // the browser shows the page again from its history
  fireEvent(window, new Event("pageshow"));
  await waitFor(() => expect(cancel.disabled).toBe(false));
}));

test("the question about a milestone has its actions at its foot, outside of what scrolls", veridgerCase("PG_LEDGER_MCP-TC-UI-0203", async () => {
  const page = await sample("milestones");
  const [first, ...others] = page.props.milestones as Record<string, unknown>[];
  const ready = { ...first, readinessState: "READY_TO_CLOSE", closedUnverified: 1, remaining: 0 };
  const { user, answer } = await openPage(withProps(page, { milestones: [ready, ...others] }));
  answer(() => held().reply);
  await rowAction(user, first!.name as string, t("milestones.action.close"));
  const asked = await dialog(t("milestones.confirm.title.CLOSED", first!.name));
  const submit = within(asked).getByRole("button", { name: t("milestones.confirm.submit.CLOSED") });
  const cancel = within(asked).getByRole("button", { name: t("common.cancel") });
  expect(scrolled(submit)).toBeNull();
  expect(scrolled(cancel)).toBeNull();
  expect(precedes(cancel, submit)).toBe(true);
}));

test("the decision on a purpose stands at the foot of its popup, the refusal before the confirmation", veridgerCase("PG_LEDGER_MCP-TC-UI-0204", async () => {
  const page = await sample("purposes");
  const [first] = page.props.purposes as Record<string, unknown>[];
  const waiting = { ...first, state: "PROPOSED", text: "a purpose that waits" };
  const { user } = await openPage(withProps(page, { purposes: [waiting] }));
  const box = await openRow(user, /a purpose that waits/);
  const confirm = within(box).getByRole("button", { name: t("purposes.action.confirmNamed", first!.id) });
  const refuse = within(box).getByRole("button", { name: t("purposes.action.refuseNamed", first!.id) });
  expect(scrolled(confirm)).toBeNull();
  expect(precedes(refuse, confirm)).toBe(true);
}));

test("the decision on a proposed rule stands at the foot of its popup, the rejection before the approval", veridgerCase("PG_LEDGER_MCP-TC-UI-0205", async () => {
  const page = await sample("rules-proposals");
  const [proposal] = page.props.pendingProposals as { proposalId: string }[];
  const { user } = await openPage(page);
  const [cell] = screen.getAllByText(proposal!.proposalId);
  const opener = within(cell!.closest("tr")!).getAllByRole("button").find((one) => one.getAttribute("aria-haspopup") === "dialog")!;
  await user.click(opener);
  const box = await dialog();
  const approve = within(box).getByRole("button", { name: `${t("rules.proposal.approve")}: ${proposal!.proposalId}` });
  const reject = within(box).getByRole("button", { name: `${t("rules.proposal.reject")}: ${proposal!.proposalId}` });
  expect(scrolled(approve)).toBeNull();
  expect(precedes(reject, approve)).toBe(true);
}));
