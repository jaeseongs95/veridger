// SPDX-License-Identifier: AGPL-3.0-or-later
// What the owner asked to take out of the screens stays out, and what was put into tabs stays in its own tab.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { describe, expect, test } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import { dialog, openPage, sample, type Opened, type PageData } from "./page";

veridgerKind("UNIT");

const DEVICES: Device[] = ["desktop", "tablet", "phone"];

/** What must not be on a screen: the number and the item that stand for the open work of earlier milestones, and its name. */
const LEFT_BEHIND = /987,?654|LEFT-BEHIND|earlier milestone|앞선 마일스톤/i;

/** Gives every readiness of a page open work of earlier milestones that is easy to tell; answers how many it gave. */
function leaveBehind(value: unknown): number {
  if (typeof value !== "object" || value === null) return 0;
  let given = Object.values(value).reduce<number>((sum, part) => sum + leaveBehind(part), 0);
  if ("openEarlier" in value) {
    Object.assign(value, { openEarlier: 987654, openEarlierItems: [{ entity: "issue", id: "LEFT-BEHIND-I-0001", title: "LEFT-BEHIND item", state: "OPEN", milestones: ["LEFT-BEHIND"] }] });
    given += 1;
  }
  return given;
}

/** The markup of everything that is drawn, popups included; the data of the page stands in a script and is left out. */
const drawn = () => [...document.body.children].filter((part) => part.tagName !== "SCRIPT").map((part) => part.outerHTML).join("");

/** Opens each tab inside `scope` in turn and looks at the whole screen. */
async function lookThrough(user: Opened["user"], scope: () => HTMLElement) {
  expect(drawn()).not.toMatch(LEFT_BEHIND);
  const names = within(scope()).queryAllByRole("tab").map((tab) => tab.textContent!);
  for (const name of names) {
    await user.click(within(scope()).getAllByRole("tab").find((tab) => tab.textContent === name)!);
    expect(drawn()).not.toMatch(LEFT_BEHIND);
  }
}

describe.each(DEVICES)("on a %s", (device) => {
  test.each(["milestones", "overview", "ms-issues", "ms-specs", "ms-tasks", "ms-cases", "ms-runs"])(
    "the page %s shows nothing of the open work of earlier milestones",
    veridgerCase("PG_LEDGER_MCP-TC-UNIT-8677", async (name) => {
      const page: PageData = await sample(name);
      expect(leaveBehind(page.props)).toBeGreaterThan(0);
      const { user } = await openPage(page, { device, app: { locale: "ko" } });

      await lookThrough(user, () => screen.getByRole("main"));

      if (name.startsWith("ms-")) {
        await user.click(screen.getByRole("button", { name: new RegExp(`^${t("milestones.checks.title")}`) }));
        const box = await dialog(t("milestones.checks.title"));
        await lookThrough(user, () => box);
      }
    }),
  );

  test(
    "the check before the release holds the purposes, the rules and the coverage in a tab each",
    veridgerCase("PG_LEDGER_MCP-TC-UNIT-8678", async () => {
      const page = await sample("ms-issues");
      const props = page.props as unknown as { purposeChecks: { standing: string; purpose: { text: string } }[]; beforeReleaseRules: { title: string }[] };
      const purpose = props.purposeChecks.find((check) => check.standing !== "CHECKED")!.purpose.text;
      const rule = props.beforeReleaseRules[0]!.title;
      const { user } = await openPage(page, { device });
      await user.click(screen.getByRole("button", { name: new RegExp(`^${t("milestones.checks.title")}`) }));
      const box = await dialog(t("milestones.checks.title"));

      const parts = [
        { tab: t("nav.purposes"), own: purpose },
        { tab: t("rules.tab.rules"), own: rule },
        { tab: t("milestones.recordCoverage"), own: t("milestones.recordCoverage.open") },
      ];
      expect(within(box).getAllByRole("tab")).toHaveLength(parts.length);
      for (const part of parts) {
        await user.click(within(box).getByRole("tab", { name: new RegExp(`^${part.tab}`) }));
        await waitFor(() => expect(within(box).getAllByRole("tabpanel")).toHaveLength(1));
        expect(within(box).getByRole("tabpanel").textContent).toContain(part.own);
        for (const other of parts) if (other !== part) expect(box.textContent).not.toContain(other.own);
      }
    }),
  );

  test.each(["tests", "test-case", "test-new", "test-run", "coverage", "purposes"])(
    "the page %s of the tests and their records has no tab that repeats an item of the menu",
    veridgerCase("PG_LEDGER_MCP-TC-UNIT-8679", async (name) => {
      await openPage(name, { device });
      const repeated = [t("nav.tests"), t("nav.coverage"), t("nav.purposes")];

      const tabs = screen.queryAllByRole("tab").map((tab) => tab.textContent!);
      expect(tabs.filter((tab) => repeated.some((item) => tab.startsWith(item)))).toEqual([]);
      if (name.startsWith("test")) {
        const links = within(screen.getByRole("main")).queryAllByRole("link").map((link) => link.getAttribute("href")!);
        expect(links.filter((link) => /^\/(coverage|purposes)(\?|#|$)/.test(link))).toEqual([]);
      }
    }),
  );
});

test(
  "the record coverage and the purposes are items of the menu",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8680", async () => {
    await openPage("tests");
    const menu = within(screen.getByRole("navigation", { name: t("nav.label") }));
    expect(menu.getByRole("link", { name: t("nav.coverage") }).getAttribute("href")).toMatch(/^\/coverage\?/);
    expect(menu.getByRole("link", { name: t("nav.purposes") }).getAttribute("href")).toMatch(/^\/purposes\?/);
  }),
);
