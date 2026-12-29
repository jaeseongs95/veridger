// SPDX-License-Identifier: AGPL-3.0-or-later
// The review guidelines as they are read: drawn from their Markdown, one page at a time.
import { ChevronLeft, ChevronRight } from "lucide-react";
import { useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Select } from "@/ui/field";
import { Markdown } from "@/ui/markdown";

/** About so many characters stand on one page. */
const PAGE_LENGTH = 4_000;

/**
 * Cuts a long text before its headings and after its blank lines, never inside a fenced block. A text may have 200,000
 * characters, and `Markdown` shows one that is too long to draw as it is written; each page is short enough to be drawn.
 */
function pagesOf(text: string): string[] {
  const blocks: string[] = [];
  let block = "";
  let fence = "";
  let blank = false;
  for (const line of text.split("\n")) {
    if (!fence && block && (blank || /^#{1,6}\s/.test(line))) {
      blocks.push(block);
      block = "";
    }
    block += `${line}\n`;
    const mark = /^ {0,3}(`{3,}|~{3,})/.exec(line);
    if (mark && !fence) fence = mark[1]!;
    else if (mark && mark[1]!.startsWith(fence) && !line.slice(mark[0].length).trim()) fence = "";
    blank = !line.trim();
  }
  blocks.push(block);
  const pages: string[] = [];
  let page = "";
  for (const next of blocks) {
    // a heading starts a new page early rather than standing at the foot of a full one
    if (page && (page.length + next.length > PAGE_LENGTH || (page.length > PAGE_LENGTH / 2 && next.startsWith("#")))) {
      pages.push(page);
      page = "";
    }
    page += next;
  }
  pages.push(page);
  return pages;
}

const headingOf = (page: string) => /^#{1,6}[ \t]+(\S.*)$/m.exec(page)?.[1]?.slice(0, 80);

export function GuidelinesReader({ text }: { text: string }) {
  const [chosen, setChosen] = useState(0);
  const top = useRef<HTMLDivElement>(null);
  const pages = pagesOf(text);
  const now = Math.min(chosen, pages.length - 1);
  const turn = (page: number) => {
    setChosen(page);
    // the page scrolls, not a box of its own: a new page of the text starts at its top
    if (top.current!.getBoundingClientRect().top < 0) top.current!.scrollIntoView?.();
  };
  return (
    <div className="space-y-3">
      {/* a first heading of a page stands at its top without its own margin */}
      <div ref={top} className="scroll-mt-20 rounded-lg border bg-surface p-5">
        <Markdown text={pages[now]} className="[&>:first-child]:mt-0" />
      </div>
      {pages.length > 1 && (
        <nav aria-label={t("paging.label")} className="flex items-center gap-2">
          <Select
            aria-label={t("paging.label")}
            className="mr-auto min-w-0"
            value={String(now)}
            options={pages.map((page, index) => ({
              value: String(index),
              label: [t("reviewGuidelines.page", index + 1, pages.length), headingOf(page)].filter(Boolean).join(" · "),
            }))}
            onChange={(event) => turn(Number(event.target.value))}
          />
          <Button label={t("paging.previous")} icon={<ChevronLeft />} disabled={now === 0} onClick={() => turn(now - 1)} />
          <Button label={t("paging.next")} icon={<ChevronRight />} disabled={now === pages.length - 1} onClick={() => turn(now + 1)} />
        </nav>
      )}
    </div>
  );
}
