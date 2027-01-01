// SPDX-License-Identifier: AGPL-3.0-or-later
// The search while a newer answer is awaited, links that keep what the person chose, and the room of the narrowest columns.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { expect, test, vi } from "vitest";
import { kit } from "@/devices/desktop/kit";
import { KitContext } from "@/devices/kit";
import { clampWidth, MIN_WIDTH } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { MilestoneProgress } from "@/pages/parts/milestones/progress";
import type { Readiness } from "@/pages/parts/milestones/model";
import { RecordTable } from "@/records/table";
import { Button } from "@/ui/button";
import { Markdown } from "@/ui/markdown";
import { dialog, openPage, sample, withProps } from "./page";

veridgerKind("UNIT");

const hit = (id: string, title: string) => ({ entity: "issue", id, title, state: "OPEN" });

/** Opens the search, looks for `first` and waits for its answer; the answer of any other words is held until `release`. */
async function searched(first: string, answers: Record<string, ReturnType<typeof hit>>) {
  let release!: () => void;
  const held = new Promise<void>((done) => (release = done));
  vi.spyOn(globalThis, "fetch").mockImplementation(async (address) => {
    const words = new URL(String(address), "http://console.test").searchParams.get("q")!;
    if (words !== first) await held;
    return Response.json({ items: [answers[words]], more: false });
  });
  const opened = await openPage("issues");
  const issue = await sample("issue");
  opened.answer(() => ({ page: issue }));
  fireEvent.keyDown(document.body, { key: "k", ctrlKey: true });
  const box = within(await screen.findByRole("dialog", { name: t("ui.find") }));
  await opened.user.click(box.getByRole("combobox", { name: t("ui.find") }));
  await opened.user.paste(first);
  await box.findByRole("option", { name: new RegExp(answers[first]!.title) });
  return { ...opened, box, release };
}

test(
  "words pasted over searched ones leave nothing of the old answer to Enter, which opens the new answer once it has come",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8872", async () => {
    const answers = { first: hit("STUDIO-I-0001", "Found first"), second: hit("STUDIO-I-0002", "Found second") };
    const { user, sent, box, release } = await searched("first", answers);

    await user.keyboard("{Control>}a{/Control}");
    await user.paste("second");
    expect(box.queryByRole("option", { name: /Found first/ })).toBeNull();
    expect(box.getByRole("status").textContent).not.toBe(t("ui.nothingFound"));
    await user.keyboard("{Enter}");
    expect(sent).toHaveLength(0);

    await act(async () => release());
    await box.findByRole("option", { name: /Found second/ });
    await user.keyboard("{Enter}");
    await waitFor(() => expect(sent.at(-1)?.url).toContain("/issues/STUDIO-I-0002"));
    expect(sent).toHaveLength(1);
  }),
);

test(
  "a changed last letter of the searched words leaves nothing of the old answer to Enter",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8873", async () => {
    const answers = { "I-1401": hit("STUDIO-I-1401", "The old one"), "I-1402": hit("STUDIO-I-1402", "The new one") };
    const { user, sent, box, release } = await searched("I-1401", answers);

    await user.keyboard("{Backspace}2{Enter}");
    expect(box.queryByRole("option", { name: /The old one/ })).toBeNull();
    expect(sent).toHaveLength(0);

    await act(async () => release());
    await box.findByRole("option", { name: /The new one/ });
    await user.keyboard("{Enter}");
    await waitFor(() => expect(sent.at(-1)?.url).toContain("/issues/STUDIO-I-1402"));
  }),
);

test(
  "the dialog that links a record offers no record of older words while newer ones are looked for",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8874", async () => {
    vi.spyOn(globalThis, "fetch").mockImplementation(async () =>
      Response.json([{ id: "STUDIO-I-0901", title: "Slow start", state: "OPEN", linked: false }]),
    );
    const { user } = await openPage("ms-issues");
    await user.click(screen.getByRole("button", { name: "Link an existing Issue…" }));
    const form = await dialog("Link an existing Issue");
    const search = within(form).getByRole("searchbox", { name: /Find by title or ID/ });
    await user.click(search);
    await user.paste("slow");
    await within(form).findByRole("radiogroup");

    await user.paste("er");
    expect(within(form).queryByRole("radiogroup")).toBeNull();
    await within(form).findByRole("radiogroup");
  }),
);

