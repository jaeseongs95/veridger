// SPDX-License-Identifier: AGPL-3.0-or-later
// The copy button, the drawn Markdown, the tabs and the state of the requests, against what a browser or a writer can do to them.
import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import type { ReactNode } from "react";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { kit } from "@/devices/desktop/kit";
import { KitContext } from "@/devices/kit";
import { loadMessages, t } from "@/lib/i18n";
import { connectRequests } from "@/lib/requests";
import type { BaseProps } from "@/lib/types";
import { Markdown } from "@/ui/markdown";
import { Parts } from "@/ui/parts";
import { CopyButton } from "@/ui/text";
import app from "./app.json";

veridgerKind("UNIT");

beforeEach(() => loadMessages("en"));
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  Reflect.deleteProperty(navigator, "clipboard");
  window.history.replaceState(null, "", "/");
});

const withClipboard = (clipboard: unknown) => Object.defineProperty(navigator, "clipboard", { value: clipboard, configurable: true });
// the copy button is a button of the console, which takes its size from the kit of the device
const inKit = (node: ReactNode) => render(node, { wrapper: ({ children }) => <KitContext value={kit}>{children}</KitContext> });
const press = () => act(async () => void fireEvent.click(screen.getByRole("button")));

test("a copy that the browser refuses, or a page without a clipboard, is told as a failure", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8637", async () => {
  for (const clipboard of [{ writeText: () => Promise.reject(new DOMException("denied", "NotAllowedError")) }, undefined]) {
    cleanup();
    withClipboard(clipboard);
    inKit(<CopyButton text="value" />);
    await press();
    expect(screen.getByRole("status").textContent).toBe(t("ui.copyFailed"));
  }
}));

test("a copy button that left the page leaves no timer behind", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8638", async () => {
  vi.useFakeTimers();
  withClipboard({ writeText: () => Promise.resolve() });
  const shown = inKit(<CopyButton text="value" />);
  await press();
  expect(screen.getByRole("status").textContent).toBe(t("ui.copied"));
  shown.unmount();
  expect(vi.getTimerCount()).toBe(0);
}));

test("a table in a quote or a list counts to the limit of the cells of a text", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8639", () => {
  const table = ["|" + "a|".repeat(61), "|" + "-|".repeat(61), ...Array<string>(49).fill("|")];
  for (const [first, next] of [["> ", "> "], ["- ", "  "]]) {
    cleanup();
    const { container } = render(<Markdown text={table.map((line, index) => (index ? next : first) + line).join("\n")} />);
    expect(container.querySelector("table")).toBeNull();
    // the text is shown as it was written, without the marks around it
    expect(container.querySelector("pre")?.textContent?.split("\n")[1]).toBe(table[1]);
  }
}));

test("the headings of a text go down from the heading above it one level at a time", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8640", () => {
  const levels = (text: string, under?: number) => {
    cleanup();
    return [...render(<Markdown text={text} under={under} />).container.querySelectorAll("h1, h2, h3, h4, h5, h6")].map((heading) => heading.tagName);
  };
  expect(levels("## A\n\n#### B\n\n## C")).toEqual(["H3", "H4", "H3"]);
  expect(levels("# A\n\n### B")).toEqual(["H3", "H4"]);
  expect(levels("## A\n\n# B", 1)).toEqual(["H2", "H2"]);
}));

test("an address whose part cannot be decoded still opens the page, and the row of tabs has a name", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8641", () => {
  window.history.replaceState(null, "", "/#%");
  render(
    <Parts
      parts={[
        { key: "one", title: "One", content: <p>first</p> },
        { key: "two", title: "Two", content: <p>second</p> },
      ]}
    />,
  );
  expect(screen.getByText("first")).toBeTruthy();
  expect(screen.getByRole("tablist", { name: t("ui.parts") })).toBeTruthy();
}));

test("a write that ends does not let a page be left while another write is on its way", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8642", () => {
  const stop = connectRequests({ component: "projects", props: { app } as unknown as BaseProps });
  const tell = (name: string, visit: object) => document.dispatchEvent(new CustomEvent(`inertia:${name}`, { cancelable: true, detail: { visit } }));
  const leaving = () => !tell("before", { method: "get", url: new URL(location.href) });
  try {
    tell("start", { method: "post" });
    tell("start", { method: "post" });
    tell("finish", { method: "post" });
    expect(leaving()).toBe(true);
    tell("finish", { method: "post" });
    expect(leaving()).toBe(false);
  } finally {
    stop();
  }
}));
