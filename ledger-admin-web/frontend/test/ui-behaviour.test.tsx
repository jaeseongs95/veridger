// SPDX-License-Identifier: AGPL-3.0-or-later
// What the shared controls promise at the keyboard, with an input method, without storage and with addresses from the data.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { setTheme } from "@/lib/theme";
import { dialog, openPage, sample } from "./page";

veridgerKind("CLI");

test(
  "a letter being composed keeps a dialog open, and once it is done Escape closes the dialog and Enter sends it",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1667", async () => {
    const { user, sent } = await openPage("codes");
    const open = async () => {
      await user.click(screen.getByRole("button", { name: t("codes.modal.addTitle") }));
      const editor = await dialog(t("codes.modal.addTitle"));
      return within(editor).getByRole("textbox", { name: t("codes.nameKo") });
    };

    const name = await open();
    name.focus();
    fireEvent.compositionStart(name);
    fireEvent.keyDown(name, { key: "Escape", isComposing: true });
    expect(screen.queryByRole("dialog")).not.toBeNull();
    // the input tells that the composition is over a moment after its end, by a timer: that moment is passed here
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "requestAnimationFrame", "cancelAnimationFrame"] });
    fireEvent.compositionEnd(name);
    await act(() => vi.advanceTimersByTimeAsync(20));
    vi.useRealTimers();
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    (await open()).focus();
    await user.keyboard("{Enter}");
    await waitFor(() => expect(sent).toHaveLength(1));
  }),
);

test(
  "in the open menu of a phone the Tab key stays inside the menu",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1674", async () => {
    const { user } = await openPage("issues", { device: "phone" });
    await user.click(screen.getByRole("button", { name: t("nav.bottom.menu") }));
    const menu = await dialog(t("nav.bottom.menu"));
    const reached = new Set<Element>();
    const links = within(menu).getAllByRole("link").length;

    for (let press = 0; press < 2 * (links + 10); press += 1) {
      await user.tab();
      await waitFor(() => expect(menu.contains(document.activeElement)).toBe(true));
      reached.add(document.activeElement!);
    }
    for (const link of within(menu).getAllByRole("link")) expect(reached.has(link), link.textContent ?? "").toBe(true);
  }),
);

test(
  "a row of the attention list links to its record, and nothing when its record has no page, and never out of the console",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1651", async () => {
    const page = await sample("overview");
    const counts = page.props.console as { attentionItems: Record<string, unknown>[] };
    const [first] = counts.attentionItems;
    const items = [
      first,
      { ...first, entity: "mystery", id: "M-1", title: "A record without a page" },
      { ...first, entity: "issue", id: "//elsewhere.example/x", title: "An odd number" },
    ];
    await openPage({ ...page, props: { ...page.props, console: { ...counts, attentionItems: items } } });
    const target = (name: string) =>
      new URL(screen.getByRole("link", { name: (text) => text.includes(name) }).getAttribute("href")!, location.origin);

    const record = target(first!.title as string);
    expect(record.pathname + record.search).toBe(`/tasks/detail?id=${first!.id as string}`);
    expect(screen.queryByRole("link", { name: (text) => text.includes("A record without a page") })).toBeNull();
    expect(screen.getByRole("table").textContent).toContain("A record without a page");
    const odd = target("An odd number");
    expect(odd.origin).toBe(location.origin);
    expect(odd.pathname).toBe("/issues/%2F%2Felsewhere.example%2Fx");
  }),
);

test(
  "without a storage to use the theme is still set and changed, and the project can still be switched",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1652", async () => {
    const blocked = () => {
      throw new DOMException("the storage is blocked", "SecurityError");
    };
    const spies = [
      vi.spyOn(Storage.prototype, "getItem"),
      vi.spyOn(Storage.prototype, "setItem"),
      vi.spyOn(Storage.prototype, "removeItem"),
    ];
    spies.forEach((spy) => spy.mockImplementation(blocked));
    try {
      const { user, sent } = await openPage("issues");
      const choose = async (menu: string, item: string) => {
        await user.click(screen.getByRole("button", { name: menu }));
        await user.click(await screen.findByRole("menuitem", { name: item }));
      };

      await choose(t("ui.account"), t("theme.dark"));
      expect(document.documentElement.dataset.theme).toBe("dark");
      await choose(t("ui.account"), t("theme.light"));
      expect(document.documentElement.dataset.theme).toBe("light");
      await choose("스튜디오 편집기", "결제 정산 서비스");
      await waitFor(() => expect(sent).toHaveLength(1));
      expect(sent[0]!.url).toContain("project=PAYMENTS");
    } finally {
      spies.forEach((spy) => spy.mockRestore());
      // a choice that the storage did not take stays with the module: one that it takes ends that for the tests after this one
      act(() => setTheme("system"));
    }
  }),
);

