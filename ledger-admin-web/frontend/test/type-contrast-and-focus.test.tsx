// SPDX-License-Identifier: AGPL-3.0-or-later
// What a person with larger text, a high contrast theme or only a keyboard relies on, and the search when the server fails.
import { existsSync, readFileSync } from "node:fs";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import app from "./app.json";
import { openPage } from "./page";
import { contrast, THEMES, tokens } from "./ui-colors";

veridgerKind("UNIT");

const sheet = () => readFileSync("src/styles.css", "utf8").replace(/\/\*[\s\S]*?\*\//g, "");

/**
 * What the style sheet declares for each selector inside the blocks of a media query, wherever they stand and however its rules
 * are grouped and ordered. A later declaration of a property wins, as in the browser.
 */
function declaredIn(media: string): Map<string, Map<string, string>> {
  const found = new Map<string, Map<string, string>>();
  const open: { head: string; from: number }[] = [];
  const text = sheet();
  let from = 0;
  for (const match of text.matchAll(/[{};]/g)) {
    if (match[0] === "{") open.push({ head: text.slice(from, match.index).trim(), from: match.index + 1 });
    else if (match[0] === "}") {
      const block = open.pop()!;
      if (open.some((outer) => outer.head === media) && !block.head.startsWith("@")) {
        const declarations = [...text.slice(block.from, match.index).matchAll(/([\w-]+)\s*:\s*([^;{}]+?)\s*(?=;|$)/g)];
        for (const selector of block.head.split(/,(?![^(]*\))/).map((one) => one.trim())) {
          const known = found.get(selector) ?? new Map<string, string>();
          for (const [, property, value] of declarations) known.set(property!, value!);
          found.set(selector, known);
        }
      }
    }
    from = match.index + 1;
  }
  return found;
}

test(
  "the text sizes and line heights are in rem and the root keeps the font size of the browser",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8629", () => {
    const sizes = [...sheet().matchAll(/--text-(?:xs|sm|base|md|lg|xl)(?:--line-height)?:\s*([^;]+);/g)].map((match) => match[1]!);
    expect(sizes).toHaveLength(12);
    expect(sizes.filter((size) => !/^[\d.]+rem$/.test(size))).toEqual([]);
    expect(sheet()).not.toMatch(/font-size:\s*[\d.]+(?:px|pt)/);
  }),
);

test(
  "a high contrast theme keeps the waiting bar and the progress bar",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8630", () => {
    const forced = declaredIn("@media (forced-colors: active)");
    const of = (selector: string, property: string) => forced.get(selector)?.get(property);
    for (const selector of ["#nprogress .bar", "progress"]) expect(of(selector, "forced-color-adjust"), selector).toBe("none");
    for (const selector of ["#nprogress .bar", "progress::-webkit-progress-value", "progress::-moz-progress-bar"]) {
      expect(of(selector, "background") ?? of(selector, "background-color"), selector).toBe("Highlight");
    }
  }),
);

test(
  "the ring of a highlighted item and the border of a control have 3:1 on every ground, light and dark",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8631", () => {
    for (const theme of THEMES) {
      const color = tokens(theme);
      for (const front of ["highlight", "control"]) {
        for (const back of ["canvas", "surface", "sunken", "hover"]) {
          expect(contrast(color(front), color(back)), `${theme}: ${front} on ${back}`).toBeGreaterThanOrEqual(3);
        }
      }
    }
    expect(sheet()).toMatch(/\.item-highlight\[data-highlighted]\s*\{[^}]*outline:\s*2px solid var\(--highlight\);/);
  }),
);

test(
  "the search shows where the keyboard is, and its items and those of a menu have the ring of the highlight",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8632", async () => {
    const { user } = await openPage("issues");

    await user.click(screen.getByRole("button", { name: t("ui.account") }));
    for (const item of await screen.findAllByRole("menuitem")) expect(item.classList).toContain("item-highlight");
    await user.keyboard("{Escape}");

    await user.click(screen.getByRole("button", { name: t("ui.find") }));
    const input = await screen.findByRole("combobox", { name: t("ui.find") });
    expect(input.classList).not.toContain("outline-none");
    expect(input.classList).toContain("-outline-offset-2");
    for (const option of screen.getAllByRole("option")) expect(option.classList).toContain("item-highlight");
  }),
);

test(
  "the borders of the search button, the project switch and a secondary button are those of controls",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8633", async () => {
    await openPage("issues");
    expect(screen.getByRole("button", { name: t("ui.find") }).classList).toContain("border-control");
    expect(screen.getByRole("button", { name: app.projects.STUDIO }).classList).toContain("border-control");
    // a button without a look of its own is a secondary one
    await openPage("grants-session");
    const secondary = screen.getByRole("button", { name: t("grants.session.editAlias") });
    expect(secondary.classList).toContain("border");
    expect(secondary.classList).toContain("border-control");
  }),
);

test(
  "a search that the server failed can be tried again for the same words",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8634", async () => {
    const { user } = await openPage("issues");
    let answers = 0;
    const asked = vi.spyOn(globalThis, "fetch").mockImplementation(async () =>
      (answers += 1) === 1 ? new Response("", { status: 500 }) : Response.json({ items: [{ entity: "issue", id: "STUDIO-I-0001", title: "found after all", state: "OPEN" }], more: false }),
    );
    try {
      await user.click(screen.getByRole("button", { name: t("ui.find") }));
      const input = await screen.findByRole("combobox", { name: t("ui.find") });
      fireEvent.change(input, { target: { value: "after" } });

      await user.click(await screen.findByRole("button", { name: t("error.page.retry") }));

      expect(document.activeElement).toBe(input);
      expect(await screen.findByRole("option", { name: /found after all/ })).toBeTruthy();
      expect(asked).toHaveBeenCalledTimes(2);
      await waitFor(() => expect(screen.queryByRole("button", { name: t("error.page.retry") })).toBeNull());
    } finally {
      asked.mockRestore();
    }
  }),
);

test(
  "a link of a menu that leaves the console tells the other site nothing about the page",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8635", async () => {
    const { user } = await openPage("issues");
    await user.click(screen.getByRole("button", { name: t("ui.account") }));
    for (const name of [t("ui.help"), t("ui.source")]) {
      expect((await screen.findByRole("menuitem", { name })).getAttribute("rel")).toBe("noopener noreferrer");
    }
  }),
);

test.each(["desktop", "tablet", "phone"] as const)(
  "the menu of a %s offers the user guide of this version in the language of the page",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8681", async (device: Device) => {
    for (const { locale, file } of [{ locale: "ko", file: "user-guide.ko.md" }, { locale: "en", file: "user-guide.md" }]) {
      const { user } = await openPage("issues", { device, app: { locale, version: "99.1.2" } });
      await user.click(screen.getByRole("button", { name: device === "phone" ? t("nav.bottom.menu") : t("ui.account") }));
      const guide = await screen.findByRole(device === "phone" ? "link" : "menuitem", { name: t("ui.help") });

      expect(guide.getAttribute("href")).toBe(`https://github.com/jaeseongs95/veridger/blob/v99.1.2/docs/${file}`);
      expect(existsSync(`../../docs/${file}`), `docs/${file} is in the repository`).toBe(true);
    }
  }),
);

test.each(["rules", "project-ci"])(
  "the side bar of the page %s of one project names it where the switch of the project stands",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8636", async (page: string) => {
    await openPage(page);
    expect(document.querySelector("aside")!.textContent).toContain(app.projects.STUDIO);
  }),
);
