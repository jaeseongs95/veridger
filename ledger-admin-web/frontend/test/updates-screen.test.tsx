// SPDX-License-Identifier: AGPL-3.0-or-later
// /updates: the versions, the state of the host updater with what to do about it, and the start of an update.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { dialog, openPage, sample } from "./page";

veridgerKind("INT");

async function openUpdates(change: Record<string, unknown> = {}, options: { locale?: string; device?: "desktop" | "tablet" | "phone" } = {}) {
  const data = await sample("updates");
  const update = data.props.update as Record<string, unknown>;
  return openPage(data, { device: options.device, app: options.locale ? { locale: options.locale } : {}, props: { update: { ...update, ...change } } });
}

const queue = (state: string) => ({ queueStatus: { state, targetVersion: "4.1.2", updatedAt: "2026-11-26T12:05:00Z", detail: "the detail of the updater" } });
const text = () => document.body.textContent ?? "";

test(
  "every failed state of the host updater tells the operator what to do next",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9787", async () => {
    await openUpdates(queue("RECOVERY_REQUIRED"));
    for (const part of [
      "Host recovery required",
      ".schema-update-in-progress",
      "backup.log",
      "migration.log",
      "journalctl -u <name>-updater",
      "VeridgerUpdater-<name>",
      "Delete the marker file only when both services are up",
      "the detail of the updater",
    ]) {
      expect(text(), part).toContain(part);
    }
    expect(text()).not.toContain("Windows updater log");

    await openUpdates(queue("RECOVERY_REQUIRED"), { locale: "ko" });
    for (const part of ["호스트 수동 복구 필요", ".schema-update-in-progress", "backup.log", "migration.log", "journalctl -u <name>-updater", "VeridgerUpdater-<name>"]) {
      expect(text(), part).toContain(part);
    }

    for (const failed of ["FAILED", "ROLLED_BACK"]) {
      await openUpdates(queue(failed));
      for (const part of ["Review the detail below and the log of the updater", "journalctl -u <name>-updater", "VeridgerUpdater-<name>"]) {
        expect(text(), `${failed}: ${part}`).toContain(part);
      }
      expect(text(), failed).not.toContain(".schema-update-in-progress");
    }
    await openUpdates(queue("UNKNOWN"));
    expect(text()).toContain("Update state cannot be read");
    expect(text()).toContain("repair or remove the damaged file");
    await openUpdates(queue("IDLE"));
    for (const part of ["Host recovery required", "Review the detail below", "Update state cannot be read"]) {
      expect(text(), part).not.toContain(part);
    }
  }),
);

test("the page is headed in English and in Korean and gives the time of the last update to the browser", veridgerCase("PG_LEDGER_MCP-TC-INT-10640", async () => {
  await openUpdates(queue("ROLLED_BACK"));
  expect(screen.getByRole("heading", { level: 1, name: "Updates" })).toBeDefined();
  expect(screen.getByRole("heading", { name: "Host updater status" })).toBeDefined();
  expect(screen.getByText("jaeseongs95/veridger")).toBeDefined();
  expect(screen.getByText("V83")).toBeDefined();
  expect(document.querySelector('time[dateTime="2026-11-26T12:05:00Z"]')).not.toBeNull();

  await openUpdates({}, { locale: "ko" });
  expect(screen.getByRole("heading", { level: 1, name: "업데이트" })).toBeDefined();
  expect(screen.getByRole("heading", { name: "호스트 업데이터 상태" })).toBeDefined();
}));

test.each(["desktop", "tablet", "phone"] as const)("an available update is confirmed in a dialog and started on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10641", async (device) => {
  const page = await openUpdates({ availability: "UPDATE_AVAILABLE", latestVersion: "18.9.0", releaseUrl: "https://example.com/v18.9.0", canApply: true }, { device });
  expect(screen.getByRole("link", { name: "Release notes" }).getAttribute("href")).toBe("https://example.com/v18.9.0");

  await page.user.click(screen.getByRole("button", { name: "Update now" }));
  const open = await dialog("Confirm server update");
  expect(within(open).getByText("18.9.0")).toBeDefined();
  await page.user.click(within(open).getByRole("button", { name: "Verify & update" }));

  expect(page.sent.at(-1)).toMatchObject({ method: "POST", url: expect.stringMatching(/\/updates\/apply$/) });
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
}));

test("a failed staging is told as an alert", veridgerCase("PG_LEDGER_MCP-TC-INT-10642", async () => {
  await openUpdates({ stagingErrorKey: "updates.error.checksumFailed" });
  expect(screen.getByRole("alert").textContent).toContain("does not match its SHA-256 checksum");
}));
