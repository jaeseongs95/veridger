// SPDX-License-Identifier: AGPL-3.0-or-later
// The lists, their columns, filters and page sizes.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, renderHook, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { followSystemTheme, setTheme, useTheme } from "@/lib/theme";
import en from "@/messages/en.json";
import ko from "@/messages/ko.json";
import { choose, openPage, sample, severalFilter, columnsOfAHundredPixels } from "./page";

veridgerKind("UNIT");

/** What the server is told about the rows of a list, or undefined while it is told nothing. */
const toldRows = () => /(?:^|; )LEDGER_ADMIN_ROWS=([^;]*)/.exec(document.cookie)?.[1];
const forgetRows = () => {
  document.cookie = "LEDGER_ADMIN_ROWS=; Path=/; Max-Age=0";
};

beforeEach(forgetRows);

afterEach(() => {
  vi.restoreAllMocks();
  forgetRows();
});

/** Rows of `height` pixels from 200 pixels down, in the window of 768. */
const rowsOf = (height: number) =>
  vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (this: HTMLElement) {
    return new DOMRect(0, 200, 800, this.tagName === "TR" ? height : 0);
  });

/** The page sizes that the server offers (`Paging.SIZES`); the sample pages were taken before it offered ten and fifteen. */
const SIZES = [10, 15, 25, 50, 100];

test(
  "the column settings need no subgrid and the list hides no column by the width of the screen",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8643", async () => {
    const { user } = await openPage("issues", { device: "tablet" });
    for (const cell of document.querySelectorAll("th, td")) expect(cell.className).not.toMatch(/@max-\S+:hidden/);
    await user.click(screen.getByRole("button", { name: t("ui.columns.settings") }));
    const settings = await screen.findByRole("dialog", { name: t("ui.columns.settings") });
    expect(settings.innerHTML).not.toContain("subgrid");
  }),
);

test(
  "after a reload with chosen widths a column without one still gives way instead of pushing the settings off the screen",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8644", async () => {
    columnsOfAHundredPixels();

  await openPage("issues", { device: "tablet", storage: { "veridger.columns.issues": "id~100.title~200" } });

  expect(screen.getByRole("button", { name: /^Column settings/ }).getAttribute("aria-label")).not.toBe(t("ui.columns.settings"));
}));

test(
  "a list that the address gives no size tells the server the chosen number of rows and is not asked for again",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8645", async () => {
    // twelve rows would fit: the choice wins over them
    rowsOf(40);

    const { sent } = await openPage("issues", { props: { sizes: SIZES }, storage: { "veridger.rows": "50" } });

    await waitFor(() => expect(toldRows()).toBe("50"));
    expect(sent).toHaveLength(0);
  }),
);

test("with no choice the rows of a page are those that the window shows", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8646", async () => {
  // twelve rows fit, so the size is ten
  rowsOf(40);

  const { sent } = await openPage("issues", { props: { sizes: SIZES } });

  await waitFor(() => expect(toldRows()).toBe("fit-10"));
  expect(sent).toHaveLength(0);
}));

test("a list answered with few rows finds that the window shows more, up to the rows of a list without a choice", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8923", async () => {
  const page = await sample("issues");
  // twenty-four rows of 20 pixels fit, then fifty-four of 9
  for (const height of [20, 9]) {
    forgetRows();
    rowsOf(height);

    const { sent } = await openPage(page, { props: { sizes: SIZES, paging: { ...(page.props.paging as object), limit: 10 } } });

    await waitFor(() => expect(toldRows(), `rows of ${height} pixels`).toBe(height === 20 ? "fit-15" : "fit-25"));
    expect(sent).toHaveLength(0);
  }
}));

test("a list that is a part of a page does not tell what the window shows of it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8924", async () => {
  // the results of a run: twelve rows would fit
  rowsOf(40);

  await openPage("test-run", { props: { sizes: SIZES } });

  // the rows are there to be measured
  const list = screen.getByRole("navigation", { name: t("paging.label") }).previousElementSibling!;
  expect(list.querySelector("tbody tr, :scope > li")).not.toBeNull();
  expect(toldRows()).toBeUndefined();
}));

