// SPDX-License-Identifier: AGPL-3.0-or-later
// The actions of a dialog stand under what scrolls, so that they never lie over a control of the content, and still belong to their form.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { dialog, headAction, openPage, openRow } from "./page";

veridgerKind("UI");

/** The part of a dialog that scrolls. */
const scrolled = (element: Element) => element.closest(".overflow-y-auto");

test("the button that saves a form of a dialog stands outside of what scrolls and still sends that form, also by Enter", veridgerCase("PG_LEDGER_MCP-TC-UI-0180", async () => {
  const { user, sent } = await openPage("sessions");
  await headAction(user, t("sessions.policy.change"));
  const box = await dialog(t("sessions.policy.title"));
  const value = within(box).getByRole<HTMLInputElement>("spinbutton", { name: t("sessions.policy.value") });
  const save = within(box).getByRole<HTMLButtonElement>("button", { name: t("sessions.policy.save") });

  expect(scrolled(value)).not.toBeNull();
  expect(scrolled(save)).toBeNull();
  expect(scrolled(within(box).getByRole("button", { name: t("common.cancel") }))).toBeNull();
  expect(save.form).toBe(value.form);
  // the content comes before its actions in the order of the focus
  expect(value.compareDocumentPosition(save) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();

  await user.type(value, "{Enter}");
  await waitFor(() => expect(sent).toHaveLength(1));
}));

test("the actions of a dialog without a form of its own stand outside of what scrolls as well", veridgerCase("PG_LEDGER_MCP-TC-UI-0181", async () => {
  const { user } = await openPage("grants-session");
  await user.click(screen.getByRole("button", { name: /^Permission/ }));
  const filter = await dialog("Permission filter");
  expect(scrolled(within(filter).getAllByRole("checkbox")[0]!)).not.toBeNull();
  expect(scrolled(within(filter).getByRole("button", { name: t("ui.apply") }))).toBeNull();

  await openPage("grants-session");
  const project = await openRow(user, /스튜디오 편집기/);
  expect(scrolled(within(project).getByRole("button", { name: /^Edit the permissions on/ }))).toBeNull();
}));