test(
  "the links that switch the rows of a list keep the number of rows that the address gives",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8876", async () => {
    const limitsOf = async (name: string, links: () => HTMLElement[]) => {
      const page = await sample(name);
      await openPage({ ...page, url: `${page.url}&limit=10` });
      return links().map((link) => new URL(link.getAttribute("href")!, "http://console.test").searchParams.get("limit"));
    };
    const tabs = (list: string) => () => within(screen.getByRole("navigation", { name: list })).getAllByRole("link");

    for (const limits of [
      await limitsOf("reviews", tabs(t("reviews.show"))),
      await limitsOf("verifications", tabs(t("verifications.show"))),
      await limitsOf("ms-issues", tabs(t("milestones.contentTabs"))),
    ]) {
      expect(limits.length).toBeGreaterThan(1);
      expect(new Set(limits)).toEqual(new Set(["10"]));
    }

    const limitOf = (name: string) =>
      new URL(screen.getByRole("link", { name }).getAttribute("href")!, "http://console.test").searchParams.get("limit");
    const cases = await sample("ms-cases");
    const empty = { ...cases, url: `${cases.url}&limit=10` };
    for (const [props, name] of [
      [{ cases: [] }, t("milestones.none.showAll", 65)],
      [{ cases: [], shown: { ...(cases.props.shown as object), q: "x" }, q: "x" }, t("milestones.none.reset")],
      [{ dropped: 1 }, t("milestones.dropped.show")],
    ] as const) {
      await openPage(withProps(empty, props));
      expect(limitOf(name), name).toBe("10");
    }

    const issues = await sample("ms-issues");
    const milestone = { ...(issues.props.milestone as object), unverifiedIssues: 1 };
    await openPage(withProps({ ...issues, url: `${issues.url}&limit=10` }, { milestone }));
    expect(limitOf(t("milestones.unverified.issue", 1))).toBe("10");
  }),
);

test(
  "a link among the words that name what is left out of a milestone has a line under it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8877", async () => {
    const page = await sample("ms-issues");
    const milestone = { ...(page.props.milestone as object), closedUnverified: 1, unverifiedIssues: 1 };
    await openPage(withProps(page, { milestone }));

    expect(screen.getByRole("link", { name: t("milestones.unverified.issue", 1) }).classList).toContain("underline");

    const record = await sample("adr");
    const adr = record.props.adr as { chain: object };
    const superseded = { ...adr, supersededBy: "STUDIO-ADR-0002", chain: { ...adr.chain, current: "STUDIO-ADR-0003" } };
    await openPage(withProps(record, { adr: superseded }));
    for (const name of [t("adr.supersededView", "STUDIO-ADR-0002"), "STUDIO-ADR-0003"]) {
      expect(screen.getByRole("link", { name }).classList, name).toContain("underline");
    }

    const owner = (id: number) => ({ id, target: "ISSUE", targetId: `STUDIO-I-000${id}`, targetTitle: null });
    await openPage(withProps(await sample("attachment-details"), { owners: [owner(1), owner(2)] }));
    expect(screen.getByRole("link", { name: t("deliverable.title", 2) }).classList).toContain("underline");
  }),
);

test(
  "a filled button has a border, which a high contrast theme shows where it takes the background away",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8878", () => {
    render(
      <KitContext value={kit}>
        <Button look="primary">primary</Button>
        <Button look="danger">danger</Button>
      </KitContext>,
    );
    for (const name of ["primary", "danger"]) {
      expect([...screen.getByRole("button", { name }).classList], name).toEqual(expect.arrayContaining(["border", "border-transparent"]));
    }
  }),
);

/** How the state column differs from a head that starts at the left and does not sort. */
type State = { align?: "end"; sort?: { href: string; ariaSort: string | null } };

/** A list of a name, a state and, on request, a column that gives way first, with the widths that the browser has kept. */
function table(kept: string, { actions = false, extra = false, tall = false, only = false, state = {} as State } = {}) {
  localStorage.setItem("veridger.columns.room", kept);
  return render(
    <KitContext value={kit}>
      <RecordTable
        name="room"
        label="Room"
        top="top-0"
        tall={tall}
        rows={[{ id: 1 }]}
        rowKey={(row) => row.id}
        columns={[
          { key: "name", header: "Name", main: true, cell: () => "one" },
          ...(only ? [] : [{ key: "state", header: "State", essential: true, cell: () => "open", ...state }]),
          ...(extra ? [{ key: "extra", header: "Extra", largeOnly: true, cell: () => "more" }] : []),
        ]}
        actions={actions ? () => [] : undefined}
        item={() => ({ title: "one" })}
        empty={null}
      />
    </KitContext>,
  );
}

/** The width of the table, of its columns, and what stands in the heads. */
function laidOut() {
  const settings = screen.getByRole("button", { name: /^Column settings/ }).closest("th")!;
  return {
    width: screen.getByRole("table").getAttribute("width"),
    columns: [...document.querySelectorAll("col")].map((col) => col.getAttribute("width")),
    ownColumn: !settings.hasAttribute("data-column"),
    settingsClasses: [...settings.classList],
  };
}