test(
  "the name of a dialog that is too long for its place is reached by the keyboard, and one that fits is no stop of the Tab key",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1750", async () => {
    const heading = async () => {
      const { user } = await openPage("codes");
      await user.click(screen.getByRole("button", { name: t("codes.modal.addTitle") }));
      return within(await dialog(t("codes.modal.addTitle"))).getByRole("heading", { name: t("codes.modal.addTitle") });
    };
    expect((await heading()).tabIndex).toBe(-1);

    const tall = vi.spyOn(Element.prototype, "scrollHeight", "get").mockReturnValue(100);
    try {
      expect((await heading()).tabIndex).toBe(0);
    } finally {
      tall.mockRestore();
    }
  }),
);

test(
  "the content of a dialog that is longer than its place is reached by the keyboard under the name of the dialog, and one that fits is no stop",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1753", async () => {
    const opened = async () => {
      const { user } = await openPage("codes");
      await user.click(screen.getByRole("button", { name: t("codes.modal.addTitle") }));
      return within(await dialog(t("codes.modal.addTitle")));
    };
    expect((await opened()).queryByRole("group", { name: t("codes.modal.addTitle") })).toBeNull();

    const tall = vi.spyOn(Element.prototype, "scrollHeight", "get").mockReturnValue(100);
    try {
      const content = (await opened()).getByRole("group", { name: t("codes.modal.addTitle") });
      expect(content.tabIndex).toBe(0);
      expect(content.classList.contains("outline-none")).toBe(false);
    } finally {
      tall.mockRestore();
    }

    // content that comes after the dialog has opened makes it longer as well
    const later = (await opened()).getByRole("heading", { name: t("codes.modal.addTitle") }).closest("header")!.nextElementSibling!;
    expect(later.getAttribute("role")).toBeNull();
    const grown = vi.spyOn(Element.prototype, "scrollHeight", "get").mockReturnValue(100);
    const more = document.createElement("p");
    try {
      later.append(more);
      await waitFor(() => expect(later.getAttribute("role")).toBe("group"));
    } finally {
      more.remove();
      grown.mockRestore();
    }
  }),
);

test(
  "the link to the milestone among the words over the tests of a record is told by its line too, not by its color alone",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1751", async () => {
    const { user } = await openPage("task");
    await user.click(screen.getByRole("button", { name: /^Tests/ }));
    const tests = await screen.findByRole("dialog");
    expect(within(tests).getByRole("link", { name: "2.0.1" }).classList.contains("underline")).toBe(true);
  }),
);

test(
  "the word of a copy in a cell of a list is not cut by its cell",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1752", async () => {
    const passkey = { credentialId: "a", label: "laptop", fingerprint: "1323 FD7C 68ED B367", registeredAt: "2026-12-01T00:00:00Z" };
    const { user } = await openPage("passkeys", { props: { passkeys: [passkey] } });
    const [copy] = within(screen.getByRole("table")).getAllByRole("button", { name: new RegExp(`^${t("common.copy")}: `) });
    const cell = copy!.closest("td")!;
    // the cell cuts what is too long for it, except while the word stands
    expect(cell.classList.contains("overflow-hidden")).toBe(true);
    expect(cell.matches(":has(output:not(:empty))")).toBe(false);

    await user.click(copy!);

    await waitFor(() => expect(cell.matches(":has(output:not(:empty))")).toBe(true));
    expect(cell.classList.contains("has-[output:not(:empty)]:overflow-visible")).toBe(true);
  }),
);

test(
  "the head of the actions keeps no width of its own over two columns once a width is chosen, so a list is as wide as its widths",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1754", async () => {
    localStorage.clear();
    try {
      const { user } = await openPage("milestones");
      const actions = () => screen.getByRole<HTMLTableCellElement>("columnheader", { name: t("ui.actions") });
      const ownWidth = () => [...actions().classList].filter((name) => /^w-/.test(name));
      expect(actions().colSpan).toBe(1);
      expect(ownWidth()).toHaveLength(1);

      await user.click(within(actions()).getByRole("button"));
      const settings = await screen.findByRole("dialog", { name: t("ui.columns.settings") });
      await user.click(within(settings).getAllByRole("button", { name: new RegExp(`^${t("ui.columns.wider", ".*")}$`) })[0]!);

      expect(actions().colSpan).toBe(2);
      expect(ownWidth()).toEqual([]);
    } finally {
      localStorage.clear();
    }
  }),
);
