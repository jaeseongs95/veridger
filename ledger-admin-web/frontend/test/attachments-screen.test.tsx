// SPDX-License-Identifier: AGPL-3.0-or-later
// /attachments: the settings in use, the place of new uploads and the size limit of their file list.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("UNIT");

const HERE = "/var/lib/veridger/attachments";
const OTHER = "/srv/veridger/archive";

async function data(change: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("attachments");
  return { ...page, props: { ...page.props, storagePaths: [HERE, OTHER], ...change } };
}

const open = async (change: Record<string, unknown> = {}, options: Parameters<typeof openPage>[1] = {}) => openPage(await data(change), options);

/** The server answers every form with the page that now has `change`. */
async function answerWith(page: Opened, change: Record<string, unknown>, status = 200): Promise<void> {
  const next = await data(change);
  page.answer(() => ({ status, page: next }));
}

test("without attachments the page warns and offers the deliverables only, in English and in Korean", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8467", async () => {
  const bare = await sample("attachments");
  const none = { ...bare, props: { configured: false, errors: {} } };

  await openPage(structuredClone(none));
  expect(screen.getByRole("heading", { level: 1, name: "Attachments" })).toBeDefined();
  expect(screen.getByRole("link", { name: "View deliverables" }).getAttribute("href")).toBe("/deliverables");
  expect(screen.getAllByText(/Attachments are not configured on this installation/)).toHaveLength(1);
  for (const name of ["Current settings", "Storage location", "Upload limit", "Check"]) {
    expect(screen.queryByRole("heading", { name }), name).toBeNull();
  }

  await openPage(structuredClone(none), { app: { locale: "ko" } });
  expect(screen.getByRole("heading", { level: 1, name: "첨부" })).toBeDefined();
  expect(screen.getByRole("link", { name: "산출물 보기" })).toBeDefined();
  expect(screen.getByText(/이 설치에는 첨부가 설정되어 있지 않습니다/)).toBeDefined();
}));

test.each(["desktop", "tablet", "phone"] as const)("the page shows the storage in use, its forms and the commands of the server on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8468", async (device) => {
  await open({}, { device });
  expect(screen.getByRole("button", { name: `Copy: ${HERE}` })).toBeDefined();
  expect(screen.getByRole<HTMLSelectElement>("combobox", { name: "Prepared location" }).selectedOptions[0]!.textContent).toBe(`In use: ${HERE}`);
  expect(screen.getByRole("textbox", { name: "New location name" })).toBeDefined();
  expect(screen.getByRole<HTMLInputElement>("spinbutton", { name: "File list size limit (KiB)" }).value).toBe("256");
  expect(screen.getByText("ledger-server-tool attachments-check")).toBeDefined();
  expect(screen.getByText("ledger-server-tool attachments-check --purge-orphans")).toBeDefined();
}));

test("another prepared location is chosen and sent with the reading of the page, and its path is shown before", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8469", async () => {
  const page = await open();
  await answerWith(page, { storagePath: OTHER, storagePaths: [OTHER, HERE], storageMessage: "attachments.storage.saved", storageSaved: true, storageForm: "select" });

  await page.user.selectOptions(screen.getByRole("combobox", { name: "Prepared location" }), OTHER);
  expect(screen.getByText(OTHER, { selector: "code" })).toBeDefined();
  await page.user.click(screen.getByRole("button", { name: "Use this location" }));

  expect(page.sent.at(-1)).toMatchObject({ method: "POST", url: expect.stringMatching(/\/attachments\/storage$/), form: { directory: OTHER } });
  expect(page.sent.at(-1)!.form.shown).toBeTruthy();
  expect(screen.getByText("Saved the storage location for new uploads.")).toBeDefined();
}));

test("without another prepared location there is nothing to choose and a new one is still made by its name", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8470", async () => {
  const page = await open({ storagePaths: [HERE] });
  expect(screen.queryByRole("combobox", { name: "Prepared location" })).toBeNull();
  const name = screen.getByRole<HTMLInputElement>("textbox", { name: "New location name" });
  expect([name.required, name.maxLength, name.pattern]).toEqual([true, 63, "[a-z0-9][a-z0-9_\\-]{0,62}"]);
  expect(screen.getByText(`${HERE}/locations/`)).toBeDefined();
  await answerWith(page, { storagePaths: [`${HERE}/locations/archive`], storagePath: `${HERE}/locations/archive`, storageMessage: "attachments.storage.created", storageSaved: true, storageForm: "create" });

  await page.user.type(name, "archive");
  await page.user.click(screen.getByRole("button", { name: "Create and use" }));

  expect(page.sent.at(-1)).toMatchObject({ method: "POST", url: expect.stringMatching(/\/attachments\/storage\/new$/), form: { name: "archive" } });
  expect(screen.getByText(/Saved the new location\./)).toBeDefined();
}));