test(
  "the button of the columns takes a column of its own where the last one is too narrow to hold it beside its head",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8879", () => {
    const narrow = table(`name~300.state~${MIN_WIDTH}`);
    expect(laidOut()).toMatchObject({ width: "404", columns: ["300", "56", null], ownColumn: true });
    narrow.unmount();

    table("name~300.state~200").unmount();

    // the least width that holds the head and the button, and one pixel less: a head that does not sort, at either edge, one
    // that sorts where a finger presses it, and the only head of a row, whose left inset is wider
    const sort = { href: "/rooms", ariaSort: null };
    for (const [least, column, options] of [
      [84, "state", {}],
      [68, "state", { state: { align: "end" as const } }],
      [144, "state", { tall: true, state: { sort } }],
      [88, "name", { only: true }],
    ] as const) {
      for (const size of [least, least - 1]) {
        const shown = table(column === "name" ? `name~${size}` : `name~300.state~${size}`, options);
        expect(laidOut().ownColumn, `${column} of ${size}`).toBe(size < least);
        shown.unmount();
      }
    }

    // with columns left out the button says so in words: the width that it has counts, not that of the column at the end
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(500);
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(function (this: HTMLElement) {
      return this.tagName === "BUTTON" ? 80 : 700;
    });
    const beside = table("name~300.state~150", { extra: true });
    expect(laidOut()).toMatchObject({ width: "450", columns: ["300", "150", null], ownColumn: false });
    beside.unmount();

    table("name~300.state~130", { extra: true });
    expect(laidOut().ownColumn).toBe(true);
  }),
);

test(
  "the column at the end and the width of the table take one width for the button that says how many columns are left out",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8880", () => {
    // a box of 500 that the chosen widths of 600 overflow, so that the column without one is left out
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(500);
    let button = 80;
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(function (this: HTMLElement) {
      return this.tagName === "BUTTON" ? button : 700;
    });

    const plain = table("name~300.state~300", { extra: true });
    const pinned = laidOut();
    expect(pinned).toMatchObject({ width: "712", columns: ["300", "300", null], ownColumn: true });
    // its own width would override what the sum of the table leaves to the column
    expect(pinned.settingsClasses).not.toContain("w-12");
    plain.unmount();

    const withActions = table("name~300.state~300", { actions: true, extra: true });
    expect(laidOut()).toMatchObject({ width: "712", columns: ["300", "300", null, "112"] });
    withActions.unmount();

    // in large text the words take more than the usual width, and the button must not stand out of its column
    button = 184;
    table("name~300.state~300", { actions: true, extra: true });
    expect(laidOut()).toMatchObject({ width: "800", columns: ["300", "300", null, "200"] });
  }),
);

test(
  "a width is rounded up to a whole pixel and is never under the least one",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8881", () => {
    expect(clampWidth(100.1)).toBe(101);
    expect(clampWidth(1)).toBe(MIN_WIDTH);
  }),
);

test(
  "a value takes more lines in a column of a chosen width, and stays on one where the browser chooses the widths",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8882", async () => {
    const value = () => screen.getByRole("cell", { name: "open" }).classList;
    const chosen = table("");
    expect(value()).toContain("whitespace-nowrap");
    expect(value()).not.toContain("whitespace-normal");
    chosen.unmount();

    table("");
    act(() => screen.getByRole("slider", { name: t("ui.columns.resize", "State") }).focus());
    await userEvent.setup().keyboard("{ArrowRight}");
    expect(value()).toContain("whitespace-normal");
    expect(value()).not.toContain("whitespace-nowrap");
  }),
);

test(
  "the title of a link in a text shows no character that cannot be seen",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8883", () => {
    render(<Markdown text={'[there](https://example.com "a\u202eb") [here](/issues "c\u202ed")'} />);
    expect(screen.getByRole("link", { name: "there" }).getAttribute("title")).toBe("ab");
    expect(screen.getByRole("link", { name: "here" }).getAttribute("title")).toBe("cd");
  }),
);

test(
  "the dot between two parts of the progress goes with the part after it, whose room of the dot is cut off at the start of a line",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8884", () => {
    const counts = { items: 3, closedUnverified: 0, verifiedItems: 1, reportedItems: 1, unworkedItems: 1, testsTotal: 0 };
    render(<MilestoneProgress m={counts as Readiness} />);

    const dots = [...screen.getByRole("img").parentElement!.querySelectorAll('[aria-hidden="true"]')].filter((one) => one.textContent === "·");
    expect(dots.map((dot) => dot.parentElement!.textContent)).toEqual([
      `·${t("milestones.items.reported", 1)}`,
      `·${t("milestones.items.unworked", 1)}`,
    ]);
  }),
);
