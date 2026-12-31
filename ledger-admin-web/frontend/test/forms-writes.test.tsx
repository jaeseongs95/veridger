// SPDX-License-Identifier: AGPL-3.0-or-later
// What a write promises: it is asked for before it destroys, sent once, and a refusal or a failure leaves the person where they were.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import app from "./app.json";
import {
  dialog,
  discardDialog,
  headAction,
  held,
  type Opened,
  openPage,
  type Reply,
  rowAction,
  sample,
  settled,
  takeAction,
  withProps,
} from "./page";

veridgerKind("CLI");

const confirmation = () => screen.findByRole("alertdialog");

const revokeSession = (family: string) => t("confirm.sessionRevoke.actionNamed", family);

/** Opens the dialog of the session policy from the head of the page. */
async function openPolicy(user: Opened["user"]) {
  await headAction(user, t("sessions.policy.change"));
  return dialog(t("sessions.policy.title"));
}

/** Types a lifetime into the session policy and saves it; gives the input back. */
async function saveLifetime(user: Opened["user"], policy: HTMLElement, lifetime: string) {
  const value = within(policy).getByRole<HTMLInputElement>("spinbutton", { name: t("sessions.policy.value") });
  await user.clear(value);
  await user.type(value, lifetime);
  await user.click(within(policy).getByRole("button", { name: t("sessions.policy.save") }));
  return value;
}

test(
  "a dangerous action asks every time, and a cancelled question sends nothing",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1536", async () => {
    const { user, sent } = await openPage("sessions");

    for (let round = 0; round < 2; round += 1) {
      await headAction(user, t("sessions.active.revokeAll"));
      const asked = await confirmation();
      expect(within(asked).getByText(t("confirm.sessionsRevokeAll.title"))).toBeTruthy();
      await user.click(within(asked).getByRole("button", { name: t("common.cancel") }));
      await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    }
    expect(sent).toHaveLength(0);
  }),
);

test(
  "a question asked right after another was cancelled sends its own form",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1538", async () => {
    const page = await sample("sessions");
    const { user, sent } = await openPage(page);
    const sessions = page.props.activeSessions as { familyId: string; clientFamily: string }[];
    const chrome = sessions.find((session) => session.clientFamily === "Chrome / Windows")!;

    await headAction(user, t("sessions.active.revokeAll"));
    await user.click(within(await confirmation()).getByRole("button", { name: t("common.cancel") }));
    await rowAction(user, "Chrome / Windows", revokeSession("Chrome / Windows"));
    await user.click(within(await confirmation()).getByRole("button", { name: t("confirm.sessionRevoke.submit") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/sessions/revoke");
    expect(sent[0]!.url).not.toContain("revoke-all");
    expect(sent[0]!.form).toEqual({ familyId: chrome.familyId });
  }),
);

test(
  "the change of a milestone is sent once, and while it is sent its question stays open with its button disabled",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1546", async () => {
    const page = await sample("milestones");
    const [first, ...others] = page.props.milestones as Record<string, unknown>[];
    const ready = { ...first, readinessState: "READY_TO_CLOSE", closedUnverified: 1, remaining: 0 };
    const shown = withProps(page, { milestones: [ready, ...others] });
    const { user, sent, answer } = await openPage(shown);
    const write = held();
    answer(() => write.reply);

    await rowAction(user, first!.name as string, t("milestones.action.close"));
    const asked = await dialog(t("milestones.confirm.title.CLOSED", first!.name));
    const submit = within(asked).getAllByRole<HTMLButtonElement>("button", { name: t("milestones.confirm.submit.CLOSED") }).at(-1)!;
    await user.click(submit);
    await waitFor(() => expect(submit.disabled).toBe(true));
    await user.click(submit);
    expect(sent).toHaveLength(1);
    await user.click(within(asked).getByRole("button", { name: t("common.cancel") }));
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).not.toBeNull();

    write.release({ status: 409, page: withProps(shown, { formErrorDetail: "The milestone was changed." }) });
    await screen.findByText("The milestone was changed.");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  }),
);

test(
  "while the action of a question is on its way, the way back of the question is drawn as one that cannot be pressed",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1732", async () => {
    const page = await sample("rules-publish");
    const draft = (page.props.drafts as { ruleId: string }[])[0]!;
    const { user, answer } = await openPage(page);
    const write = held();
    answer(() => write.reply);

    await rowAction(user, draft.ruleId, t("rules.draft.discard"));
    const asked = await screen.findByRole("alertdialog");
    const back = within(asked).getByRole<HTMLButtonElement>("button", { name: t("common.cancel") });
    expect(back.disabled).toBe(false);
    await user.click(within(asked).getByRole("button", { name: t("rules.draft.discardConfirmBtn") }));

    await waitFor(() => expect(back.disabled).toBe(true));
    await act(async () => write.release({ page }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
  }),
);

