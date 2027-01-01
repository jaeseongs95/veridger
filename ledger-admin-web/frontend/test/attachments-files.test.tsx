// SPDX-License-Identifier: AGPL-3.0-or-later
// The files of an attachment: their details and the page that shows one of them.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { closeDialog, openPage, openRow, type PageData, sample } from "./page";

veridgerKind("UNIT");

type Files = Record<string, unknown>[];

async function panel(name: "attachment-details" | "attachment-view-md", change: Record<string, unknown> = {}, file: Record<string, unknown> | null = null): Promise<PageData> {
  const page = await sample(name);
  const attachment = page.props.attachment as { files: Files };
  const files = file ? [{ ...attachment.files[0], ...file }] : attachment.files;
  return { ...page, props: { ...page.props, attachment: { ...attachment, files, ...change } } };
}

const id = "7bb77d07-2e3b-4a6a-bdac-de5c00cf04b8";

test.each(["desktop", "tablet", "phone"] as const)("the details list every file with its view, its download and its text on a %s", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8459", async (device) => {
  const { user } = await openPage(await panel("attachment-details"), { device });
  expect(screen.getByRole("heading", { level: 1, name: "Attachment details" })).toBeDefined();
  expect((await openRow(user, /^재현-기록\.md/)).textContent).toContain("저장 실패 재현 기록");
  await closeDialog(user);
  const file = within(await openRow(user, /^render\.log/));
  expect(file.getByRole("link", { name: "View" }).getAttribute("href")).toBe(`/attachments/${id}/view?seq=1`);
  const download = file.getByRole("link", { name: "Download" });
  expect(download.getAttribute("href")).toBe(`/attachments/${id}/download?seq=1`);
  expect(download.hasAttribute("download")).toBe(true);
}));

test("the text of a file is shown as text and cannot be changed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8460", async () => {
  const body = '<script>alert(1)</script> & "quoted" <b>bold</b>';
  await openPage(await panel("attachment-details", {}, { fileName: "report.txt", text: body }));
  const region = screen.getByRole("region", { name: "report.txt" });
  expect(region.textContent).toContain(body);
  expect(region.querySelector("script, b, input, textarea")).toBeNull();
}));

test("a text over the limit says that only its start is shown, and without preview there is no text", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8461", async () => {
  await openPage(await panel("attachment-details", {}, { truncated: true }));
  expect(screen.getByText(/Only the first 256 KiB are shown\./)).toBeDefined();

  const data = await panel("attachment-details");
  const { user } = await openPage({ ...data, props: { ...data.props, preview: false } });
  const file = within(await openRow(user, /^render\.log/));
  expect(file.queryByText("Text preview")).toBeNull();
  expect(file.getByRole("link", { name: "Download" })).toBeDefined();
}));

test("each copy of a SHA-256 is named after its file", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8462", async () => {
  const page = await openPage(await panel("attachment-details"));
  await openRow(page.user, /^render\.log/);
  expect(screen.getByRole("button", { name: /Copy SHA-256 for render\.log/ })).toBeDefined();
}));

test.each([
  ["NOT_CONFIGURED", /Attachments are not configured on this installation/],
  ["UNAVAILABLE", /missing or damaged/],
])("a file that cannot be read (%s) says why and is not offered", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8463", async (state, sentence) => {
  await openPage(await panel("attachment-details", { state }, { state, text: "" }));
  expect(screen.getByText(sentence)).toBeDefined();
  expect(screen.queryByRole("link", { name: /^Download/ })).toBeNull();
  expect(screen.queryByRole("link", { name: /^View/ })).toBeNull();
}));

test("an attachment that does not exist is said so", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8464", async () => {
  await openPage(await panel("attachment-details", { state: "NOT_FOUND", files: [] }));
  expect(screen.getByText("This attachment does not exist.")).toBeDefined();
}));

test("the viewer shows Markdown formatted with its source, and HTML in it as text", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8465", async () => {
  await openPage(await panel("attachment-view-md", {}, { text: "# Result\n<script>alert(1)</script>" }));
  expect(screen.getByRole("heading", { level: 1, name: "재현-기록.md" })).toBeDefined();
  expect(screen.getByRole("heading", { name: "Result" })).toBeDefined();
  expect(screen.getByRole("link", { name: "Download" }).getAttribute("href")).toBe(`/attachments/${id}/download?seq=0`);
  const main = screen.getByRole("main");
  expect(main.querySelector("script")).toBeNull();
  expect(within(main).getByText("Source")).toBeDefined();
}));

