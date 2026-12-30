// SPDX-License-Identifier: AGPL-3.0-or-later
// What a form comes back with is where the person is: the focus on the refused input, or on what says that it was saved.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { dialog, type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("INT");

const HERE = "/var/lib/veridger/attachments";
const OTHER = "/srv/veridger/archive";

async function data(change: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("attachments");
  return { ...page, props: { ...page.props, storagePaths: [HERE, OTHER], ...change } };
}

/** The alert that describes the input, as a screen reader tells it with the input. */
function describing(input: HTMLElement): string {
  return (input.getAttribute("aria-describedby") ?? "")
    .split(" ")
    .map((id) => document.getElementById(id)?.textContent ?? "")
    .join(" ");
}

async function refused(input: () => HTMLElement, sentence: RegExp): Promise<void> {
  await waitFor(() => expect(input().getAttribute("aria-invalid")).toBe("true"));
  expect(document.activeElement).toBe(input());
  expect(describing(input())).toMatch(sentence);
}

async function saved(sentence: RegExp): Promise<void> {
  const status = (await screen.findByText(sentence)).closest<HTMLElement>('[role="status"]');
  expect(status).not.toBeNull();
  expect(document.activeElement).toBe(status);
}

async function answerWith(page: Opened, change: Record<string, unknown>): Promise<void> {
  const next = await data(change);
  page.answer(() => ({ page: next }));
}

test.each(["desktop", "phone"] as const)(
  "a refused upload limit puts the focus on its input and the saved limit on its status (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7650", async (device) => {
    const page = await openPage(await data(), { device });
    const limit = () => screen.getByRole("spinbutton", { name: "File list size limit (KiB)" });
    await answerWith(page, { uploadLimitSaved: false, rejectedManifestLimit: 10241 });
    await page.user.click(screen.getByRole("button", { name: "Save limit" }));
    await refused(limit, /from 16 to 10240 KiB/);

    await answerWith(page, { uploadLimitSaved: true });
    await page.user.click(screen.getByRole("button", { name: "Save limit" }));
    await saved(/The file list size limit was saved\./);
  }),
);

test.each(["desktop", "phone"] as const)(
  "a refused name of a new location puts the focus on the name and the created location on its status (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7651", async (device) => {
    const page = await openPage(await data(), { device });
    const name = () => screen.getByRole("textbox", { name: "New location name" });
    await answerWith(page, { storageMessage: "attachments.storage.invalid_name", storageSaved: false, storageForm: "create", storageRejectedName: "Bad Name" });
    await page.user.type(name(), "Bad Name");
    await page.user.click(screen.getByRole("button", { name: "Create and use" }));
    await refused(name, /Use a plain name/);

    await answerWith(page, { storageMessage: "attachments.storage.created", storageSaved: true, storageForm: "create" });
    await page.user.clear(name());
    await page.user.type(name(), "archive");
    await page.user.click(screen.getByRole("button", { name: "Create and use" }));
    await saved(/Saved the new location\./);
  }),
);

test.each(["desktop", "phone"] as const)(
  "a refused choice of a prepared location puts the focus on the choice and the saved one on its status (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7652", async (device) => {
    const page = await openPage(await data(), { device });
    const choice = () => screen.getByRole("combobox", { name: "Prepared location" });
    await answerWith(page, { storageMessage: "attachments.storage.not_allowed", storageSaved: false, storageForm: "select", storageRejectedPath: OTHER });
    await page.user.click(screen.getByRole("button", { name: "Use this location" }));
    await refused(choice, /Choose one of the prepared locations/);

    await answerWith(page, { storageMessage: "attachments.storage.unchanged", storageSaved: true, storageForm: "select" });
    await page.user.click(screen.getByRole("button", { name: "Use this location" }));
    await saved(/already in use/);
  }),
);

test(
  "a refused session lifetime puts the focus on its input, marked invalid and described by its error",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7654", async () => {
    const sessions = await sample("sessions");
    const page = await openPage(sessions, { device: "phone" });
    const actions = screen.queryByRole("button", { name: "Set the expiry" });
    if (actions) {
      await page.user.click(actions);
    } else {
      await page.user.click(screen.getAllByRole("button", { name: "More actions" })[0]!);
      await page.user.click(await screen.findByRole("menuitem", { name: "Set the expiry" }));
    }
    const open = await dialog("Session expiration policy");
    page.answer(() => ({ status: 400, page: { ...sessions, props: { ...sessions.props, formErrorDetail: "Validation failed.", fieldErrors: { ttlValue: "Enter a longer time." } } } }));

    await page.user.click(within(open).getByRole("button", { name: "Save policy" }));

    await refused(() => within(open).getByRole("spinbutton", { name: "Duration" }), /Enter a longer time\./);
  }),
);
