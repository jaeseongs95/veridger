// SPDX-License-Identifier: AGPL-3.0-or-later
// Lists and cards with very many entries.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { PART_ROWS } from "@/ui/more";
import { openPage, openPart, sample } from "./page";

veridgerKind("UNIT");

test.each(["desktop", "tablet", "phone"] as const)(
  "many deliverables and many rows of a list are shown a page at a time, the newest first, and every page can be reached (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8454", async (device) => {
    const issue = await sample("issue");
    const record = issue.props.issue as { deliverables: { id: number }[] };
    const deliverables = (count: number) => ({ issue: { ...record, deliverables: Array.from({ length: count }, (_, index) => ({ ...record.deliverables[0]!, id: index + 1, summary: `The change ${index + 1}` })) } });
    const shown = () => within(screen.getByRole("tabpanel", { name: new RegExp(`^${t("deliverables.title")}`) })).getAllByRole("button", { name: /The change/ });

    const next = () => screen.getByRole("button", { name: t("paging.next") });
    const previous = () => screen.getByRole("button", { name: t("paging.previous") });
    let page = await openPage(issue, { device, props: deliverables(120) });
    await openPart(page.user, t("deliverables.title"));
    // a part of a record shows fewer rows at a time than a list of its own
    expect(PART_ROWS).toBe(10);
    expect(shown()).toHaveLength(10);
    expect(shown()[0]!.textContent, "the newest one stands first").toContain("The change 120");
    expect(screen.getByText(t("ui.rangeOf", "1–10", 120))).toBeTruthy();
    expect(previous()).toHaveProperty("disabled", true);
    for (let turn = 0; turn < 11; turn++) await page.user.click(next());
    expect(shown(), "the last page has the rest").toHaveLength(10);
    expect(shown().at(-1)!.textContent, "the oldest one stands last").toContain("The change 1");
    expect(screen.getByText(t("ui.rangeOf", "111–120", 120))).toBeTruthy();
    expect(next()).toHaveProperty("disabled", true);
    await page.user.click(previous());
    expect(screen.getByText(t("ui.rangeOf", "101–110", 120))).toBeTruthy();

    const passkeys = await sample("passkeys");
    page = await openPage(passkeys, { device, props: { passkeys: Array.from({ length: 80 }, (_, index) => ({ credentialId: `key-${index}`, label: `Key ${index}`, registeredAt: "2026-12-01T00:00:00Z", fingerprint: `F${index}` })) } });
    expect(screen.queryByText("Key 24")).toBeTruthy();
    expect(screen.queryByText("Key 25")).toBeNull();
    for (let turn = 0; turn < 3; turn++) await page.user.click(screen.getByRole("button", { name: t("paging.next") }));
    expect(screen.queryByText("Key 79")).toBeTruthy();
    expect(screen.queryByText("Key 74")).toBeNull();
  }),
);
