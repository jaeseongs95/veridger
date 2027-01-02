// SPDX-License-Identifier: AGPL-3.0-or-later
// The frame with a text twice as large, and the way back from a list that the filters of the server emptied.
import { readFileSync } from "node:fs";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { dialog, headAction, openPage, openPart, type Opened, sample, withProps } from "./page";

veridgerKind("UI");

const classes = (element: Element) => element.getAttribute("class")!.split(" ");
const emptyBox = () => screen.getByRole("main").querySelector<HTMLElement>("[data-empty]")!;
const resetIn = (scope: HTMLElement) => within(scope).getByRole("button", { name: t("common.resetFilters") });
/** The reset of a list that the server narrows is a link, as on the other lists of the server. */
const resetLink = (scope: HTMLElement) => within(scope).getByRole("link", { name: t("common.resetFilters") });
const asked = async (sent: Opened["sent"]) => {
  await waitFor(() => expect(sent).toHaveLength(1));
  return new URL(sent[0]!.url, "http://console.test");
};

test(
  "on a tablet the name of the product is neither broken nor squeezed, the project gives way and the bar may grow",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0182", async () => {
    await openPage("issues", { device: "tablet" });

    const brand = screen.getByRole("link", { name: "Veridger" });
    expect(classes(brand)).toEqual(expect.arrayContaining(["shrink-0", "whitespace-nowrap"]));
    const bar = brand.parentElement!;
    expect(classes(bar)).toEqual(expect.arrayContaining(["min-h-14", "flex-wrap"]));
    expect(classes(bar)).not.toContain("h-14");
    const project = within(bar).getByRole("button", { name: "스튜디오 편집기" });
    expect(project.getAttribute("title")).toBe("스튜디오 편집기");
    expect(classes(project.parentElement!)).toEqual(expect.arrayContaining(["flex-1", "min-w-12"]));
  }),
);

test(
  "on a phone the title of a page keeps room and the controls of the head go below it where they do not fit",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0191", async () => {
    await openPage("issues", { device: "phone" });

    const title = screen.getByRole("heading", { level: 1 });
    expect(title.getAttribute("title")).toBe(title.textContent);
    expect(classes(title.parentElement!)).toContain("min-w-20");
    const head = title.closest("header")!;
    expect(classes(head)).toEqual(expect.arrayContaining(["min-h-14", "flex-wrap"]));
    expect(classes(head)).not.toContain("h-14");
    const project = within(head).getByRole("button", { name: `${t("ui.switchProject")}: 스튜디오 편집기` });
    expect(classes(project)).toContain("min-w-0");
    expect(classes(project.parentElement!)).toEqual(expect.arrayContaining(["ml-auto", "min-w-0"]));
  }),
);

test(
  "on a phone a name of the bottom bar is never broken: the bar takes another line instead and grows",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0192", async () => {
    await openPage("issues", { device: "phone" });

    const bar = screen.getByRole("navigation", { name: t("nav.bottom.label") });
    // equally wide cells, as many in a line as fit
    expect(classes(bar)).toContain("grid");
    expect(classes(bar).some((name) => name.startsWith("grid-cols-[repeat(auto-fit,"))).toBe(true);
    expect(classes(bar)).not.toContain("grid-flow-col");
    const items = [...bar.children];
    expect(items).toHaveLength(5);
    for (const item of items) {
      expect(classes(item)).toEqual(expect.arrayContaining(["min-h-14", "whitespace-nowrap"]));
      expect(classes(item)).not.toContain("h-14");
    }
  }),
);

