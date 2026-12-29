// SPDX-License-Identifier: AGPL-3.0-or-later
// What a text that a person or an agent wrote in Markdown may become on a page.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { cleanup, render } from "@testing-library/react";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { loadMessages } from "@/lib/i18n";
import { NumberedText } from "@/pages/parts/records/numbered-text";
import { RuleBrief } from "@/pages/parts/rules/text";
import { Markdown, MarkdownLine } from "@/ui/markdown";

veridgerKind("UNIT");

beforeEach(() => loadMessages("en"));
afterEach(cleanup);

/** Draws a text and gives what stands on the page. */
function drawn(text: string | null | undefined): HTMLElement {
  cleanup();
  return render(<Markdown text={text} />).container;
}

const all = (container: HTMLElement, selector: string) => Array.from(container.querySelectorAll(selector));
const words = (container: HTMLElement) => (container.textContent ?? "").replace(/\s+/g, " ").trim();
const boxNames = (container: HTMLElement) => all(container, 'input[type="checkbox"]').map((box) => box.getAttribute("aria-label"));

/** No element that runs, loads or restyles, and no handler or style that a writer brought. */
function expectInert(container: HTMLElement) {
  expect(all(container, "script, img, svg, iframe, object, embed, style, form, base, meta, link")).toEqual([]);
  for (const element of all(container, "*")) {
    expect(element.getAttributeNames().filter((name) => name === "style" || name.startsWith("on"))).toEqual([]);
  }
}

test(
  "a missing or blank text says that nothing is recorded",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5794", () => {
    for (const blank of [null, undefined, "", "   \n\t  "]) {
      expect(words(drawn(blank))).toBe("Not recorded.");
    }
  }),
);

test(
  "a single new line breaks the line and a blank line starts a paragraph",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5795", () => {
    const container = drawn("First line\nSecond line\n\nSecond paragraph");
    expect(all(container, "p")).toHaveLength(2);
    expect(all(container, "p")[0]?.querySelectorAll("br")).toHaveLength(1);
    expect(all(container, "p")[1]?.textContent).toBe("Second paragraph");
  }),
);

test(
  "the headings of a text stand below the headings of the page",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5796", () => {
    const container = drawn("# H1\n\n## H2\n\n### H3\n\n#### H4\n\n##### H5\n\n###### H6");
    expect(all(container, "h1, h2")).toEqual([]);
    expect(all(container, "h3, h4, h5, h6").map((heading) => heading.textContent)).toEqual(["H1", "H2", "H3", "H4", "H5", "H6"]);
  }),
);

test(
  "a text under a deeper section heading never draws a heading at or above that section",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7060", () => {
    const container = drawn("# H1\n\n## H2");
    expect(all(container, "h1, h2")).toEqual([]);
  }),
);

test(
  "a table aligns its columns as its delimiter row says",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7061", () => {
    const container = drawn("| Left | Center | Right |\n| :--- | :---: | ---: |\n| a | b | c |\n");
    expect(all(container, "table")).toHaveLength(1);
    for (const row of ["th", "td"]) {
      expect(all(container, row).map((cell) => (cell as HTMLElement).style.textAlign)).toEqual(["left", "center", "right"]);
    }
    expect(all(container, "[align]")).toEqual([]);
  }),
);

test(
  "nothing that a writer types becomes an attribute of a cell",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7062", () => {
    const container = drawn(
      '| data-align="top" | <b data-align="top">x</b> | {data-align="top"} | plain |\n| :--- | :---: | ---: | --- |\n| " data-align="top | <td data-align="top"> | [a](/b "data-align=\'top\'") | plain |\n',
    );
    const cells = all(container, "th, td") as HTMLElement[];
    expect(cells).toHaveLength(8);
    expect(cells.map((cell) => cell.style.textAlign)).toEqual(["left", "center", "right", "", "left", "center", "right", ""]);
    for (const cell of cells) {
      expect(cell.getAttributeNames().filter((name) => name !== "style")).toEqual([]);
    }
    expect(all(container, "b, [data-align]")).toEqual([]);
  }),
);

test(
  "strikethrough, task lists, quotes and code are drawn, and a single tilde of a range strikes nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5798", () => {
    const container = drawn("~~old~~ **bold** *italic* `code`\n\n- [x] Done item\n- [ ] Todo item\n\n> Quoted note\n\n```java\nint x = 1 < 2 ? 1 : 0;\n```\n");
    expect(container.querySelector("del")?.textContent).toBe("old");
    expect(container.querySelector("strong")?.textContent).toBe("bold");
    expect(container.querySelector("em")?.textContent).toBe("italic");
    expect(container.querySelector("code")?.textContent).toBe("code");
    expect(container.querySelector("blockquote")?.textContent?.trim()).toBe("Quoted note");
    expect(container.querySelector("pre code")?.textContent).toContain("1 < 2");
    expect(all(container, 'input[type="checkbox"]').map((box) => (box as HTMLInputElement).disabled)).toEqual([true, true]);
    expect(boxNames(container)).toEqual(["Done item", "Todo item"]);

    const ranges = drawn("WS-1~WS-6 범위 작업 및 잔여 8건(ITEM13~15)과 ~~취소선~~ 확인");
    expect(words(ranges)).toContain("WS-1~WS-6");
    expect(words(ranges)).toContain("ITEM13~15");
    expect(all(ranges, "del").map((struck) => struck.textContent)).toEqual(["취소선"]);
  }),
);