test("a number of rows chosen before there was a cookie is told to the server when the console is loaded", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8925", async () => {
  // a page without a list, which tells the number by itself
  await openPage("attachments", { storage: { "veridger.rows": "15" } });

  expect(toldRows()).toBe("15");
}));

test("a chosen number of rows is remembered", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8647", async () => {
  const { user, sent } = await openPage("issues");
  await user.selectOptions(screen.getByRole("combobox", { name: t("paging.size") }), "50");
  expect(localStorage.getItem("veridger.rows")).toBe("50");
  expect(toldRows()).toBe("50");
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).toContain("limit=50");
}));

test(
  "a reset of the filters of the sessions clears the permissions too, also when they are the only filter",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8648", async () => {
    const page = await sample("grants");
    const { user, sent } = await openPage(page, { props: { filter: { ...(page.props.filter as object), scope: ["read"] } } });

  await user.click(screen.getByRole("button", { name: t("common.resetFilters") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).not.toContain("scope");
}));

test("the priority of the specifications is chosen from the priorities they have", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8649", async () => {
  const { user, sent } = await openPage("specs", { props: { priorities: ["P1", "urgent"] } });
  await user.click(screen.getByRole("button", { name: t("ui.moreFilters") }));
  const button = severalFilter(t("specs.priority"), within(await screen.findByRole("dialog", { name: t("ui.moreFilters") })));
  await user.click(button);
  const list = await screen.findByRole("menu");
  const words = [...within(list).getAllByRole("menuitem"), ...within(list).getAllByRole("menuitemcheckbox")].map((one) => one.textContent);
  expect(words).toEqual([t("common.any"), "P1", "urgent"]);
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.queryByRole("menu")).toBeNull());
  // what is sent is the value of each priority
  await choose(user, button, "P1", "urgent");
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(new URL(sent[0]!.url, "http://console.test").searchParams.getAll("priority")).toEqual(["P1", "urgent"]);
}));

test("a filter that is on says its name beside its value", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8650", async () => {
  const page = await sample("issues");
  await openPage(page, { props: { filter: { ...(page.props.filter as object), status: "OPEN" } } });
  const pill = severalFilter(t("common.status"));
  expect(pill.textContent).toContain(`${t("common.status")}: `);
}));

test(
  "the rail of a tablet names the group of a page of the other places with a text that exists",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8651", async () => {
    await openPage("passkeys", { device: "tablet" });
    const rail = screen.getByRole("navigation", { name: t("nav.bottom.label") });
    expect(within(rail).getByRole("list", { name: t("nav.group.system") })).toBeTruthy();
    expect(rail.innerHTML).not.toContain("nav.group.");
  }),
);

test("every text has the same placeholders in English and Korean", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8652", () => {
  const places = (text: string) => [...new Set([...text.matchAll(/\{(\d+)/g)].map((match) => match[1]))].sort().join();
  const korean: Record<string, string> = ko;
  const differ = Object.entries(en as Record<string, string>).filter(([key, text]) => places(text) !== places(korean[key] ?? ""));
  expect(differ.map(([key]) => key)).toEqual([]);
}));

test(
  "a theme that the browser cannot keep is still the chosen one, and the theme of the system is followed",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8653", () => {
    vi.spyOn(console, "error").mockReturnValue(undefined);
    const refuse = () => {
      throw new DOMException("blocked", "SecurityError");
    };
    const blocked = [
      vi.spyOn(Storage.prototype, "setItem").mockImplementation(refuse),
      vi.spyOn(Storage.prototype, "getItem").mockImplementation(refuse),
      vi.spyOn(Storage.prototype, "removeItem").mockImplementation(refuse),
    ];
    try {
      const chosen = renderHook(() => useTheme()).result;
      act(() => setTheme("dark"));
      expect(chosen.current).toBe("dark");
    } finally {
      for (const one of blocked) one.mockRestore();
      // the choice that the storage did not take stays with the module until one that it takes
      act(() => setTheme("system"));
    }

  let dark = false;
  let changed = () => {};
  vi.spyOn(window, "matchMedia").mockImplementation(
    () =>
      ({
        get matches() {
          return dark;
        },
        addEventListener: (_: string, listener: () => void) => (changed = listener),
        removeEventListener() {},
      }) as unknown as MediaQueryList,
  );
  const stop = followSystemTheme();
  act(() => setTheme("system"));
  expect(document.documentElement.dataset.theme).toBe("light");
  dark = true;
  changed();
  expect(document.documentElement.dataset.theme).toBe("dark");
  stop();
}));

