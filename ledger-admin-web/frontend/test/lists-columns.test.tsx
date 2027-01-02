// SPDX-License-Identifier: AGPL-3.0-or-later
// The order and the widths of the columns of a list, which a person chooses and the browser keeps.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, render, renderHook, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { MIN_WIDTH, useColumns } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { RecordTable } from "@/records/table";
import { openPage, columnsOfAHundredPixels } from "./page";

veridgerKind("UNIT");

const KEYS = ["title", "id", "status", "owner"];
const heads = () => screen.getAllByRole("columnheader").map((head) => head.getAttribute("aria-label") ?? head.textContent);
const columnsOf = (name: string, keys = KEYS) => renderHook(() => useColumns(name, keys)).result;

beforeEach(() => localStorage.clear());
afterEach(() => vi.restoreAllMocks());

test(
  "the order and the widths of the columns are kept for each list and can be given back",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8452", async () => {
    const { user } = await openPage("issues");
    const before = heads();
    const [first, second] = before as [string, string];

    await user.click(screen.getByRole("button", { name: t("ui.columns.settings") }));
    const settings = await screen.findByRole("dialog", { name: t("ui.columns.settings") });
    const button = (action: string, column: string) => within(settings).getByRole("button", { name: t(`ui.columns.${action}`, column) });
    await user.click(button("backward", first));
    expect(heads()).toEqual([second, first, ...before.slice(2)]);
    expect(document.activeElement, "the button that was pressed keeps the focus").toBe(button("backward", first));
    await user.click(button("wider", second));

    // another place that shows the list starts from what was kept, another list does not
    const kept = localStorage.getItem("veridger.columns.issues")!;
    const keys = kept.split(".").map((piece) => piece.split("~")[0]!);
    const again = columnsOf("issues", [keys[1]!, keys[0]!, ...keys.slice(2)]);
    expect(again.current.order).toEqual(keys);
    expect(again.current.widths[keys[0]!]).toBe(MIN_WIDTH + 16);
    expect(columnsOf("tasks").current).toMatchObject({ order: KEYS, widths: {}, changed: false });

    await user.click(within(settings).getByRole("button", { name: t("ui.columns.reset") }));
    expect(heads()).toEqual(before);
    expect(localStorage.getItem("veridger.columns.issues")).toBeNull();
  }),
);

test(
  "a broken layout, and columns that are new or gone, do not break the list",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8453", () => {
    const read = (raw: string, keys = KEYS) => {
      localStorage.setItem("veridger.columns.specs", raw);
      const { order, widths } = columnsOf("specs", keys).current;
      return { order, widths };
    };

    for (const broken of ["", "...", "~120", "{}", "title~abc", "gone~90", "constructor.__proto__~70"]) {
      expect(read(broken), broken).toEqual({ order: KEYS, widths: {} });
    }
    expect(read("status~120.gone~90.title.status~300"), "a column that is gone and a second mention are left out").toEqual({
      order: ["status", "owner", "title", "id"],
      widths: { status: 120 },
    });
    expect(
      read("owner.status.id.title", ["title", "id", "new", "status", "owner"]).order,
      "a new column follows the one before it",
    ).toEqual(["owner", "status", "id", "new", "title"]);
    expect(read("title~1.id~99999").widths, "a column is as wide as the person made it").toEqual({ title: MIN_WIDTH, id: 99999 });
    expect(read(`title~${"9".repeat(400)}.id~90`).widths, "a number too long to be one is no width").toEqual({ id: 90 });
  }),
);

test(
  "a browser that keeps nothing still lets the columns be changed while the page is open",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8503", () => {
    const told = vi.spyOn(console, "error").mockReturnValue(undefined);
    const refuse = () => {
      throw new DOMException("blocked", "SecurityError");
    };
    const set = vi.spyOn(Storage.prototype, "setItem").mockImplementation(refuse);
    const columns = columnsOf("adrs");
    try {
      act(() => columns.current.move("owner", 0));
      expect(columns.current.order).toEqual(["owner", "title", "id", "status"]);
      expect(told).toHaveBeenCalled();
    } finally {
      set.mockRestore();
      told.mockRestore();
      // what the storage did not take stays with the module: a write that it takes ends that for the tests after this one
      act(() => columns.current.reset());
    }
  }),
);

test(
  "the edge of a head changes the width with the arrow keys, and Home gives the column its own width back",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8504", async () => {
    const { user } = await openPage("issues");
    const title = t("col.title");
    const edge = () => screen.getByRole<HTMLInputElement>("slider", { name: t("ui.columns.resize", title) });
    const width = () => Number(edge().value);

  act(() => edge().focus());
  await user.keyboard("{ArrowRight}{ArrowRight}");
  expect(width()).toBe(MIN_WIDTH + 32);
  await user.keyboard("{ArrowLeft}");
  expect(width()).toBe(MIN_WIDTH + 16);
  await user.keyboard("{Home}");
  expect(localStorage.getItem("veridger.columns.issues")).not.toContain("title~");
}));