test(
  "the box of a task is named by the text of its own item, without the items nested in it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7063", () => {
    const container = drawn("- [ ] First line\n  second line\n- [x] Parent item with [a link](https://example.test/x) and `code`\n  - [ ] Child item\n  - [x] Done child\n");
    expect(boxNames(container)).toEqual(["First line second line", "Parent item with a link and code", "Child item", "Done child"]);
  }),
);

test(
  "the box of a task without text is named in the language of the page",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7064", async () => {
    const empty = "- [x] ![](https://example.test/a.png)\n- [ ] ![](https://example.test/b.png)";
    expect(boxNames(drawn(empty))).toEqual(["Completed task", "Open task"]);
    await loadMessages("ko");
    expect(boxNames(drawn(empty))).toEqual(["완료한 작업", "열린 작업"]);
  }),
);

test(
  "the box of a task is named by what a reader sees of its item",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7065", () => {
    for (const [item, name] of [
      ['- [ ] ![](https://example.test/a.png "Title only")', "Title only"],
      ["- [ ] Press <kbd>Enter</kbd> now", "Press <kbd>Enter</kbd> now"],
      ["- [ ] <b></b>", "<b></b>"],
      ["- [ ] a&nbsp;&nbsp;b", "a b"],
    ] as const) {
      expect(boxNames(drawn(item)), item).toEqual([name]);
    }
  }),
);

test(
  "the box of a task that holds only invisible characters is named as a task without text",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7066", () => {
    expect(boxNames(drawn("- [ ] &nbsp;"))).toEqual(["Open task"]);
    expect(boxNames(drawn('- [x] ![&#x3164;](https://example.test/a.png "&nbsp;")'))).toEqual(["Completed task"]);
  }),
);

test(
  "an invisible character written as an entity is no name of a task",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7067", async () => {
    for (const entity of ["&#x200B;", "&zwnj;", "&zwj;", "&lrm;", "&rlm;", "&shy;", "&#xFEFF;", "&#x2060;"]) {
      await loadMessages("en");
      expect(boxNames(drawn(`- [ ] ${entity}`)), entity).toEqual(["Open task"]);
      expect(boxNames(drawn(`- [ ] ![${entity}](https://example.test/a.png)`)), entity).toEqual(["Open task"]);
      expect(boxNames(drawn(`- [ ] ![${entity}](https://example.test/a.png "Fallback")`)), entity).toEqual(["Fallback"]);
      expect(boxNames(drawn(`- [ ] a${entity}b`)), entity).toEqual(["ab"]);
      await loadMessages("ko");
      expect(boxNames(drawn(`- [ ] ${entity}`)), entity).toEqual(["열린 작업"]);
    }
  }),
);

test(
  "a character that no field may hold leaves no trace when an entity spells it, and code keeps the entity",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7068", () => {
    for (const entity of ["&#x202E;", "&#x2066;", "&#x200B;", "&zwj;", "&shy;", "&#xFEFF;", "&#xE000;"]) {
      expect(drawn(`a${entity}b`).textContent, entity).toBe("ab");
      expect(drawn(`[a${entity}b](https://example.test/x)`).querySelector("a")?.textContent, entity).toBe("ab");
      expect(all(drawn(`[ab](/${entity}/example.test)`), "a"), entity).toEqual([]);
      expect(drawn(`${"`"}${entity}${"`"}`).querySelector("code")?.textContent, entity).toBe(entity);
    }
  }),
);

test(
  "the alternative text of an image over two lines keeps the space between them",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7069", () => {
    expect(words(drawn("![first\nsecond](https://example.test/a.png)"))).toBe("first second");
  }),
);

test(
  "raw HTML is shown as the text it is and never becomes markup",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5799", () => {
    for (const payload of [
      "<script>alert(1)</script>",
      "<img src=x onerror=alert(1)>",
      "<svg onload=alert(1)></svg>",
      '<iframe src="https://evil.example"></iframe>',
      '<a href="javascript:alert(1)">click</a>',
      '<div style="position:fixed;inset:0">overlay</div>',
    ]) {
      const container = drawn(payload);
      expectInert(container);
      expect(all(container, ".prose a, .prose div"), payload).toEqual([]);
      expect(container.textContent, payload).toContain(payload);
    }
  }),
);

test(
  "an address of an unsafe or unknown protocol is no link, however it is spelled",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5800", () => {
    for (const text of [
      "[bad](javascript:alert(1))",
      "[bad](JAVASCRIPT:alert(1))",
      "[bad](java\tscript:alert(1))",
      "[bad](data:text/html,<script>alert(1)</script>)",
      "[bad](vbscript:msgbox(1))",
      "[bad](//evil.example/phish)",
      "[bad](/\\evil.example/phish)",
      "[bad](ftp://files.example/a)",
      "[bad](&#106;avascript:alert(1))",
      "[bad](&#x6a;avascript:alert(1))",
      "[bad][ref]\n\n[ref]: javascript:alert(1)",
    ]) {
      const container = drawn(text);
      expect(container.textContent, text).toContain("bad");
      expect(all(container, "a, [href], [src]"), text).toEqual([]);
      expectInert(container);
    }
  }),
);