test(
  "on a phone where three names do not fit side by side the bottom bar stands at the end of the page and covers nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UI-NEWE09", async () => {
    await openPage("issues", { device: "phone" });

    // under three cells of 3.75rem the five items take three lines or more, higher than the room kept below the page
    expect(classes(screen.getByRole("navigation", { name: t("nav.bottom.label") }))).toContain("max-[11.25em]:static");
    expect(classes(screen.getByRole("main"))).toContain("max-[11.25em]:pb-4");
    const sheet = readFileSync("src/devices/phone/styles.css", "utf8");
    expect(sheet).toMatch(/@media \(width < 11\.25em\) \{\s*html:where\(\[data-device="phone"\]\) \{\s*scroll-padding-bottom: 0;/);
  }),
);

test(
  "an item of a menu that is brought into sight stops clear of its faded end",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0193", async () => {
    await openPage("updates");
    const links = within(screen.getByRole("navigation", { name: t("nav.label") })).getAllByRole("link");
    expect(links.some((link) => link.getAttribute("aria-current") === "page")).toBe(true);
    for (const link of links) expect(classes(link)).toContain("scroll-my-12");

    const { user } = await openPage("updates", { device: "phone" });
    await user.click(screen.getByRole("button", { name: t("nav.bottom.menu") }));
    const panel = within(await dialog(t("nav.bottom.menu"))).getByRole("navigation", { name: t("nav.label") });
    const current = within(panel)
      .getAllByRole("link")
      .find((link) => link.getAttribute("aria-current") === "page")!;
    expect(classes(current)).toContain("scroll-my-12");
  }),
);

test(
  "a filter pill says its name once, for the state of the projects and for the milestone of coverage and purposes",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0194", async () => {
    const pill = (name: string) => screen.getByRole("combobox", { name }).parentElement!.querySelector("[aria-hidden]")!.textContent;

    await openPage("projects");
    expect(pill(t("common.state"))).toBe(`${t("common.state")}: ${t("projects.active")}`);

    for (const [page, name] of [
      ["coverage", t("coverage.milestone")],
      ["purposes", t("purposes.milestone")],
    ] as const) {
      await openPage(page);
      expect(pill(name)).toBe(`${name}: 2.0.0`);
    }
  }),
);

test(
  "on a phone a reset of the reviews clears the chosen kind, alone too, and keeps the rows of a page",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0195", async () => {
    const page = await sample("reviews");
    const address = { ...page, url: "/reviews?project=STUDIO&kind=issue&limit=20" };
    const empty = { ...(page.props.page as object), items: [] };
    for (const props of [
      { kind: ["issue"], q: null },
      { kind: ["issue"], q: "bench", page: empty },
    ]) {
      const { user, sent } = await openPage(withProps(address, props), { device: "phone" });

      // without rows the way back is the link of the empty list, with rows the button beside the filters
      await user.click("page" in props ? resetLink(emptyBox()) : screen.getByRole("button", { name: t("common.resetFilters") }));

      const url = await asked(sent);
      expect(url.pathname).toBe("/reviews");
      expect(url.searchParams.get("limit")).toBe("20");
      expect([...url.searchParams.keys()].filter((key) => key === "q" || key.startsWith("kind"))).toEqual([]);
    }
  }),
);

test(
  "an audit trail that the filters emptied says that nothing matches and offers the reset",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0196", async () => {
    const page = await sample("oauth-audit");
    const filter = { ...(page.props.filter as object), auditDays: "7", auditText: "bench" };
    const { user, sent } = await openPage(withProps(page, { filter, auditEntries: [], auditNextHref: null }));

    expect(emptyBox().textContent).toContain(t("common.noMatch"));
    await user.click(resetLink(emptyBox()));

    const url = await asked(sent);
    expect(url.searchParams.get("tab")).toBe("audit");
    expect(url.searchParams.has("auditDays")).toBe(false);
    expect(url.searchParams.has("auditText")).toBe(false);
  }),
);

test(
  "connections that a filter emptied, the chosen app too, offer the reset that clears it",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0197", async () => {
    const page = await sample("oauth-connections");
    for (const [name, value] of [
      ["clientId", "oc_f2bdab331650344c6a0389b8"],
      ["authorId", "oauth:nobody"],
    ] as const) {
      const filter = { ...(page.props.filter as object), [name]: value };
      const { user, sent } = await openPage(withProps(page, { filter, families: [], familyMatching: 0 }));

      expect(emptyBox().textContent).toContain(t("common.noMatch"));
      await user.click(resetLink(emptyBox()));

      const url = await asked(sent);
      expect(url.searchParams.get("tab")).toBe("connections");
      expect(url.searchParams.has(name)).toBe(false);
    }
  }),
);