test(
  "the column settings name the columns that a list leaves out, show one on request and keep that choice",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8606", async () => {
    columnsOfAHundredPixels();
    const told = () => screen.getByRole("button", { name: /^Column settings/ });
    const { user } = await openPage("issues", { device: "tablet" });
    const left = Number(/\d+/.exec(told().getAttribute("aria-label")!)![0]);
    expect(left).toBeGreaterThan(0);
    expect(told().getAttribute("aria-label")).toBe(t("ui.columns.settingsLeft", left));

    await user.click(told());
    const settings = await screen.findByRole("dialog", { name: t("ui.columns.settings") });
    const named = () =>
      within(within(settings).getByRole("region", { name: t("ui.columns.left") }))
        .getAllByRole("listitem")
        .map((item) => item.textContent!);
    expect(named()).toHaveLength(left);
    const column = named()[0]!;
    expect(heads()).not.toContain(column);
    const press = (action: string) => user.click(within(settings).getByRole("button", { name: t(`ui.columns.${action}`, column) }));
    await press("show");
    expect(heads(), "a column that the person asks for is shown, and another leaves room for it").toContain(column);
    expect(document.activeElement, "the focus goes with the column").toBe(
      within(settings).getByRole("button", { name: t("ui.columns.leaveOut", column) }),
    );

    expect(
      localStorage.getItem("veridger.columns.issues"),
      "the browser keeps the choice for another place that shows the list",
    ).not.toBeNull();
    await press("leaveOut");
    expect(heads()).not.toContain(column);
    expect(localStorage.getItem("veridger.columns.issues")).toBeNull();
  }),
);

test(
  "the button of the columns takes no column of its own until chosen widths make the list scroll sideways, and then only it stays at the right edge",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8699", async () => {
    const settings = () => screen.getByRole("button", { name: /^Column settings/ }).closest("th")!;
    const heads = () => screen.getAllByRole("columnheader");

  await openPage("issues", { device: "tablet" });
  expect(settings()).toBe(heads().at(-1));
  expect(settings().hasAttribute("data-column"), "it shares the last head of the data").toBe(true);
  expect(heads().every((head) => head.hasAttribute("data-column"))).toBe(true);

  // every column gets a chosen width that together is far more than the box
  const chosen = heads().map((head) => `${head.getAttribute("data-column")}~300`).join(".");
  vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(500);
  await openPage("issues", { device: "tablet", storage: { "veridger.columns.issues": chosen } });
  for (const head of heads().filter((one) => one.hasAttribute("data-column"))) {
    expect(head.classList.contains("right-0"), head.getAttribute("aria-label")!).toBe(false);
  }
  expect(settings()).toBe(heads().at(-1));
  expect(settings().hasAttribute("data-column"), "the button has a head of its own").toBe(false);
  expect(settings().classList.contains("right-0")).toBe(true);
  // the rows draw their cell below that head
  expect(document.querySelector("tbody tr")!.className).toContain("after:table-cell");
}));

test(
  "a list whose width changes with the place of the button of the columns settles",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8706", async () => {
    // as in a browser at the edge of its box: a pixel too wide with the button in the last head, and a few pixels narrower
    // without it, when the button has a column of its own
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(500);
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(function (this: HTMLElement) {
      if (this instanceof HTMLTableElement) return this.querySelector("thead th:not([data-column])") ? 544 : 501;
      return this instanceof HTMLTableCellElement && !this.hasAttribute("data-column") ? 48 : 0;
    });
    await openPage("issues", { device: "tablet" });

  // the widths are the browser's, so no column is made for the button: it stands above the box, where scrolling does not move it
  expect(screen.getAllByRole("columnheader").every((head) => head.hasAttribute("data-column"))).toBe(true);
  expect(screen.getByRole("button", { name: /^Column settings/ }).closest("table")).toBeNull();
}));

test("what a head says lies over the edge that changes the width of its column", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8705", async () => {
  await openPage("history");

  const heads = screen.getAllByRole("columnheader").filter((head) => head.hasAttribute("data-column"));
  expect(heads.some((head) => within(head).queryByRole("link")), "a head that sorts").toBe(true);
  for (const head of heads) {
    const name = head.getAttribute("aria-label")!;
    // the link that sorts, or the words of the head
    const said = within(head).queryByRole("link") ?? within(head).getByText(name);
    const over = said.closest(".z-1");
    expect(over && head.contains(over) && over.classList.contains("relative"), name).toBe(true);
  }
}));

