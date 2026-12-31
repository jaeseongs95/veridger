// SPDX-License-Identifier: AGPL-3.0-or-later
// The way back from a form asks before typed input is lost, a button sends once, and a failure on the way is told or left alone.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import {
  dialog,
  endComposition,
  enterAfterComposition,
  headAction,
  held,
  openPage,
  openPart,
  type Opened,
  rowAction,
  sample,
} from "./page";

veridgerKind("UI");

const cancel = (scope: HTMLElement) => within(scope).getByRole<HTMLButtonElement>("button", { name: t("common.cancel") });
const question = () => screen.findByRole("alertdialog", { name: t("modal.dirtyMessage") });
const keep = async (user: Opened["user"]) => user.click(within(await question()).getByRole("button", { name: t("modal.dirtyKeep") }));
const discard = async (user: Opened["user"]) => user.click(within(await question()).getByRole("button", { name: t("modal.dirtyDiscard") }));
const gone = () => waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

async function policy(user: Opened["user"]) {
  await headAction(user, t("sessions.policy.change"));
  return dialog(t("sessions.policy.title"));
}

test(
  "Cancel over typed input asks before it closes, and keeping goes back to what was typed",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0167", async () => {
    const { user, sent } = await openPage("sessions");
    const form = await policy(user);
    const value = within(form).getByRole<HTMLInputElement>("spinbutton", { name: t("sessions.policy.value") });
    await user.clear(value);
    await user.type(value, "7");

  await user.click(cancel(form));
  await keep(user);
  expect(value.value).toBe("7");
  await user.click(cancel(form));
  await discard(user);
  await gone();
  expect(sent).toEqual([]);
}));

test("while a form is being sent its Cancel is disabled and its dialog stays", veridgerCase("PG_LEDGER_MCP-TC-UI-0168", async () => {
  const { user, answer } = await openPage("sessions");
  const write = held();
  answer(() => write.reply);
  const form = await policy(user);
  await user.click(within(form).getByRole("button", { name: t("sessions.policy.save") }));

  await waitFor(() => expect(cancel(form).disabled).toBe(true));
  await user.keyboard("{Escape}");
  expect(screen.queryByRole("dialog")).not.toBeNull();
  await act(async () => write.release({ page: await sample("sessions") }));
  await gone();
}));

test("the way back works as soon as its button can be pressed again after a refusal", veridgerCase("PG_LEDGER_MCP-TC-UI-0211", async () => {
  const page = await sample("sessions");
  const { user, answer } = await openPage(page);
  const write = held();
  answer(() => write.reply);
  const form = await policy(user);
  const value = within(form).getByRole<HTMLInputElement>("spinbutton", { name: t("sessions.policy.value") });
  await user.clear(value);
  await user.type(value, "7");
  await user.click(within(form).getByRole("button", { name: t("sessions.policy.save") }));
  await waitFor(() => expect(cancel(form).disabled).toBe(true));

  // pressed in the moment in which it is drawn as one that can be pressed, before anything else has run
  const back = cancel(form);
  let pressed = false;
  const watch = new MutationObserver(() => {
    if (back.disabled) return;
    watch.disconnect();
    pressed = true;
    back.click();
  });
  watch.observe(back, { attributes: true });
  write.release({ status: 400, page: { ...page, props: { ...page.props, formErrorDetail: "Refused." } } });

  await waitFor(() => expect(pressed).toBe(true));
  expect(await question()).toBeTruthy();
}));

test("an attribute of a new project that is changed counts as typed input", veridgerCase("PG_LEDGER_MCP-TC-UI-0169", async () => {
  const { user } = await openPage("projects");
  await user.click(screen.getAllByRole("button", { name: t("projects.add") })[0]!);
  const form = await dialog(t("projects.add"));
  const box = within(form).getAllByRole<HTMLInputElement>("checkbox")[0]!;
  await user.click(box);

  await user.click(cancel(form));
  await keep(user);
  expect(box.checked).toBe(true);
}));

test("a session that is typed into a new grant counts as typed input", veridgerCase("PG_LEDGER_MCP-TC-UI-0170", async () => {
  const { user } = await openPage("grants-session");
  await user.click(screen.getByRole("button", { name: "Give permission" }));
  const form = await dialog(t("grants.authorOnly.title"));
  const session = within(form).getByRole<HTMLInputElement>("textbox", { name: t("grants.sessionId.label") });
  await user.type(session, "abc-123");

  await user.click(cancel(form));
  await keep(user);
  expect(session.value).toBe("abc-123");
}));

test(
  "the way back from a preset asks about the preset alone, not about the grant form that stays behind it",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0171", async () => {
    const { user } = await openPage("grants-session");
    await user.click(screen.getByRole("button", { name: "Add project" }));
    const form = await dialog("Add project permissions");
    await user.type(within(form).getByRole("textbox", { name: t("grants.note") }), "keep me");
    await openPart(user, t("grants.scopes"));
    await user.click(within(form).getByRole("button", { name: t("grants.presets.saveCurrent") }));
    const preset = await dialog(t("grants.presets.editor.addTitle"));

  // nothing typed into the preset: it goes without a question
  await user.click(cancel(preset));
  expect(screen.queryByRole("alertdialog")).toBeNull();
  await user.click(within(await dialog("Add project permissions")).getByRole("button", { name: t("grants.presets.saveCurrent") }));
  const again = await dialog(t("grants.presets.editor.addTitle"));
  const name = within(again).getByRole<HTMLInputElement>("textbox", { name: t("grants.presets.field.name") });
  await user.type(name, "Half a name");
  await user.click(cancel(again));
  await keep(user);
  expect(name.value).toBe("Half a name");
  await user.click(cancel(again));
  await discard(user);
  await dialog("Add project permissions");
}));

