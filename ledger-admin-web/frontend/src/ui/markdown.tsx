// SPDX-License-Identifier: AGPL-3.0-or-later
import type { Element, ElementContent, Root } from "hast";
import type { Nodes, Parents, Root as Text, Table } from "mdast";
import { memo, type ReactNode } from "react";
import ReactMarkdown from "react-markdown";
import remarkBreaks from "remark-breaks";
import remarkGfm from "remark-gfm";
import { t } from "@/lib/i18n";
import { isHttp } from "@/lib/links";
import { cx } from "./cx";
import { useScrollStop } from "./scrolls";

/** A longer text is shown as it is written: drawing it would hold up the browser. */
const MAX_LENGTH = 65_536;
/** A short row of a table is filled up to all columns, so a small text could ask for millions of cells. */
const MAX_CELLS = 2_000;

/** What no field of the ledger may hold; a text can still spell it as an entity. */
const DISALLOWED = /(?![\n\t])[\p{Cc}\p{Cf}\p{Cs}\p{Cn}\p{Co}\p{Zl}\p{Zp}]/gu;
/** Spaces and fillers, which show nothing by themselves. */
const BLANK = /(?:[\s\u3164\u115f\u1160\uffa0\u2800]|\u034f)+/g;

const visible = (text: string) => text.replace(DISALLOWED, "");
const oneLine = (text: string) => visible(text).replace(BLANK, " ").trim();

/** The lines of a table as written, without the marks of the quote or the indent of the item around it. */
function writtenAs(table: Table, source: string): string {
  const before = (table.position?.start.column ?? 1) - 1;
  const around = new RegExp(`^[>\\s]{0,${before}}`);
  return source
    .slice(table.position?.start.offset, table.position?.end.offset)
    .split("\n")
    .map((line, index) => (index ? line.replace(around, "") : line))
    .join("\n");
}

/** The tables of a text share one limit, also those in quotes, lists and notes; one over it becomes the text that it is written as. */
function limitTables() {
  return (tree: Text, file: { value: unknown }) => {
    const source = String(file.value);
    let left = MAX_CELLS;
    const limit = (parent: Parents) => {
      parent.children = parent.children.map((node: Nodes) => {
        if (node.type === "table") {
          left -= node.children.length * (node.align?.length ?? 1);
          return left >= 0 ? node : { type: "code", value: writtenAs(node, source) };
        }
        if ("children" in node) limit(node);
        return node;
      }) as typeof parent.children;
    };
    limit(tree);
  };
}

/** What a reader sees of an item of a list, without the lists in it. */
const wordsOf = (nodes: ElementContent[]): string =>
  nodes.map((node) => (node.type === "text" || node.type === "raw" ? node.value : node.type !== "element" || ["ul", "ol"].includes(node.tagName) ? "" : node.tagName === "br" ? " " : wordsOf(node.children))).join("");

function boxOf(item: Element): Element | undefined {
  for (const child of item.children) {
    if (child.type !== "element") continue;
    if (child.tagName === "input") return child;
    const inner = child.tagName === "p" ? boxOf(child) : undefined;
    if (inner) return inner;
  }
  return undefined;
}

/**
 * Headings go below the heading of level `under` that the text stands under, one level at a time as they nest in the text, so that no
 * level is left out; images become their words, and the box of a task gets the name of its item.
 */
function settle(under = 2) {
  // the levels, as written, of the headings around the present place
  let open: number[] = [];
  const visit = (parent: Root | Element) => {
    parent.children = parent.children.map((node) => {
      if (node.type === "text" || node.type === "raw") return { ...node, value: visible(node.value) };
      if (node.type !== "element") return node;
      if (node.tagName === "img") return { type: "text", value: oneLine(String(node.properties.alt ?? "")) || oneLine(String(node.properties.title ?? "")) };
      if (node.tagName === "code") return node;
      if (/^h[1-6]$/.test(node.tagName)) {
        const written = Number(node.tagName[1]);
        open = [...open.filter((level) => level < written), written];
        node.tagName = `h${Math.min(6, under + open.length)}`;
      }
      visit(node);
      const box = node.tagName === "li" ? boxOf(node) : undefined;
      if (box) box.properties.ariaLabel = oneLine(wordsOf(node.children)) || t(box.properties.checked ? "markdown.task.done" : "markdown.task.open");
      return node;
    }) as typeof parent.children;
  };
  return (tree: Root) => {
    open = [];
    visit(tree);
  };
}

/** A page of the console: one slash, and nothing that a reader would not see in the address. */
function isPage(address: string): boolean {
  try {
    const read = decodeURI(address);
    return /^\/(?![/\\])/.test(read) && visible(read) === read && !/[\\\n\t]/.test(read);
  } catch (failure) {
    console.error("an address of a text could not be decoded", failure);
    return false;
  }
}

/** The first line of such a text, without its marks: for a row of a list. */
export const MarkdownLine = memo(({ text }: { text: string }) => (
  <ReactMarkdown remarkPlugins={[[remarkGfm, { singleTilde: false }]]} rehypePlugins={[settle]} allowedElements={[]} unwrapDisallowed>
    {text.trim().split("\n", 1)[0]!.slice(0, 1_000)}
  </ReactMarkdown>
));

/** A long line scrolls inside its block, also with the keyboard. */
function CodeBlock({ children }: { children?: ReactNode }) {
  return <pre {...useScrollStop<HTMLPreElement>()}>{children}</pre>;
}

/**
 * Text that a person or an agent wrote in Markdown. HTML in it is shown as text, and only web and page addresses are links. A long
 * one takes a while to read, so it is drawn again only when what it is given changes.
 */
export const Markdown = memo(function Markdown({ text, under, className }: { text: string | null | undefined; /** The level of the heading that the text stands under. */ under?: number; className?: string }) {
  if (!text?.trim()) return <p className="text-muted">{t("item.noContent")}</p>;
  if (text.length > MAX_LENGTH) return <p className={cx("max-w-[80ch] break-words whitespace-pre-wrap", className)}>{visible(text)}</p>;
  return (
    // a line of text is read best at about 80 characters; code and tables keep the width that they need
    <div className={cx("prose [&>:not(pre,table,div)]:max-w-[80ch]", className)}>
      <ReactMarkdown
        // one tilde is a range such as 1~6, and a line break is one
        remarkPlugins={[[remarkGfm, { singleTilde: false }], remarkBreaks, limitTables]}
        rehypePlugins={[[settle, under]]}
        components={{
          pre: CodeBlock,
          a: ({ href, title: written, children }) => {
            const title = written && visible(written);
            if (isHttp(href)) {
              return (
                <a href={href} title={title} rel="noopener noreferrer">
                  {children}
                </a>
              );
            }
            return href && isPage(href) ? (
              <a href={href} title={title}>
                {children}
              </a>
            ) : (
              <>{children}</>
            );
          },
        }}
      >
        {text}
      </ReactMarkdown>
    </div>
  );
});
