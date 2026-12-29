// SPDX-License-Identifier: AGPL-3.0-or-later
// Lists and cards with very many entries.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { openPage, openPart, sample } from "./page";

veridgerKind("UNIT");

test.each(["desktop", "tablet", "phone"] as const)(
  "many deliverables and many rows of a list start with the first ones and show more on request (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8454", async (device) => {
    const issue = await sample("issue");
    const record = issue.props.issue as { deliverables: { id: number }[] };
    const deliverables = (count: number) => ({ issue: { ...record, deliverables: Array.from({ length: count }, (_, index) => ({ ...record.deliverables[0]!, id: index + 1, summary: `The change ${index + 1}` })) } });
    const shown = () => within(screen.getByRole("tabpanel", { name: new RegExp(`^${t("deliverables.title")}`) })).getAllByRole("button", { name: /The change/ });

    let page = await openPage(issue, { device, props: deliverables(120) });
    await openPart(page.user, t("deliverables.title"));
    expect(shown()).toHaveLength(50);
    expect(shown()[0]!.textContent, "the newest one stands first").toContain("The change 120");
    await page.user.click(screen.getByRole("button", { name: t("ui.showMore", 50, 70) }));
    expect(shown()).toHaveLength(100);
    await page.user.click(screen.getByRole("button", { name: t("ui.showMore", 20, 20) }));
    expect(shown()).toHaveLength(120);

    const passkeys = await sample("passkeys");
    page = await openPage(passkeys, { device, props: { passkeys: Array.from({ length: 80 }, (_, index) => ({ credentialId: `key-${index}`, label: `Key ${index}`, registeredAt: "2026-12-01T00:00:00Z", fingerprint: `F${index}` })) } });
    expect(screen.queryByText("Key 49")).toBeTruthy();
    expect(screen.queryByText("Key 50")).toBeNull();
    await page.user.click(screen.getByRole("button", { name: t("ui.showMore", 30, 30) }));
    expect(screen.queryByText("Key 79")).toBeTruthy();
  }),
);