test(
  "rules that the filters emptied offer the reset, on a shared set and on the rules of a project",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0198", async () => {
    for (const [name, emptied] of [
      ["rule-set", { rules: [] }],
      ["rules", { ruleGroups: [] }],
    ] as const) {
      const page = await sample(name);
      const filter = { ...(page.props.filter as object), level: ["MUST"] };
      const { user, sent } = await openPage(withProps(page, { ...emptied, filter }));

      await user.click(resetLink(emptyBox()));

      const url = await asked(sent);
      expect([...url.searchParams.keys()].filter((key) => key.startsWith("level"))).toEqual([]);
      expect(url.searchParams.get("tab")).toBe("rules");
    }
  }),
);

test(
  "the results of a test case that the outcome emptied offer the reset",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0183", async () => {
    const page = await sample("test-case");
    const resultsPage = { ...(page.props.resultsPage as object), items: [], matchingCount: 0 };
    const { user, sent } = await openPage(withProps(page, { resultsPage, outcome: ["FAIL"], outcomes: ["PASS", "FAIL"] }));
    const part = await openPart(user, t("page.part.results"));

    expect(within(part).getByText(t("tests.cases.noResultsOfOutcome"))).toBeTruthy();
    await user.click(within(part.querySelector<HTMLElement>("[data-empty]")!).getByRole("link", { name: t("common.resetFilters") }));

    const url = await asked(sent);
    expect([...url.searchParams.keys()].filter((key) => key.startsWith("outcome"))).toEqual([]);
  }),
);

test(
  "on a phone the choice of the view in a milestone keeps the rows of a page",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0184", async () => {
    const page = await sample("ms-cases");
    const { user, sent } = await openPage({ ...page, url: `${page.url}&limit=20` }, { device: "phone" });

    await user.selectOptions(screen.getByRole("combobox", { name: t("milestones.view") }), "all");

    const url = await asked(sent);
    expect(url.searchParams.get("view")).toBe("all");
    expect(url.searchParams.get("limit")).toBe("20");
  }),
);

/** A search of the browser that leaves nothing: the way back stands in the empty box, and it empties the search. */
async function emptiedAndBack(user: Opened["user"], scope: HTMLElement, input: HTMLElement) {
  await user.type(input, "zzzz-no-such-row");
  const empty = scope.querySelector<HTMLElement>("[data-empty]");
  expect(empty).not.toBeNull();
  await user.click(resetIn(empty!));
  expect((input as HTMLInputElement).value).toBe("");
  expect(scope.querySelector("[data-empty]")).toBeNull();
}

const many = <T,>(count: number, one: (index: number) => T) => Array.from({ length: count }, (_, index) => one(index));

test(
  "a search of the saved presets that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0185", async () => {
    const presets = many(9, (index) => ({
      id: `p${index}`,
      name: `Preset ${index}`,
      description: "",
      scopes: ["read"],
      defaultExpiryDays: null,
      hasSensitiveScopes: false,
      version: 1,
    }));
    const { user } = await openPage("grants", { props: { presets } });
    await headAction(user, t("grants.presets.manage", presets.length));
    const box = await dialog(t("grants.presets.title"));

    await emptiedAndBack(user, box, within(box).getByRole("textbox", { name: t("ui.findByName") }));
  }),
);

test(
  "a search of the projects of a session that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0186", async () => {
    const page = await sample("grants-session");
    const detail = page.props.sessionDetail as { card: { projects: object[] } };
    const projects = many(9, (index) => ({ ...detail.card.projects[0]!, project: `P${index}` }));
    const { user } = await openPage(withProps(page, { sessionDetail: { ...detail, card: { ...detail.card, projects } } }));
    const main = screen.getByRole("main");

    await emptiedAndBack(user, main, within(main).getByRole("textbox", { name: t("ui.findByName") }));
  }),
);