test(
  "an action of a row that is pressed twice while it is on its way is sent once",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0172", async () => {
    const page = await sample("projects");
    const { user, sent, answer } = await openPage(page);
    const write = held();
    answer(() => write.reply);
    const project = (page.props.projects as { displayName: string; active: boolean; defaultProject: boolean }[]).find(
      (one) => one.active && !one.defaultProject,
    )!;

  await rowAction(user, project.displayName, t("projects.default.set"));
  await waitFor(() => expect(sent).toHaveLength(1));
  await rowAction(user, project.displayName, t("projects.default.set"));
  expect(sent).toHaveLength(1);

  // once it ended, it can be sent again
  await act(async () => write.release({ page }));
  answer(() => ({ page }));
  await rowAction(user, project.displayName, t("projects.default.set"));
  await waitFor(() => expect(sent).toHaveLength(2));
}));

test("the answer of a search that a newer text replaced is left alone", veridgerCase("PG_LEDGER_MCP-TC-UI-0173", async () => {
  const { user } = await openPage("test-case");
  await openPart(user, t("page.part.links"));
  await user.click(screen.getByRole("tab", { name: /^Specs/ }));
  let read!: (body: unknown) => void;
  const fetched = vi.fn(async () => ({ ok: true, json: () => new Promise((resolve) => (read = resolve)) }));
  // only what this test replaced is put back: the other stand-ins of the browser belong to every test
  const replaced = vi.spyOn(globalThis, "fetch").mockImplementation(fetched as unknown as typeof fetch);
  try {
    const field = screen.getByRole("textbox", { name: t("tests.cases.specId") });
    await user.clear(field);
    fireEvent.change(field, { target: { value: "old" } });
    await waitFor(() => expect(fetched).toHaveBeenCalledTimes(1));
    fireEvent.change(field, { target: { value: "older" } });
    await act(async () => read({ items: [{ entity: "spec", id: "STALE-S-0001", title: "the old answer" }] }));
    expect(screen.queryByText("STALE-S-0001")).toBeNull();
  } finally {
    replaced.mockRestore();
  }
}));

test("a preview of the key set that is no JSON is shown as it was written", veridgerCase("PG_LEDGER_MCP-TC-UI-0174", async () => {
  const { user } = await openPage("oauth-keys", { props: { jwksPreviewJson: "{broken" } });
  await openPart(user, t("oauth.keys.jwksPreview"));
  expect(screen.getByText("{broken")).toBeTruthy();
}));

async function guidelines(props?: Record<string, unknown>) {
  const opened = await openPage("review-guidelines", { props });
  await opened.user.click(screen.getByRole("button", { name: t("common.edit") }));
  const input = screen.getByLabelText(t("reviewGuidelines.file")) as HTMLInputElement;
  const pick = (file: File) => {
    Object.defineProperty(input, "files", { value: [file], configurable: true });
    fireEvent.change(input);
  };
  const why = () =>
    (input.getAttribute("aria-describedby") ?? "")
      .split(" ")
      .map((id) => document.getElementById(id)?.textContent ?? "")
      .join(" ");
  return { ...opened, pick, why };
}

test(
  "a file that is too large for the limit is refused without being read, and one that cannot be read says so",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0175", async () => {
    const { pick, why } = await guidelines({ maxLength: 40 });
    const large = new File(["x".repeat(200)], "large.md");
    const read = vi.fn();
    Object.defineProperty(large, "arrayBuffer", { value: read });
    pick(large);
    await waitFor(() => expect(why()).toContain(t("reviewGuidelines.file.tooLong", 40)));
    expect(read).not.toHaveBeenCalled();

  const lost = new File(["x"], "lost.md");
  Object.defineProperty(lost, "arrayBuffer", { value: () => Promise.reject(new DOMException("gone", "NotReadableError")) });
  pick(lost);
  await waitFor(() => expect(why()).toContain(t("reviewGuidelines.file.unreadable")));
}));

test(
  "Cancel of the guidelines, which stand on their page and in no dialog, asks before typed text is lost",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0176", async () => {
    const { user } = await guidelines();
    const box = () => screen.queryByRole<HTMLTextAreaElement>("textbox", { name: t("reviewGuidelines.text") });
    await user.type(box()!, " more");
    await user.click(screen.getByRole("button", { name: t("common.cancel") }));
    await keep(user);
    expect(box()!.value).toContain(" more");
    await user.click(screen.getByRole("button", { name: t("common.cancel") }));
    await discard(user);
    await waitFor(() => expect(box()).toBeNull());
  }),
);

test(
  "Enter that Safari sends just after a composition has ended does not send the form",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0177", async () => {
    const { user } = await openPage("sessions");
    const form = await policy(user);
    const value = within(form).getByRole("spinbutton", { name: t("sessions.policy.value") });
    endComposition(value);
    expect(enterAfterComposition(value, 5)).toBe(false);
    expect(enterAfterComposition(value, 60)).toBe(true);
  }),
);