test("the viewer shows a log with its lines, an image by its address and says when a format has no view", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8466", async () => {
  await openPage(await panel("attachment-view-md", {}, { fileName: "build.log", mediaType: "text/plain", text: "line <b>1</b>\ndone" }));
  expect(screen.getByRole("region", { name: "build.log" }).textContent).toContain("line <b>1</b>\ndone");

  await openPage(await panel("attachment-view-md", {}, { fileName: "screen.png", mediaType: "image/png", state: "IMAGE", seq: 2, text: "" }));
  expect(screen.getByRole("img", { name: "screen.png" }).getAttribute("src")).toBe(`/attachments/${id}/image?seq=2`);

  await openPage(await panel("attachment-view-md", {}, { fileName: "trace.bin", mediaType: "application/octet-stream", state: "DOWNLOAD", text: "" }));
  expect(screen.getByText("This format has no view on the page. Download the file to open it.")).toBeDefined();

  await openPage(await panel("attachment-view-md", { state: "NOT_FOUND", files: [] }));
  expect(screen.getByText("This attachment does not exist.")).toBeDefined();
}));

/** The details of an attachment as the server lists several files: the text of none is with them. */
async function listed() {
  const data = await panel("attachment-details");
  const attachment = data.props.attachment as { files: Files };
  const files = attachment.files.map((file) => ({ ...file, state: "TEXT", text: "" }));
  const page = { ...data, props: { ...data.props, attachment: { ...attachment, files } } };
  /** The answer of the viewer of one file. */
  const viewed = (seq: number, text: string) =>
    new Response(JSON.stringify({ component: "attachment-view-md", props: { attachment: { ...attachment, files: [{ ...files[seq], text }] } } }));
  return { page, viewed };
}

test("the text of a file of a list is read when it is opened, and a late answer of a file closed before is not shown", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8819", async () => {
  const { page, viewed } = await listed();
  let answerFirst: (answer: Response) => void = () => {};
  const fetched = vi.spyOn(globalThis, "fetch");
  fetched.mockImplementationOnce(() => new Promise<Response>((resolve) => (answerFirst = resolve)));
  fetched.mockResolvedValueOnce(viewed(1, "the second text"));
  const { user } = await openPage(page);
  expect(fetched).not.toHaveBeenCalled();

  await openRow(user, /^재현-기록\.md/);
  expect(fetched.mock.calls[0]![0]).toBe(`/attachments/${id}/view?seq=0`);
  expect(fetched.mock.calls[0]![1]!.headers).toMatchObject({ "X-Inertia": "true" });
  await closeDialog(user);
  const second = await openRow(user, /^render\.log/);
  expect((await within(second).findByRole("region", { name: "render.log" })).textContent).toContain("the second text");
  answerFirst(viewed(0, "the first text"));

  await vi.waitFor(() => expect(second.textContent).toContain("the second text"));
  expect(second.textContent).not.toContain("the first text");
}));

test("a text that could not be read is asked for again, with the focus left in the popup", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8820", async () => {
  const { page, viewed } = await listed();
  const fetched = vi.spyOn(globalThis, "fetch");
  fetched.mockResolvedValueOnce(new Response("", { status: 500 }));
  fetched.mockResolvedValueOnce(viewed(1, "read the second time"));
  fetched.mockResolvedValueOnce(new Response("", { status: 401 }));
  const { user } = await openPage(page);

  const popup = await openRow(user, /^render\.log/);
  expect(await within(popup).findByText("Could not load the text.")).toBeDefined();
  within(popup).getByRole("button", { name: "Try again" }).focus();
  await user.keyboard("{Enter}");
  expect((await within(popup).findByRole("region", { name: "render.log" })).textContent).toContain("read the second time");
  expect(popup.contains(document.activeElement)).toBe(true);

  await closeDialog(user);
  // a file that was not read yet, as the one that was is kept
  const other = await openRow(user, /^재현-기록\.md/);
  expect(await within(other).findByText(/Your session has expired/)).toBeDefined();
}));

test("a text that was read is shown again without asking for it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8921", async () => {
  const { page, viewed } = await listed();
  const fetched = vi.spyOn(globalThis, "fetch");
  fetched.mockResolvedValueOnce(viewed(1, "read once"));
  const { user } = await openPage(page);

  const popup = await openRow(user, /^render\.log/);
  expect((await within(popup).findByRole("region", { name: "render.log" })).textContent).toContain("read once");
  await closeDialog(user);
  const again = await openRow(user, /^render\.log/);

  expect(within(again).getByRole("region", { name: "render.log" }).textContent).toContain("read once");
  expect(fetched).toHaveBeenCalledOnce();
}));

test("the source of a file that is shown drawn is drawn when it is first opened, and kept then", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8922", async () => {
  const { user } = await openPage(await panel("attachment-view-md", {}, { text: "# Result\n\nthe words of the file" }));
  const summary = within(screen.getByRole("main")).getByText("Source").closest("summary")!;
  const part = summary.closest("details")!;
  expect(part.textContent).toBe("Source");

  await user.click(summary);
  expect(part.textContent).toContain("# Result");
  await user.click(summary);
  expect(part.textContent).toContain("# Result");
}));