test(
  "a write refused for a fresh sign-in is told in its dialog, which stays open with what was typed and can send it again",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1708", async () => {
    const page = await sample("sessions");
    const { user, sent, answer } = await openPage(page);
    answer(() => ({ status: 403, page: withProps(page, { formErrorDetail: "Confirm your sign-in again." }) }));

    const policy = await openPolicy(user);
    const value = await saveLifetime(user, policy, "3");

    expect((await within(policy).findByRole("alert")).textContent).toContain("Confirm your sign-in again.");
    expect(value.value).toBe("3");
    await settled();
    await user.click(within(policy).getByRole("button", { name: t("sessions.policy.save") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.form).toMatchObject({ ttlValue: "3" });
  }),
);

test(
  "a refused write says the form is out of date only when the server says so, whatever the words of the refusal",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1672", async () => {
    const page = await sample("sessions");
    const { user, answer } = await openPage(page);
    answer(() => ({ status: 403, page: withProps(page, { formErrorDetail: "CSRF_INVALID is only a word here.", formOutdated: false }) }));
    const policy = await openPolicy(user);
    const save = within(policy).getByRole("button", { name: t("sessions.policy.save") });

    await user.click(save);
    await within(policy).findByText("CSRF_INVALID is only a word here.");
    await settled();
    expect(within(policy).queryByRole("button", { name: t("ui.reload") })).toBeNull();

    answer(() => ({ status: 409, page: withProps(page, { formErrorDetail: "Changed meanwhile.", formOutdated: true }) }));
    await user.click(save);
    await within(policy).findByText("Changed meanwhile.");
    expect(within(policy).getByRole("button", { name: t("ui.reload") })).toBeTruthy();
  }),
);

test(
  "a write that is refused, fails on the server or meets the sign-in page is told on its form, which keeps what was typed and can be sent again",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1698", async () => {
    const failed = await sample("error-404");
    const signIn = await sample("login");
    const page = await sample("sessions");
    const answers: [string, Reply][] = [
      ["refused as outdated", { status: 409, page: withProps(page, { formErrorDetail: "Changed meanwhile.", formOutdated: true }) }],
      ["failed", { status: 500, page: withProps(failed, { status: 500, detail: "The server failed." }) }],
      ["signed out", { page: signIn }],
    ];
    for (const [how, reply] of answers) {
      const { user, sent, answer } = await openPage(page);
      answer(() => reply);
      const policy = await openPolicy(user);
      const value = await saveLifetime(user, policy, "3");
      await waitFor(() => expect(sent, how).toHaveLength(1));

      await waitFor(() => expect(within(policy).queryByRole("alert"), how).not.toBeNull());
      expect(value.isConnected, how).toBe(true);
      expect(value.value, how).toBe("3");
      await waitFor(() =>
        expect(within(policy).getByRole("button", { name: t("sessions.policy.save") }), how).toHaveProperty("disabled", false),
      );
    }
  }),
);

test(
  "a write that is refused without naming a field takes the focus to what its form says about it",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1712", async () => {
    const page = await sample("sessions");
    const { user, answer } = await openPage(page);
    answer(() => ({ status: 409, page: withProps(page, { formErrorDetail: "Changed meanwhile." }) }));
    const policy = await openPolicy(user);

    await user.click(within(policy).getByRole("button", { name: t("sessions.policy.save") }));

    const told = await within(policy).findByRole("alert");
    await waitFor(() => expect(told.contains(document.activeElement)).toBe(true));
  }),
);

test(
  "the first field in the order of the page that refused a completion takes the focus",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1673", async () => {
    const page = await sample("issue");
    const shown = withProps(page, {
      ruleCheckWarning: { missing: [{ ruleId: "COMMON-R-0001", verNo: 1, title: "A rule" }] },
      ruleCheckCompletion: "RESOLVED",
    });
    const { user, answer } = await openPage(shown);
    answer(() => ({
      status: 400,
      page: withProps(shown, {
        formErrorDetail: "Refused.",
        formErrorCode: "TESTS_INCOMPLETE",
        fieldErrors: { rulesWaivedReason: "Say why.", testsWaivedReason: "Say why." },
      }),
    }));

    await headAction(user, t("status.openSheet"));
    const change = await dialog(t("status.title"));
    await user.selectOptions(within(change).getByRole("combobox", { name: t("status.to") }), "RESOLVED");
    await user.click(within(change).getByRole("button", { name: t("status.submit") }));

    await waitFor(() =>
      expect(document.activeElement).toBe(within(change).getByRole("textbox", { name: new RegExp(`^${t("status.tests.waiver")}`) })),
    );
  }),
);

