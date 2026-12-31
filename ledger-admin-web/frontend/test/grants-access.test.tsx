// SPDX-License-Identifier: AGPL-3.0-or-later
// The session grants page: the dialogs that change permissions and what their forms send.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { describe, expect, test } from "vitest";
import type { Device } from "@/lib/types";
import { dialog, type Opened, openPage, openRow, type PageData, sample, settled, takeAction } from "./page";

veridgerKind("INT");

const SESSION = "claude:3f2a9c71-5b1e-4c8e-9d42-7ab0c1e55d10";
const LABEL = "편집기 개발";
const PROJECT = "스튜디오 편집기";
const SCOPES = ["read", "issue_create", "task_update", "verify", "rule_publish", "rule_propose", "test_sync"];
const PROVIDED = [
  { name: "view", scopes: ["read"] },
  { name: "author", scopes: ["read", "issue_create", "task_update"] },
  { name: "review", scopes: ["read", "issue_create", "verify"] },
];
const NAMES: Record<string, RegExp> = {
  read: /^Read project/,
  issue_create: /^Create issues/,
  task_update: /^Edit tasks/,
  verify: /^Verify/,
  rule_publish: /^Publish project work rules/,
  rule_propose: /^Propose work rules/,
  test_sync: /^Manage and sync test cases/,
};
const PRESET = {
  id: "p1",
  name: "Docs writer",
  description: "Writes documents",
  scopes: ["read", "verify"],
  defaultExpiryDays: 30,
  version: 3,
  hasSensitiveScopes: true,
};

/** The page with a session chosen, with every kind of permission to choose from. */
async function session(change: (props: Record<string, unknown>) => Record<string, unknown> = () => ({})): Promise<PageData> {
  const page = await sample("grants-session");
  return { ...page, props: { ...page.props, scopes: SCOPES, providedPresets: PROVIDED, ...change(page.props) } };
}

/** The same page as the server shows it when it refuses a form. */
const refused = (page: PageData, extra: Record<string, unknown>): PageData => ({
  ...page,
  props: { ...page.props, formErrorDetail: "Some entries need a change.", ...extra },
});

const box = (form: HTMLElement, token: string) => within(form).getByRole<HTMLInputElement>("checkbox", { name: NAMES[token] });
const button = (within_: HTMLElement, name: string | RegExp) => within(within_).getByRole<HTMLButtonElement>("button", { name });
// the actions that take a session away are folded into the menu of its head
const danger = () => screen.getByRole("button", { name: "Danger zone" });

/** Opens a tab of a grant form: the session and its terms, or the permissions. */
const tab = async (user: Opened["user"], form: HTMLElement, name: "Session" | "Scopes") =>
  user.click(within(form).getByRole("tab", { name: new RegExp(`^${name}`) }));

test(
  "deleting a session asks again with the focus on Cancel, stays off until its name is typed, and sends the name and the page to come back to",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7700", async () => {
    const page = await session();
    const { sent, user } = await openPage(page);
    await user.click(danger());
    await user.click(await screen.findByRole("menuitem", { name: "Delete session…" }));
    const asked = await dialog(`Delete the session ${LABEL}?`);
    await waitFor(() => expect(document.activeElement).toBe(button(asked, "Cancel")));
    const submit = button(asked, "Delete session");
    const name = within(asked).getByRole("textbox", { name: "Type the name of the session to confirm" });
    expect(submit.disabled).toBe(true);
    await user.type(name, "Another name");
    expect(submit.disabled).toBe(true);
    await user.clear(name);
    // a Korean IME is composing: the name may not be final, so nothing is sent
    fireEvent.compositionStart(name);
    fireEvent.input(name, { target: { value: LABEL } });
    expect(fireEvent.keyDown(name, { key: "Enter", isComposing: true })).toBe(false);
    fireEvent.compositionEnd(name, { data: LABEL });
    expect(submit.disabled).toBe(false);
    await user.click(button(asked, "Cancel"));
    // the typed name would be lost, so the way back asks first
    await user.click(await screen.findByRole("button", { name: "Discard and close" }));
    // the item went with its menu, so the focus is back on the button that opened the menu
    await waitFor(() => expect(document.activeElement).toBe(danger()));
    expect(sent).toEqual([]);

    await user.click(danger());
    await user.click(await screen.findByRole("menuitem", { name: "Delete session…" }));
    const again = await dialog(`Delete the session ${LABEL}?`);
    await user.type(within(again).getByRole("textbox", { name: "Type the name of the session to confirm" }), LABEL);
    await user.click(button(again, "Delete session"));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toBe("/grants/session/delete");
    expect(sent[0]!.form).toMatchObject({ author: SESSION, sessionNo: "1", confirmName: LABEL, returnTo: page.props.returnTo });
  }),
);

