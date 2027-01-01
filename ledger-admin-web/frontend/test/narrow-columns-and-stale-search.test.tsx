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
import { holdComposingEnter } from "@/lib/ime";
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
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH01", async () => {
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
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH02", async () => {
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
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH03", async () => {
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
  "an Enter that tells of a composition by its key code alone is held back",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH04", () => {
    render(<input aria-label="words" onKeyDown={holdComposingEnter} />);
    const input = screen.getByRole("textbox", { name: "words" });
    expect(fireEvent.keyDown(input, { key: "Enter", keyCode: 229 })).toBe(false);
    expect(fireEvent.keyDown(input, { key: "Enter", keyCode: 13 })).toBe(true);
  }),
);

test(
  "the links that switch the rows of a list keep the number of rows that the address gives",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH05", async () => {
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
  }),
);

test(
  "a link among the words that name what is left out of a milestone has a line under it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH06", async () => {
    const page = await sample("ms-issues");
    const milestone = { ...(page.props.milestone as object), closedUnverified: 1, unverifiedIssues: 1 };
    await openPage(withProps(page, { milestone }));

    expect(screen.getByRole("link", { name: t("milestones.unverified.issue", 1) }).classList).toContain("underline");
  }),
);

test(
  "a filled button has a border, which a high contrast theme shows where it takes the background away",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH07", () => {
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

/** A list of a name, a state and, on request, a column that gives way first, with the widths that the browser has kept. */
function table(kept: string, { actions = false, extra = false } = {}) {
  localStorage.setItem("veridger.columns.room", kept);
  return render(
    <KitContext value={kit}>
      <RecordTable
        name="room"
        label="Room"
        top="top-0"
        rows={[{ id: 1 }]}
        rowKey={(row) => row.id}
        columns={[
          { key: "name", header: "Name", main: true, cell: () => "one" },
          { key: "state", header: "State", essential: true, cell: () => "open" },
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
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH08", () => {
    const narrow = table(`name~300.state~${MIN_WIDTH}`);
    expect(laidOut()).toMatchObject({ width: "404", columns: ["300", "56", null], ownColumn: true });
    narrow.unmount();

    table("name~300.state~200");
    expect(laidOut()).toMatchObject({ width: "500", columns: ["300", "200", null], ownColumn: false });
  }),
);

test(
  "the column at the end and the width of the table take one width for the button that says how many columns are left out",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH09", () => {
    // a box of 500 that the chosen widths of 600 overflow, so that the column without one is left out
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(500);
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockReturnValue(700);

    const plain = table("name~300.state~300", { extra: true });
    const pinned = laidOut();
    expect(pinned).toMatchObject({ width: "712", columns: ["300", "300", null], ownColumn: true });
    // its own width would override what the sum of the table leaves to the column
    expect(pinned.settingsClasses).not.toContain("w-12");
    plain.unmount();

    table("name~300.state~300", { actions: true, extra: true });
    expect(laidOut()).toMatchObject({ width: "712", columns: ["300", "300", null, "112"] });
  }),
);

test(
  "a width is rounded up to a whole pixel and is never under the least one",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH10", () => {
    expect(clampWidth(100.1)).toBe(101);
    expect(clampWidth(1)).toBe(MIN_WIDTH);
  }),
);

test(
  "a value takes more lines in a column of a chosen width, and stays on one where the browser chooses the widths",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH11", async () => {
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
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH12", () => {
    render(<Markdown text={'[there](https://example.com "a\u202eb") [here](/issues "c\u202ed")'} />);
    expect(screen.getByRole("link", { name: "there" }).getAttribute("title")).toBe("ab");
    expect(screen.getByRole("link", { name: "here" }).getAttribute("title")).toBe("cd");
  }),
);

test(
  "the dot between two parts of the progress goes with the part after it, whose room of the dot is cut off at the start of a line",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWH13", () => {
    const counts = { items: 3, closedUnverified: 0, verifiedItems: 1, reportedItems: 1, unworkedItems: 1, itemTestsTotal: 0, testsTotal: 0 };
    render(<MilestoneProgress m={counts as Readiness} />);

    const dots = [...screen.getByRole("img").parentElement!.querySelectorAll('[aria-hidden="true"]')].filter((one) => one.textContent === "·");
    expect(dots.map((dot) => dot.parentElement!.textContent)).toEqual([
      `·${t("milestones.items.reported", 1)}`,
      `·${t("milestones.items.unworked", 1)}`,
    ]);
  }),
);