test.each([
  ["attachments.storage.invalid_name", "create", /Use a plain name of lower-case letters/],
  ["attachments.storage.not_empty", "create", /A folder of this name already exists/],
  ["attachments.storage.new.unavailable", "create", /The server cannot make a location of this name/],
  ["attachments.storage.unavailable", "select", /The server cannot use this location/],
  ["attachments.storage.not_allowed", "select", /Choose one of the prepared locations/],
])("the refusal %s is told in the block of the form that was sent and the value stays", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8471", async (message, form, sentence) => {
  await open({ storageMessage: message, storageSaved: false, storageForm: form, storageRejectedName: "Bad Name", storageRejectedPath: OTHER });
  const told = screen.getByText(sentence);
  const block = screen.getByRole("heading", { level: 3, name: form === "create" ? "Create a new location" : "Switch to a prepared location" }).parentElement!;
  expect(block.contains(told)).toBe(true);
  expect(screen.getByRole<HTMLInputElement>("textbox", { name: "New location name" }).value).toBe("Bad Name");
  expect(screen.getByRole<HTMLSelectElement>("combobox", { name: "Prepared location" }).value).toBe(OTHER);
}));

test("the answer to a choice stays when nothing is left to choose", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8472", async () => {
  await open({ storagePaths: [HERE], storageMessage: "attachments.storage.unchanged", storageSaved: true, storageForm: "select" });
  expect(screen.getByText("This location is already in use.")).toBeDefined();
}));

test("the limit is sent with the reading of the page and its range is told", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8473", async () => {
  const page = await open();
  const limit = screen.getByRole<HTMLInputElement>("spinbutton", { name: "File list size limit (KiB)" });
  expect([limit.min, limit.max, limit.required]).toEqual(["16", "10240", true]);
  expect(screen.getByText(/Allowed range: 16–10240 KiB\./)).toBeDefined();
  await answerWith(page, { manifestLimit: 64, uploadLimitSaved: true });

  await page.user.clear(limit);
  await page.user.type(limit, "64");
  await page.user.click(screen.getByRole("button", { name: "Save limit" }));

  expect(page.sent.at(-1)).toMatchObject({ method: "POST", url: expect.stringMatching(/\/attachments\/upload-limit$/), form: { manifestLimit: "64" } });
  expect(screen.getByText("The file list size limit was saved.")).toBeDefined();
}));

test("a refused limit is told and the value stays as typed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8474", async () => {
  await open({ uploadLimitSaved: false, rejectedManifestLimit: 10241 });
  expect(screen.getByText(/Enter a file list size limit from 16 to 10240 KiB\./)).toBeDefined();
  expect(screen.getByRole<HTMLInputElement>("spinbutton", { name: "File list size limit (KiB)" }).value).toBe("10241");
}));

test.each([
  ["Create and use", { textbox: "New location name", value: "mine" }],
  ["Save limit", { textbox: "File list size limit (KiB)", value: "400" }],
])("a form refused because the value changed meanwhile says so, offers the present content and keeps what was typed (%s)", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8475", async (button, typed) => {
  const page = await open();
  const changed = { storagePath: `${HERE}/locations/theirs`, manifestLimit: 300, formErrorDetail: "The content changed after you opened this page, so nothing was saved.", formOutdated: true };
  await answerWith(page, button === "Save limit" ? { ...changed, rejectedManifestLimit: 400 } : { ...changed, storageRejectedName: "mine" }, 409);
  const role = button === "Save limit" ? "spinbutton" : "textbox";
  await page.user.clear(screen.getByRole(role, { name: typed.textbox }));
  await page.user.type(screen.getByRole(role, { name: typed.textbox }), typed.value);

  await page.user.click(screen.getByRole("button", { name: button }));

  const alert = await screen.findByRole("alert");
  expect(alert.textContent).toContain("nothing was saved");
  expect(within(alert).getByRole("button", { name: "Load the present content" })).toBeDefined();
  expect(screen.getByRole<HTMLInputElement>(role, { name: typed.textbox }).value).toBe(typed.value);
}));