test(
  "the permission editor leads to the revocation of its project, and Cancel there gives the focus back to the editor button",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10546", async () => {
    const { sent, user } = await openPage(await session());
    const edit = await editPermissions(user, PROJECT);
    const editor = await dialog("Edit project permissions");
    await waitFor(() => expect(editor.contains(document.activeElement)).toBe(true));
    await user.click(button(editor, "Revoke all permissions on this project…"));
    const asked = await dialog(`Revoke the permissions of ${LABEL} on ${PROJECT}?`);
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    await waitFor(() => expect(document.activeElement).toBe(button(asked, "Cancel")));
    await user.click(button(asked, "Cancel"));
    await waitFor(() => expect(document.activeElement).toBe(edit));
    expect(sent).toEqual([]);
  }),
);

test("an editor with an unsaved change asks before the revocation takes its place", veridgerCase("PG_LEDGER_MCP-TC-INT-10547", async () => {
  const { user } = await openPage(await session());
  await editPermissions(user, PROJECT);
  const editor = await dialog("Edit project permissions");
  await tab(user, editor, "Scopes");
  await user.click(box(editor, "verify"));
  await tab(user, editor, "Session");
  await user.click(button(editor, "Revoke all permissions on this project…"));
  expect(screen.queryByRole("dialog", { name: /^Revoke the permissions of/ })).toBeNull();
  expect(screen.getByRole("alertdialog")).toBeTruthy();
}));

test(
  "the author preset clears verify, rule_publish and rule_propose and keeps reading and the writing permissions",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9747", async () => {
    const { user } = await openPage(await session());
    await user.click(screen.getByRole("button", { name: "Give permission" }));
    const form = await dialog("Grant session access");
    await tab(user, form, "Scopes");
    await user.click(button(form, "Select all"));
    for (const token of ["verify", "rule_publish", "rule_propose"]) expect(box(form, token).checked).toBe(true);
    await user.click(button(form, /^Author/));
    for (const token of ["verify", "rule_publish", "rule_propose"]) expect(box(form, token).checked).toBe(false);
    for (const token of ["read", "issue_create", "task_update"]) expect(box(form, token).checked).toBe(true);
  }),
);

test(
  "the permission editor says that a changed expiry or note is not saved yet, and that nothing changed once it is typed back",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9749", async () => {
    const { user } = await openPage(await session());
    await editPermissions(user, PROJECT);
    const editor = await dialog("Edit project permissions");
    const status = () => within(editor).getAllByRole("status").at(-1)!.textContent;
    const note = within(editor).getByRole("textbox", { name: "Note" });
    const stored = (note as HTMLInputElement).value;
    expect(status()).toBe("No changes");
    await user.clear(note);
    await user.type(note, "until the release");
    expect(status()).toBe("Pending: expiry or note");
    await user.clear(note);
    await user.type(note, stored);
    expect(status()).toBe("No changes");
    fireEvent.change(within(editor).getByLabelText("Expires (empty: never)"), { target: { value: "2030-01-01T00:00" } });
    expect(status()).toBe("Pending: expiry or note");
    await user.click(button(editor, "Never"));
    expect(status()).toBe("No changes");
    expect(within(editor).queryByRole("button", { name: "Undo" })).toBeNull();
  }),
);

test(
  "the permission editor sends back which grants of its project it was opened from, for whichever project is opened",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10075", async () => {
    const page = await session((props) => {
      const detail = props.sessionDetail as { card: { projects: object[] } };
      const second = { ...detail.card.projects[0], project: "HANDBOOK", grantIds: "9,10" };
      return { sessionDetail: { ...detail, card: { ...detail.card, projects: [detail.card.projects[0], second] } } };
    });
    const { sent, user } = await openPage(page);
    for (const project of [PROJECT, "사내 업무 안내서"]) {
      await editPermissions(user, project);
      await user.click(button(await dialog("Edit project permissions"), "Save changes"));
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    }
    expect(sent.map((one) => [one.url, one.form.project, one.form.shownGrants])).toEqual([
      ["/grants/sync", "STUDIO", "1,2,3,4"],
      ["/grants/sync", "HANDBOOK", "9,10"],
    ]);
  }),
);

