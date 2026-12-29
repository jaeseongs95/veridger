// SPDX-License-Identifier: AGPL-3.0-or-later
// What the controls tell a person who hears or speaks to the page, and what every frame of the console has.
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import { parseProperties } from "../vite-messages";
import { openPage, sample } from "./page";

veridgerKind("UNIT");

const NAMES = Object.keys(import.meta.glob("./pages/*.json")).map((path) => path.slice("./pages/".length, -".json".length));
const DEVICES: Device[] = ["desktop", "tablet", "phone"];

const plain = (text: string) => text.replace(/…/g, "").replace(/\s+/g, " ").trim().toLowerCase();

/** The text of a control that is seen: without what is hidden from the eye or is a mere sign. */
function shown(element: Element): string {
  const copy = element.cloneNode(true) as Element;
  copy.querySelectorAll('[aria-hidden="true"], .sr-only').forEach((hidden) => hidden.remove());
  return plain(copy.textContent ?? "");
}

test(
  "the accessible name of every button, link and summary with a name of its own holds the text it shows, in both languages",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7043", async () => {
    const wrong: string[] = [];
    let compared = 0;
    for (const locale of ["en", "ko"] as const) {
      for (const device of ["desktop", "phone"] as const) {
        for (const name of NAMES) {
          await openPage(name, { device, app: { locale } });
          for (const control of document.body.querySelectorAll("button, a, summary")) {
            const given = control.getAttribute("aria-label");
            const text = shown(control);
            if (given === null || text === "") continue;
            compared += 1;
            if (!plain(given).includes(text)) wrong.push(`${name} (${device}, ${locale}): "${text}" is not in "${given}"`);
          }
        }
      }
    }
    expect(compared).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  300_000,
);

test(
  "a button that is pressed or not shows one text for both states: only its pressed state tells which it is",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7045", async () => {
    const page = await sample("tests");
    const { user, answer } = await openPage(page);
    const name = t("tests.cases.withoutTest");
    answer(() => ({ page: { ...page, props: { ...page.props, filter: { ...(page.props.filter as object), withoutTest: true } }, url: "/tests?project=STUDIO&withoutTest=true" } }));
    // a filter seldom used waits behind "More filters" until it narrows the list
    await user.click(screen.getByRole("button", { name: t("ui.moreFilters") }));
    const toggle = await screen.findByRole("button", { name, pressed: false });
    expect(toggle.textContent).toBe(name);

    await user.click(toggle);

    await waitFor(() => expect(screen.getByRole("button", { name, pressed: true }).textContent).toBe(name));
  }),
);

test(
  "the steps of the passkey setup tell the present step to a screen reader and say which steps are done",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7046", async () => {
    for (const locale of ["en", "ko"] as const) {
      for (const registered of [false, true]) {
        await openPage("passkeys", { app: { locale }, props: { enrolling: true, registered } });
        const steps = within(screen.getByRole("list", { name: t("passkeys.add") })).getAllByRole("listitem");
        const states = steps.map((step) => (step.getAttribute("aria-current") === "step" ? "present" : "") + (step.textContent!.includes(t("passkeys.stepDone")) ? "done" : ""));
        expect(states, `${locale}, registered: ${registered}`).toEqual(registered ? ["done", "done", "present"] : ["done", "present", ""]);
      }
    }
  }),
);

test(
  "every field with a least length says it in its label or in the hint that describes it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7047", () => {
    const source = "src";
    const views = (folder: string): string[] =>
      readdirSync(folder, { withFileTypes: true }).flatMap((entry) => (entry.isDirectory() ? views(join(folder, entry.name)) : entry.name.endsWith(".tsx") ? [join(folder, entry.name)] : []));
    const bundles = (["en", "ko"] as const).map((language) => ({
      ...parseProperties(readFileSync(`../src/main/resources/messages/admin${language === "ko" ? "_ko" : ""}.properties`, "utf8")),
      ...(JSON.parse(readFileSync(`src/messages/${language}.json`, "utf8")) as Record<string, string>),
    }));
    const untold: string[] = [];
    let fields = 0;
    for (const file of views(source)) {
      const text = readFileSync(file, "utf8");
      for (const found of text.matchAll(/minLength=\{(\d+)}/g)) {
        fields += 1;
        const field = text.slice(text.lastIndexOf("<Field ", found.index), found.index);
        const opening = field.slice(0, field.indexOf("{(control)"));
        // the label and the hint may join several messages
        const keys = [...opening.matchAll(/\bt\("([\w.]+)"([^)]*)\)/g)];
        for (const bundle of bundles) {
          // a length that is an argument of the message stands beside its key
          if (!keys.some(([, key, args]) => bundle[key!]?.includes(found[1]!) || args!.includes(`"${found[1]}"`))) {
            untold.push(`${file}: ${opening.trim()}`);
          }
        }
      }
    }
    expect(fields).toBeGreaterThanOrEqual(5);
    expect([...new Set(untold)]).toEqual([]);
  }),
);

test("every frame of the console has the title, the link that skips to the content, the menu, the main part and the link to the source", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8580", async () => {
  const missing: string[] = [];
  for (const device of DEVICES) {
    const { user } = await openPage("issues", { device });
    await waitFor(() => expect(document.title).toBe(`${t("nav.issues")} · Veridger`));
    expect(screen.getByRole("link", { name: t("nav.skip") }).getAttribute("href")).toBe("#main");
    expect(screen.getByRole("main").id).toBe("main");
    expect(screen.getAllByRole("navigation").length).toBeGreaterThan(0);
    // the link to the source stands on the page or one menu away
    const opener = device === "phone" ? t("nav.bottom.menu") : t("ui.account");
    await user.click(screen.getByRole("button", { name: opener }));
    await waitFor(() => expect(screen.queryByRole("menu") ?? screen.queryByRole("dialog")).not.toBeNull());
    const source = [...document.querySelectorAll("a")].find((link) => link.textContent!.includes(t("ui.source")));
    if (source?.getAttribute("href") !== "https://github.com/jaeseongs95/veridger") missing.push(device);
  }
  expect(missing).toEqual([]);
}));