test(
  "an autolink of an unsafe protocol is no link",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5801", () => {
    const container = drawn("<javascript:alert(1)> and <data:text/html,hi>");
    expect(all(container, "a, [href]")).toEqual([]);
  }),
);

test(
  "quotes and angle brackets of a link add no attribute and no element",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5802", () => {
    const container = drawn('[docs](https://example.org/docs?a=1&b=2 "say \\"hi\\" & <script>" )');
    const link = container.querySelector("a");
    expect(link?.getAttribute("href")).toBe("https://example.org/docs?a=1&b=2");
    expect(link?.getAttributeNames().filter((name) => !["href", "rel", "title"].includes(name))).toEqual([]);
    expectInert(container);
  }),
);

test(
  "a web link keeps its title and tells the other site nothing about this page, and a link to a page of the console stays a link",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5803", () => {
    const container = drawn('[docs](https://example.org/docs "API Docs") and [issue](/issues/P-I-0001) and [http](http://example.test/a)');
    const links = all(container, "a");
    expect(links.map((link) => link.getAttribute("href"))).toEqual(["https://example.org/docs", "/issues/P-I-0001", "http://example.test/a"]);
    expect(links[0]?.getAttribute("title")).toBe("API Docs");
    expect(links[0]?.getAttribute("rel")).toBe("noopener noreferrer");
    expect(links[2]?.getAttribute("rel")).toBe("noopener noreferrer");
    expect(all(container, "[target]")).toEqual([]);
  }),
);

test(
  "an image is never loaded: its alternative text, or else its title, stands in its place",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-5804", () => {
    for (const [text, shown] of [
      ["![Tracker pixel <script>](https://tracker.example/p.png)", "Tracker pixel <script>"],
      ["![Status `ok` **bold**](https://tracker.example/s.png)", "Status ok bold"],
      ['![](https://tracker.example/t.png "Fallback Title")', "Fallback Title"],
      ["![](https://tracker.example/e.png)", ""],
    ] as const) {
      const container = drawn(text);
      expectInert(container);
      expect(container.innerHTML, text).not.toContain("tracker.example");
      expect(words(container), text).toBe(shown);
    }
  }),
);

test(
  "the body of a rule is shown as drawn Markdown, never as its source",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7070", () => {
    const rule = { ruleId: "COMMON-R-0001", title: "Rule", level: "MUST", phases: ["GENERAL"], role: "ALL", kindCode: "QUALITY", body: "**bold** body" };
    const { container } = render(<RuleBrief rule={rule as unknown as Parameters<typeof RuleBrief>[0]["rule"]} />);
    expect(container.querySelector("strong")?.textContent).toBe("bold");
    expect(container.textContent).not.toContain("**");
  }),
);

test(
  "the first line of a text stands in a row without its marks and without a character that shows nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7972", () => {
    const line = (text: string) => {
      cleanup();
      const { container } = render(<MarkdownLine text={text} />);
      expect(container.children, "words only").toHaveLength(0);
      return container.textContent;
    };
    expect(line("\n## **Bold** and `code` [link](https://example.com) ~~s~~ 1~6 snake_case_id\nSecond")).toBe("Bold and code link s 1~6 snake_case_id");
    expect(line("<img src=x onerror=alert(1)> ![alt](https://example.com/a.png)")).toBe("<img src=x onerror=alert(1)> alt");
    for (const hidden of ["\u200b", "\u202e", "\ufeff", "&#x200B;"]) expect(line(`a${hidden}b`), hidden).toBe("ab");
  }),
);

test("a table that would fill up to more than two thousand cells is shown as it was written", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8516", () => {
  const table = (rows: number) => `|${"a|".repeat(40)}\n|${"-|".repeat(40)}\n${"|b|\n".repeat(rows)}`;
  expect(all(drawn(table(49)), "td")).toHaveLength(49 * 40);
  const large = drawn(table(50));
  expect(all(large, "table")).toEqual([]);
  expect(large.textContent).toContain("|b|");
}));

test("a block of code and a log are a stop of the Tab key only where they scroll", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8609", () => {
  const stops = () => {
    const code = drawn("```\none line\n```").querySelector("pre")!.getAttribute("tabindex");
    cleanup();
    return [code, render(<NumberedText text="one line" label="build.log" />).getByRole("region", { name: "build.log" }).getAttribute("tabindex")];
  };
  expect(stops(), "it fits").toEqual([null, null]);
  const width = vi.spyOn(Element.prototype, "scrollWidth", "get").mockReturnValue(900);
  try {
    expect(stops(), "it is wider than its box").toEqual(["0", "0"]);
  } finally {
    width.mockRestore();
  }
}));