test(
  "a dialog sends back what the page showed of its row: the name of a session, the values of an OAuth client and the version of a code",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10139", async () => {
    const page = await session();
    const shownAlias = (page.props.sessionDetail as { shownAlias: string }).shownAlias;
    let opened = await openPage(page);
    await opened.user.click(screen.getByRole("button", { name: "Edit alias" }));
    await opened.user.click(button(await dialog("Edit alias"), "Save"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await opened.user.click(screen.getByRole("button", { name: "Add project" }));
    await opened.user.click(button(await dialog("Add project permissions"), "Grant permissions"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await opened.user.click(screen.getByRole("button", { name: "Give permission" }));
    await opened.user.click(button(await dialog("Grant session access"), "Grant permissions"));
    await waitFor(() => expect(opened.sent).toHaveLength(3));
    expect(opened.sent.map((one) => one.form.shownAlias)).toEqual([shownAlias, shownAlias, page.props.noAliasShown]);
    await settled();

    const clients = await sample("oauth-clients");
    opened = await openPage(clients);
    const manual = screen.getByRole("row", { name: /원격 도우미/ });
    await opened.user.click(within(manual).getByRole("button", { name: "More actions" }));
    await opened.user.click(await screen.findByRole("menuitem", { name: "Edit…" }));
    await opened.user.click(button(await dialog("Edit client"), "Save changes"));
    await waitFor(() => expect(opened.sent).toHaveLength(1));
    expect(opened.sent[0]!.form.shown).toBe((clients.props.clientShown as Record<string, string>)["oc_f2bdab331650344c6a0389b8"]);

    const codes = await sample("codes");
    const code = (codes.props.codes as { group: string; code: string; nameKo: string; state: string }[]).find(
      (one) => one.state === "ACTIVE",
    )!;
    const versions = { ...(codes.props.codeVersions as Record<string, number>), [`${code.group}/${code.code}`]: 7 };
    opened = await openPage(codes, { props: { codes: [code], codeVersions: versions, groups: [code.group] } });
    const act = async (name: string) => {
      await opened.user.click(
        within(screen.getByRole("row", { name: new RegExp(code.nameKo) })).getByRole("button", { name: "More actions" }),
      );
      await opened.user.click(await screen.findByRole("menuitem", { name }));
    };
    await act("Edit");
    const editor = await dialog("Edit common code");
    expect((within(editor).getByRole("textbox", { name: "Code" }) as HTMLInputElement).readOnly).toBe(true);
    await opened.user.click(button(editor, "Save"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await act("Deactivate");
    await opened.user.click(button(await dialog("Deactivate common code"), "Deactivate"));
    await waitFor(() => expect(opened.sent).toHaveLength(2));
    expect(opened.sent.map((one) => one.form.version)).toEqual(["7", "7"]);
  }),
);

test(
  "a refused addition of a project stays the dialog of its session, and closing it asks before what was typed is lost",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10246", async () => {
    const page = await session();
    const { sent, answer, user } = await openPage(page);
    answer(() => ({
      status: 400,
      page: refused(page, { fieldErrors: { authorScopes: "Choose a permission." }, authorGrantForm: { author: SESSION } }),
    }));
    await user.click(screen.getByRole("button", { name: "Add project" }));
    const form = await dialog("Add project permissions");
    await user.type(within(form).getByRole("textbox", { name: "Note" }), "typed note");
    await user.click(button(form, "Grant permissions"));
    await within(form).findByText("Choose a permission.");
    await settled();
    expect(sent[0]!.form.author).toBe(SESSION);
    expect(within(form).getByText(LABEL)).toBeTruthy();
    expect(within(form).queryByRole("textbox", { name: "Session ID" })).toBeNull();
    expect(within(form).queryByRole("combobox", { name: "Host" })).toBeNull();
    await user.click(button(form, "Close"));
    expect(screen.getByRole("alertdialog")).toBeTruthy();
  }),
);

test(
  "a form that is being sent cannot be sent a second time, and can be again once it has been answered",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10247", async () => {
    const page = await session();
    const { sent, answer, user } = await openPage(page);
    let release = () => {};
    answer(
      () =>
        new Promise((resolve) => (release = () => resolve({ status: 400, page: refused(page, { fieldErrors: { alias: "Too long." } }) }))),
    );
    await user.click(screen.getByRole("button", { name: "Edit alias" }));
    const form = await dialog("Edit alias");
    const save = button(form, "Save");
    await user.click(save);
    await waitFor(() => expect(save.disabled).toBe(true));
    expect(save.getAttribute("aria-busy")).toBe("true");
    await user.click(save);
    expect(sent).toHaveLength(1);
    release();
    await waitFor(() => expect(save.disabled).toBe(false));
  }),
);