test(
  "the cell that the style draws after chosen widths has the corner of the head, and the last column of data has not",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8700", async () => {
    const user = userEvent.setup();
    const view = render(
      <RecordTable
        name="corner"
        label="Corner"
        plain
        top="top-0"
        rows={[{ id: 1 }]}
        rowKey={(row) => row.id}
        columns={[
          { key: "title", header: "Title", main: true, cell: () => "one" },
          { key: "state", header: "State", cell: () => "open" },
        ]}
        item={() => ({ title: "one" })}
        empty={null}
      />,
    );
    act(() => screen.getByRole("slider", { name: t("ui.columns.resize", "State") }).focus());
    await user.keyboard("{ArrowRight}");

  const last = screen.getAllByRole("columnheader").at(-1)!;
  const row = last.parentElement!.className.split(" ");
  expect(row).toContain("after:table-cell");
  expect(row).toContain("after:rounded-tr-lg");
  // `after:last:` asks for a last child of a pseudo element, which no browser matches
  expect(row.filter((one) => one.startsWith("after:last:"))).toEqual([]);
  expect(last.classList.contains("last:rounded-tr-lg")).toBe(false);
  view.unmount();
}));

test(
  "a column that fits the room of a list comes back also when a wider one that was left out after it does not fit",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8829", () => {
    // a box of 300: beside the name of 176 there is room for the narrow column, not for the wide one; the mocked name has no least
    // width, so it is as wide as the room to spare
    const widths: Record<string, number> = { name: 176, wide: 200, narrow: 50 };
    const sum = (table: Element) =>
      [...table.querySelectorAll("th[data-column]")].reduce((all, head) => all + widths[head.getAttribute("data-column")!]!, 0);
    const box = (width: number) => ({ width, height: 20, top: 0, left: 0, right: width, bottom: 20, x: 0, y: 0, toJSON: () => null });
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(function (this: HTMLElement) {
      return this instanceof HTMLTableElement ? sum(this) : 0;
    });
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(300);
    const style = window.getComputedStyle.bind(window);
    vi.spyOn(window, "getComputedStyle").mockImplementation((element, part) =>
      element.hasAttribute("data-main") ? ({ minWidth: "0px" } as CSSStyleDeclaration) : style(element, part),
    );
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      if (this.hasAttribute("data-main")) return box(300 - sum(this.closest("table")!));
      return box(widths[this.getAttribute("data-column") ?? ""] ?? 0);
    });
    render(
      <RecordTable
        name="fits"
        label="Fits"
        top="top-0"
        rows={[{ id: 1 }]}
        rowKey={(row) => row.id}
        columns={[
          { key: "name", header: "Name", main: true, cell: () => "one" },
          { key: "wide", header: "Wide", largeOnly: true, cell: () => "two" },
          { key: "narrow", header: "Narrow", largeOnly: true, cell: () => "three" },
        ]}
        item={() => ({ title: "one" })}
        empty={null}
      />,
    );
    expect(heads().filter((head) => head === "Name" || head === "Wide" || head === "Narrow")).toEqual(["Name", "Narrow"]);
  }),
);

test(
  "a column that lengthens the page until its scroll bar takes the room of that column stays out, and the list comes to rest",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8840", () => {
    const widths: Record<string, number> = { name: 190, extra: 100 };
    const shown = () => document.querySelector('th[data-column="extra"]') !== null;
    // the scroll bar of the longer page takes 15 of the 300
    const room = () => (shown() ? 285 : 300);
    const sum = () => 190 + (shown() ? 100 : 0);
    const box = (width: number) => ({ width, height: 20, top: 0, left: 0, right: width, bottom: 20, x: 0, y: 0, toJSON: () => null });
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(sum);
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockImplementation(room);
    const style = window.getComputedStyle.bind(window);
    vi.spyOn(window, "getComputedStyle").mockImplementation((element, part) =>
      element.hasAttribute("data-main") ? ({ minWidth: "0px" } as CSSStyleDeclaration) : style(element, part),
    );
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
      return box(this.hasAttribute("data-main") ? room() - sum() : (widths[this.getAttribute("data-column") ?? ""] ?? 0));
    });
    render(
      <RecordTable
        name="rests"
        label="Rests"
        top="top-0"
        rows={[{ id: 1 }]}
        rowKey={(row) => row.id}
        columns={[
          { key: "name", header: "Name", main: true, cell: () => "one" },
          { key: "extra", header: "Extra", largeOnly: true, cell: () => "two" },
        ]}
        item={() => ({ title: "one" })}
        empty={null}
      />,
    );
    expect(heads()).toContain("Name");
    expect(heads()).not.toContain("Extra");
  }),
);