test(
  "a search of the tags of a project that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0187", async () => {
    const page = await sample("tests");
    const tag = (page.props.tags as object[])[0]!;
    const tags = many(11, (index) => ({ ...tag, code: `T${index}`, name: `Tag ${index}` }));
    const { user } = await openPage(withProps(page, { tags, tagsOpen: true }));
    const box = await dialog(t("tests.tags.title"));

    await emptiedAndBack(user, box, within(box).getByRole("textbox", { name: t("tests.cases.tagsSearch") }));
  }),
);

test(
  "a search of the milestones and of the tags of a new case that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0188", async () => {
    const page = await sample("test-new");
    const milestone = (page.props.activeMilestones as object[])[0]!;
    const activeMilestones = many(11, (index) => ({ ...milestone, id: `m${index}`, name: `Milestone ${index}` }));
    const { user } = await openPage(withProps(page, { activeMilestones }));
    const main = screen.getByRole("main");

    for (const [opener, search] of [
      ["tests.cases.milestonesChoose", "tests.cases.milestonesSearch"],
      ["tests.cases.tagsChoose", "tests.cases.tagsSearch"],
    ] as const) {
      await user.click(within(main).getByText(t(opener)));
      await emptiedAndBack(user, main, within(main).getByRole("textbox", { name: t(search) }));
    }
  }),
);

test(
  "a search of the many codes of a project attribute that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0189", async () => {
    const page = await sample("projects");
    const fields = page.props.attributeFields as { name: string; codes: object[] }[];
    const attributeFields = fields.map((field) =>
      field.name === "kind"
        ? {
            ...field,
            codes: many(9, (index) => ({
              ...field.codes[0]!,
              code: { value: `k${index}` },
              nameKo: `구분 ${index}`,
              nameEn: `Kind ${index}`,
            })),
          }
        : field,
    );
    const { user } = await openPage(withProps(page, { attributeFields }));
    await user.click(screen.getByRole("button", { name: t("projects.add") }));
    const box = await dialog(t("projects.add"));
    await user.click(within(box).getByText(t("grants.filter.selected", 0)));

    await emptiedAndBack(user, box, within(box).getByRole("searchbox"));
  }),
);

test(
  "a search of the projects of a consent that finds nothing offers the way back",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0190", async () => {
    const page = await sample("oauth-consent");
    const project = (page.props.projects as object[])[0]!;
    const projects = many(9, (index) => ({ ...project, id: `P${index}`, displayName: `Project ${index}` }));
    const consentForm = { ...(page.props.consentForm as object), selectedProjectScopes: [] };
    const { user } = await openPage(withProps(page, { projects, consentForm }));

    await emptiedAndBack(user, document.body, screen.getByRole("textbox", { name: t("ui.findByName") }));
  }),
);

test.each(["desktop", "tablet", "phone"] as const)(
  "on a %s stopping the completion checks of a project is marked as what warns and asks first",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0209", async (device) => {
    const { user, sent } = await openPage("projects", { device, props: { verificationOff: [] } });
    const row = screen.getByText("HANDBOOK", { exact: true }).closest<HTMLElement>("tr, li")!;
    await user.click(within(row).getByRole("button", { name: t("ui.more") }));
    const item = await screen.findByRole("menuitem", { name: t("projects.verify.stop") });
    expect(item.hasAttribute("data-danger")).toBe(true);

    await user.click(item);

    const asking = await screen.findByRole("alertdialog", { name: t("projects.verify.stop") });
    expect(sent).toHaveLength(0);
    await user.click(within(asking).getByRole("button", { name: t("projects.verify.stop") }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ method: "POST" });
    expect(sent[0]!.url).toContain("/projects/verification");
  }),
);