test(
  "a refused alias keeps what was typed and moves the focus to it with the sentence of its error",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10548", async () => {
    const page = await session();
    const { answer, user } = await openPage(page);
    answer(() => ({ status: 400, page: refused(page, { fieldErrors: { alias: "Too long." } }) }));
    await user.click(screen.getByRole("button", { name: "Edit alias" }));
    const form = await dialog("Edit alias");
    const input = within(form).getByRole("textbox", { name: "Session alias" });
    await user.clear(input);
    await user.type(input, "typed");
    await user.click(button(form, "Save"));
    await waitFor(() => expect(document.activeElement).toBe(input));
    expect((input as HTMLInputElement).value).toBe("typed");
    expect(input.getAttribute("aria-invalid")).toBe("true");
    expect(document.getElementById(input.getAttribute("aria-describedby")!.split(" ")[0]!)!.textContent).toBe("Too long.");
  }),
);

test(
  "a new session is typed in with its host, and a pasted host and ID fills both inputs",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10549", async () => {
    const { sent, user } = await openPage(await session());
    await user.click(screen.getByRole("button", { name: "Give permission" }));
    const form = await dialog("Grant session access");
    const id = within(form).getByRole("textbox", { name: "Session ID" });
    await user.click(id);
    await user.paste("claude:abc-123");
    expect((id as HTMLInputElement).value).toBe("abc-123");
    expect((within(form).getByRole("combobox", { name: "Host" }) as HTMLSelectElement).value).toBe("claude");
    await user.selectOptions(within(form).getByRole("combobox", { name: "Host" }), "custom");
    await user.type(within(form).getByRole("textbox", { name: "Custom host" }), "myhost");
    await user.click(button(form, "+30d"));
    await tab(user, form, "Scopes");
    await user.click(box(form, "read"));
    await user.click(button(form, "Grant permissions"));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toBe("/grants/author");
    expect(sent[0]!.form).toMatchObject({ host: "custom", customHost: "myhost", sessionId: "abc-123", scopes: "read", project: "STUDIO" });
    expect(sent[0]!.form.expiresAt).toMatch(/^\d{4}-\d{2}-\d{2}T/);
  }),
);

test("revoking everything of a session sends its author and no project", veridgerCase("PG_LEDGER_MCP-TC-INT-10550", async () => {
  const { sent, user } = await openPage(await session());
  await user.click(danger());
  await user.click(await screen.findByRole("menuitem", { name: "Revoke all permissions…" }));
  await user.click(button(await dialog(`Revoke all permissions of ${LABEL}?`), "Revoke all permissions"));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).toBe("/grants/revoke");
  expect(sent[0]!.form).toMatchObject({ author: SESSION, project: "" });
}));

test(
  "a saved preset fills the choice and the expiry, and the choice can be saved as a preset without losing what was typed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10551", async () => {
    const { sent, user } = await openPage(await session(() => ({ presets: [PRESET] })));
    await user.click(screen.getByRole("button", { name: "Add project" }));
    const form = await dialog("Add project permissions");
    await tab(user, form, "Scopes");
    // the saved presets are one choice, however many there are
    await user.selectOptions(within(form).getByRole("combobox", { name: "Saved presets" }), "p1");
    expect(box(form, "verify").checked).toBe(true);
    expect(within(form).getByText('Applied preset "Docs writer".')).toBeTruthy();
    await tab(user, form, "Session");
    // the expiry is picked in the time of the browser
    expect((within(form).getByLabelText("Expires (empty: never)") as HTMLInputElement).value, "the preset fills the expiry too").not.toBe(
      "",
    );
    await tab(user, form, "Scopes");
    await user.click(button(form, "Help for Verify"));
    await user.click(button(form, "Save current selection as preset"));
    const preset = await dialog("New permission preset");
    await user.type(within(preset).getByRole("textbox", { name: "Preset name" }), "Saved one");
    await user.click(button(preset, "Save preset"));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toBe("/grants/presets");
    expect(sent[0]!.form).toMatchObject({ name: "Saved one", scopes: ["read", "verify"] });
    const back = await dialog("Add project permissions");
    expect(box(back, "verify").checked).toBe(true);
  }),
);