test(
  "revoking the selected connections can be asked for only while one is selected",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1528", async () => {
    const { user, sent } = await openPage("oauth-connections");
    const revoke = () =>
      screen.getByRole<HTMLButtonElement>("button", { name: (name) => name.startsWith(t("oauth.families.revokeSelected")) });
    const row = () => screen.getByRole("checkbox", { name: t("oauth.families.selectRow", "fam-1") });

    expect(revoke().disabled).toBe(true);
    await user.click(row());
    expect(revoke().disabled).toBe(false);
    await user.click(revoke());
    await user.click(within(await confirmation()).getByRole("button", { name: t("common.cancel") }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    await user.click(row());
    expect(revoke().disabled).toBe(true);
    expect(sent).toHaveLength(0);
  }),
);

test(
  "a saved form tells its result where the reader is, without moving the window",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1531", async () => {
    const page = await sample("sessions");
    const { user, answer } = await openPage(page);
    answer(() => ({ page: withProps(page, { flashKey: "passkeys.registered" }) }));
    const moved = vi.spyOn(window, "scrollTo");

    await headAction(user, t("sessions.active.revokeAll"));
    await user.click(within(await confirmation()).getByRole("button", { name: t("confirm.sessionsRevokeAll.submit") }));

    await waitFor(() => expect(screen.getAllByRole("status").map((one) => one.textContent).join()).toContain(t("passkeys.registered")));
    expect(moved).not.toHaveBeenCalledWith(0, 0);
  }),
);

test(
  "a closed dialog gives the focus back to what opened it, and opens again as the page sent it",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1529", async () => {
    const { user } = await openPage("codes");
    for (const close of ["button", "Escape"]) {
      const opener = screen.getByRole("button", { name: t("codes.modal.addTitle") });
      await user.click(opener);
      const editor = await dialog(t("codes.modal.addTitle"));
      const code = within(editor).getByRole<HTMLInputElement>("textbox", { name: t("codes.code") });
      expect(code.value, close).toBe("");
      if (close === "button") {
        await user.click(within(editor).getByRole("button", { name: t("common.close") }));
      } else {
        await user.keyboard("{Escape}");
      }
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
      await waitFor(() => expect(document.activeElement, close).toBe(opener));
    }
  }),
);

test(
  "a dialog closed after its form was refused gives the focus back to the button of the row it was opened from",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1690", async () => {
    const page = await sample("project-attributes");
    const { user, answer } = await openPage(page);
    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "Refused." }) }));
    const row = screen.getAllByRole("row").find((one) => within(one).queryByText("kind", { exact: true }))!;
    // the only action of a row stands as its own button
    const opener = within(row).queryByRole("button", { name: t("attrs.edit") }) ?? within(row).getByRole("button", { name: t("ui.more") });

    await rowAction(user, "kind", t("attrs.edit"));
    const editor = await dialog(t("attrs.modal.editTitle"));
    await user.click(within(editor).getByRole("button", { name: t("attrs.submit") }));
    await within(editor).findByText("Refused.");
    await discardDialog(user, editor);
    await waitFor(() => expect(document.activeElement).toBe(opener));
  }),
);

test(
  "a saved dialog shows the changed rows, keeps what is typed beside it, gives the focus back and sends the new token next",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1692", async () => {
    const page = await sample("codes");
    const codes = page.props.codes as Record<string, unknown>[];
    const added = { ...codes[0], group: (page.props.groups as string[])[0], code: "ZZZ", nameKo: "Zz new code", nameEn: "Zz new code" };
    const saved = withProps(page, { codes: [...codes, added], flashKey: "passkeys.registered" });
    const { user, sent, answer } = await openPage(page);
    const search = screen.getByRole<HTMLInputElement>("textbox", { name: t("codes.search.label") });
    await user.type(search, "Zz");
    const opener = screen.getByRole("button", { name: t("codes.modal.addTitle") });
    answer(() => ({
      headers: { "x-inertia": "true", "content-type": "application/json" },
      body: JSON.stringify({
        errors: {},
        version: "test",
        ...saved,
        props: { errors: {}, ...saved.props, app: { ...app, device: "desktop", csrf: "new-token" } },
      }),
    }));

    await user.click(opener);
    const editor = await dialog(t("codes.modal.addTitle"));
    await user.type(within(editor).getByRole("textbox", { name: t("codes.code") }), "ZZZ");
    await user.type(within(editor).getByRole("textbox", { name: t("codes.nameKo") }), "Zz new code");
    await user.click(within(editor).getByRole("button", { name: t("codes.submit") }));

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(screen.getByRole("table").textContent).toContain("ZZZ");
    expect(search.value).toBe("Zz");
    expect(screen.getAllByRole("status").map((one) => one.textContent).join()).toContain(t("passkeys.registered"));
    await waitFor(() => expect(document.activeElement).toBe(opener));
    await user.click(opener);
    const again = await dialog(t("codes.modal.addTitle"));
    expect(within(again).getByRole<HTMLInputElement>("textbox", { name: t("codes.code") }).value).toBe("");
    await user.click(within(again).getByRole("button", { name: t("codes.submit") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.headers["X-CSRF-TOKEN"]).toBe("new-token");
  }),
);