test(
  "a row of the history keeps a long milestone name to one line and counts the others",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8654", async () => {
    const page = await sample("history");
    const [first] = (page.props.page as { items: { id: number }[] }).items;
    const long = "a very long name of a milestone ".repeat(8).trim();
    await openPage(page, { props: { itemMilestones: { [first!.id]: [long, "2.0.0", "1.9.0"] } } });

  // one line that ends in an ellipsis: a clamp of lines cut it without one in a cell that does not wrap
  expect(screen.getByText(long).className).toContain("truncate");
  expect(screen.getByText(t("tests.cases.milestonesMore", 2))).toBeTruthy();
}));

test("the small table of the projects of a session has no settings of its columns", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8655", async () => {
  await openPage("grants-session");
  const detail = screen.getByRole("region", { name: t("grants.detail.title") });
  expect(within(detail).getByRole("table")).toBeTruthy();
  expect(within(detail).queryByRole("button", { name: t("ui.columns.settings") })).toBeNull();
}));

test(
  "a phone keeps the parts of the OAuth page on one line and the others in a menu",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8656", async () => {
    const { user } = await openPage("oauth-clients", { device: "phone" });
    const parts = screen.getByRole("navigation", { name: t("oauth.sections") });
    expect(within(parts).getAllByRole("link")).toHaveLength(2);
    await user.click(screen.getAllByRole("button", { name: t("ui.more") }).find((button) => button.textContent === t("ui.more"))!);
    expect(await screen.findAllByRole("menuitem")).toHaveLength(5);
  }),
);

test(
  "a phone adds an item of a milestone from the head of the page, so the rows start higher",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8657", async () => {
    await openPage("ms-tasks", { device: "phone" });
    expect(screen.getByRole("button", { name: t("milestones.createItem", label("entity", "task")) })).toBeTruthy();
    expect(screen.queryByRole("button", { name: t("milestones.linkExisting", label("entity", "task")) })).toBeNull();
    expect(screen.queryByText(t("milestones.order.items"))).toBeNull();
  }),
);

test(
  "a list that its screen divides tells its number of rows once: beside the pager, or above a list that has none",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8721", async () => {
    const codes = await sample("codes");
    const projects = await sample("projects");
    const attributes = await sample("project-attributes");
    const many = (page: typeof codes, name: string, size: number, key: string) => {
      const [first] = page.props[name] as Record<string, unknown>[];
      return { [name]: Array.from({ length: size }, (_, index) => ({ ...first, [key]: `${String(first![key])}${index}` })) };
    };
    const lists = [
      { page: codes, rows: "codes", key: "code" },
      { page: projects, rows: "projects", key: "id" },
      { page: attributes, rows: "definitions", key: "name" },
    ];
    const count = (size: number) => screen.getByText(t("common.rowCount", size)).closest("output")!;

  for (const { page, rows, key } of lists) {
    await openPage(page, { props: many(page, rows, 20, key), storage: { "veridger.rows": "10" } });
    expect(screen.getByRole("navigation", { name: t("paging.label") }).textContent, rows).toContain(t("ui.rangeOf", "1–10", 20));
    expect(count(20).className, rows).toBe("sr-only");

    await openPage(page, { props: many(page, rows, 40, key), storage: { "veridger.rows": "50" } });
    expect(screen.queryByRole("navigation", { name: t("paging.label") }), rows).toBeNull();
    expect(count(40).className, rows).not.toBe("sr-only");
  }
}));
