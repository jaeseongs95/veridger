// SPDX-License-Identifier: AGPL-3.0-or-later
// One deliverable and its files, on its own page and on the page of the record it belongs to.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { closeDialog, openPage, openPart, openRow, sample } from "./page";

veridgerKind("INT");

const attachment = "1452c760-a57b-4ecc-aa38-4f012e3814e5";
const deliverable = (id: number, reference: string, summary = "Moved the round trip tests.") => ({
  id,
  kind: "code_change",
  deliverableRef: reference,
  location: null,
  summary,
  checkRef: null,
  checkResult: null,
  checkedAt: null,
  attachmentId: attachment,
  by: "codex:x",
  at: "2026-12-15T02:00:00Z",
});
const file = (seq: number, fileName: string) => ({ attachmentId: attachment, seq, fileName, mediaType: "text/plain", sizeBytes: 5 });

test.each(["desktop", "tablet", "phone"] as const)(
  "the deliverables of a record offer the view and the download of each file, and the view opens the file (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10323", async (device: "desktop" | "tablet" | "phone") => {
    const data = await sample("task");
    const task = data.props.task as Record<string, unknown>;
    const files = [file(0, "closing-tasks.md"), file(1, "docker-image.txt")];
    const viewer = await sample("attachment-view-md");
    const page = await openPage(data, {
      device,
      props: { task: { ...task, deliverables: [deliverable(1, "5ebe8183e407", "First round trip tests"), deliverable(2, "develop@8475d624c", "Second round trip tests")] }, attachedFiles: { [attachment]: files } },
    });

    await openPart(page.user, "Deliverables");
    // the newest stands first
    await openRow(page.user, /First round trip tests/);
    expect(screen.getByText("5ebe8183e407")).toBeDefined();
    await closeDialog(page.user);
    const box = within(await openRow(page.user, /Second round trip tests/));
    const views = box.getAllByRole("link", { name: /^(closing-tasks\.md|docker-image\.txt)$/ });
    expect(views).toHaveLength(2);
    expect(views[0]!.getAttribute("href")).toBe(`/attachments/${attachment}/view?seq=0`);
    const downloads = box.getAllByRole("link", { name: /^Download: / });
    expect(downloads).toHaveLength(2);
    expect(downloads[1]!.getAttribute("href")).toBe(`/attachments/${attachment}/download?seq=1`);

    page.answer(() => ({ page: viewer }));
    await page.user.click(views[0]!);

    expect(page.sent.at(-1)!.url).toContain(`/attachments/${attachment}/view?seq=0`);
    expect(await screen.findByRole("heading", { level: 1, name: "재현-기록.md" })).toBeDefined();
    expect(screen.getByRole("main").textContent).toContain("저장 실패 재현 기록");
  }),
);

test("the page of a deliverable shows its record, leads to its target and back to the list it came from", veridgerCase("PG_LEDGER_MCP-TC-INT-10542", async () => {
  const data = await sample("deliverable");
  await openPage(data, { props: { backHref: "/deliverables?project=STUDIO&check=none", attachment: null, attachedFiles: {} }, app: { attachments: false } });
  // what was recorded names the page, and its number stands under it
  expect(screen.getByRole("heading", { level: 1, name: "원인이 된 경계 검사를 고치고 회귀 시험을 더했다." })).toBeDefined();
  expect(screen.getByText("#1")).toBeDefined();
  expect(screen.getAllByRole("link", { name: "Deliverables" }).map((link) => link.getAttribute("href"))).toContain("/deliverables?project=STUDIO&check=none");
  expect(screen.getByRole("link", { name: "Open STUDIO-S-0016" }).getAttribute("href")).toContain("STUDIO-S-0016");
  expect(screen.getByRole("link", { name: "https://git.example.com/studio/commit/356a192b7913" })).toBeDefined();
  expect(screen.getByText("No file archived on the server")).toBeDefined();

  await openPage(data, { app: { locale: "ko" }, props: { attachment: null } });
  expect(screen.getByRole("heading", { level: 1, name: "원인이 된 경계 검사를 고치고 회귀 시험을 더했다." })).toBeDefined();
}));

test("a deliverable whose target is gone says so and has nothing to open", veridgerCase("PG_LEDGER_MCP-TC-INT-10543", async () => {
  const data = await sample("deliverable");
  const detail = data.props.deliverableDetail as Record<string, unknown>;
  await openPage(data, { props: { deliverableDetail: { ...detail, projectId: null, targetTitle: null }, attachment: null } });
  expect(screen.getByText("The target of this deliverable no longer exists.")).toBeDefined();
  expect(screen.queryByRole("link", { name: /^Open STUDIO-S-0016/ })).toBeNull();
}));

test("the files of a deliverable are listed on its page", veridgerCase("PG_LEDGER_MCP-TC-INT-10544", async () => {
  await openPage("deliverable");
  const main = screen.getByRole("main");
  expect(within(main).getByRole("heading", { level: 3, name: "재현-기록.md" })).toBeDefined();
}));

test("the card of a deliverable whose files the installation does not keep says that attachments are not configured", veridgerCase("PG_LEDGER_MCP-TC-INT-10545", async () => {
  const data = await sample("task");
  const task = data.props.task as Record<string, unknown>;
  const { user } = await openPage(data, { props: { task: { ...task, deliverables: [deliverable(1, "ref-1")] }, attachedFiles: {} }, app: { attachments: false } });
  await openPart(user, "Deliverables");
  await openRow(user, "Moved the round trip tests.");
  expect(screen.queryByText(/missing or damaged/)).toBeNull();
  expect(screen.getByText(/Attachments are not configured/)).toBeDefined();
}));