test("a saved preset is edited with its version and deleted after a question", veridgerCase("PG_LEDGER_MCP-TC-INT-10552", async () => {
  const { sent, user } = await openPage(await session(() => ({ presets: [PRESET] })));
  await user.click(screen.getByRole("button", { name: "Presets (1)" }));
  const list = await dialog("Permission presets");
  await user.click(button(list, "Edit: Docs writer"));
  await user.click(button(await dialog("Edit permission preset"), "Save changes"));
  await waitFor(() => expect(sent).toHaveLength(1));
  await user.click(button(await dialog("Permission presets"), "Delete: Docs writer"));
  await user.click(button(await dialog("Delete permission preset?"), "Delete preset"));
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent.map((one) => [one.url, one.form.presetId, one.form.version])).toEqual([
    ["/grants/presets/edit", "p1", "3"],
    ["/grants/presets/delete", "p1", "3"],
  ]);
}));

test(
  "the permissions that narrow the list are chosen in a dialog and go into the address",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10553", async () => {
    const { sent, user } = await openPage(await session());
    await user.click(screen.getByRole("button", { name: /^Permission/ }));
    const form = await dialog("Permission filter");
    await user.click(within(form).getByRole("checkbox", { name: "Verify" }));
    await user.click(button(form, "Apply"));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.method).toBe("GET");
    expect(sent[0]!.url).toContain("scope=verify");
  }),
);

/** Opens the editor of the permissions on a project from its row; gives the button of the row that has the focus again later. */
async function editPermissions(user: Opened["user"], project: string): Promise<HTMLElement> {
  const row = screen
    .getAllByRole("button", { name: new RegExp(project) })
    .find((one) => one.getAttribute("aria-haspopup") === "dialog")!
    .closest("tr, li") as HTMLElement;
  // the only action of a row stands as its own button; the button that opened the editor gets the focus back
  const opener = within(row).queryByRole("button", { name: "Edit" }) ?? within(row).getByRole("button", { name: "More actions" });
  await takeAction(user, row, "Edit");
  return opener;
}

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  test(
    "a list without sessions says how to begin, and one without a match offers to reset the filters",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10554", async () => {
      await openPage("grants", { device, props: { rows: [], sessionTotal: 0, matchingCount: 0 } });
      expect(screen.getByText("No session has permissions yet.")).toBeTruthy();
      await openPage("grants", { device, props: { rows: [], matchingCount: 0 } });
      expect(screen.getByText("No session matches the filters.")).toBeTruthy();
    }),
  );

  test(
    "the chosen session shows what it holds, with the actions that take it away folded",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10555", async () => {
      const { user } = await openPage(await session(), { device });
      expect(danger().getAttribute("aria-expanded")).toBe("false");
      expect(screen.queryByRole("menuitem", { name: "Delete session…" })).toBeNull();
      const shown = await openRow(user, new RegExp(PROJECT));
      expect(within(shown).getByRole("button", { name: `Edit the permissions on ${PROJECT}` })).toBeTruthy();
    }),
  );
});

test(
  "on a phone the link back to the list keeps the narrowing and leaves the focus on the row of the session",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10556", async () => {
    const page = await session(() => ({ listHref: "/grants?host=claude&limit=50" }));
    const list = await sample("grants");
    const rows = list.props.rows as { author: string }[];
    const chosen = { ...rows[0]!, author: SESSION, alias: LABEL, label: LABEL, href: `/grants?session=${SESSION}&limit=50` };
    const { sent, answer, user } = await openPage(page, { device: "phone" });
    answer(() => ({ page: { ...list, props: { ...list.props, rows: [chosen, ...rows] } } }));
    await user.click(screen.getByRole("link", { name: "Sessions" }));
    await waitFor(() => expect(sent[0]!.url).toContain("host=claude"));
    await waitFor(() => expect(document.activeElement?.textContent).toContain(LABEL));
  }),
);