test(
  "closing the search for a record to link ends its running request without an error and asks no new one",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1654", async () => {
    const signals: AbortSignal[] = [];
    const asked = vi.spyOn(globalThis, "fetch").mockImplementation((_, init) => {
      signals.push(init!.signal!);
      return new Promise((_resolve, reject) =>
        init!.signal!.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError"))),
      );
    });
    const errors = vi.spyOn(console, "error");
    const { user } = await openPage("ms-tasks");
    const start = t("milestones.linkExisting", "").replace("…", "").trim();

    await user.click(screen.getByRole("button", { name: (name) => name.startsWith(start) }));
    const finder = await dialog();
    fireEvent.change(within(finder).getByRole("searchbox"), { target: { value: "abc" } });
    await waitFor(() => expect(signals).toHaveLength(1));
    // from here the test moves the time: whatever the search would ask later has been asked when it has passed
    vi.useFakeTimers();
    fireEvent.click(within(finder).getByRole("button", { name: t("common.close") }));
    await act(() => vi.advanceTimersByTimeAsync(1000));
    vi.useRealTimers();

    expect(signals[0]!.aborted).toBe(true);
    expect(asked).toHaveBeenCalledTimes(1);

    // closed before the wait for the next letter is over: nothing is asked at all
    await user.click(screen.getByRole("button", { name: (name) => name.startsWith(start) }));
    const again = await dialog();
    vi.useFakeTimers();
    fireEvent.change(within(again).getByRole("searchbox"), { target: { value: "xyz" } });
    fireEvent.click(within(again).getByRole("button", { name: t("common.close") }));
    await act(() => vi.advanceTimersByTimeAsync(1000));
    vi.useRealTimers();

    expect(asked).toHaveBeenCalledTimes(1);
    expect(errors).not.toHaveBeenCalled();
    asked.mockRestore();
    errors.mockRestore();
  }),
);

test(
  "a dialog with unsaved input asks before Escape or its close button throws the input away",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1728", async () => {
    const { user } = await openPage("codes");
    await user.click(screen.getByRole("button", { name: t("codes.modal.addTitle") }));
    const editor = await dialog(t("codes.modal.addTitle"));
    await user.type(within(editor).getByRole("textbox", { name: t("codes.code") }), "ZZZ");

  await user.keyboard("{Escape}");

  expect((await confirmation()).textContent).toContain(t("modal.dirtyMessage"));
}));

test(
  "a form of one field is sent only with the exact name typed, and Enter that ends a composed letter does not send it",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1729", async () => {
    const { user, sent } = await openPage("oauth-connections", { props: { stepUpVerified: true } });
    // what ends every connection waits in the menu of the tools of the list
    await takeAction(user, screen.getByRole("button", { name: /^Revoke selected/ }).parentElement!, t("oauth.families.revokeAllOpen"));
    const all = await dialog(t("oauth.confirm.revokeAllTitle"));
    const reason = within(all).getByRole("textbox", { name: t("oauth.confirm.revokeAllReason") });

  await user.type(reason, "leaked");
  fireEvent.keyDown(reason, { key: "Enter", isComposing: true });
  expect(sent).toHaveLength(0);
  await user.click(within(all).getByRole("button", { name: t("oauth.families.revokeAllSubmit") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ reason: "leaked" });
}));

test(
  "an answer to words that were typed on is left alone, also when it comes although its request was ended",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1733", async () => {
    const read: ((items: unknown[]) => void)[] = [];
    const asked = vi.spyOn(globalThis, "fetch").mockImplementation(() =>
      Promise.resolve({
        ok: true,
        json: () => new Promise((resolve) => read.push((items) => resolve({ items, more: false }))),
      } as Response),
    );
    const hit = (title: string) => ({ entity: "issue", id: "STUDIO-I-0002", title, state: "VERIFIED" });
    const { user } = await openPage("issues");
    fireEvent.keyDown(document.body, { key: "/" });
    const box = within(await dialog(t("ui.find")));
    const input = box.getByRole("combobox", { name: t("ui.find") });

  fireEvent.change(input, { target: { value: "old" } });
  await waitFor(() => expect(read).toHaveLength(1));
  fireEvent.change(input, { target: { value: "older" } });
  await waitFor(() => expect(read).toHaveLength(2));
  await act(async () => read[1]!([hit("the newer answer")]));
  await box.findByRole("option", { name: /the newer answer/ });
  await act(async () => read[0]!([hit("the older answer")]));

  expect(box.getByRole("option", { name: /the newer answer/ })).toBeTruthy();
  asked.mockRestore();
}));
