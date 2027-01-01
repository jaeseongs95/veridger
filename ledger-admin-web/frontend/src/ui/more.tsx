// SPDX-License-Identifier: AGPL-3.0-or-later
// Long content that starts short: the first of many things, and the beginning of a long text.
import { ChevronLeft, ChevronRight } from "lucide-react";
import { type ComponentProps, createContext, type ReactNode, type RefObject, useContext, useLayoutEffect, useRef, useState } from "react";
import type { RecordsProps } from "@/devices/kit";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { chosenRows, fittingRows, ROW_SIZES } from "@/lib/rows";
import { Button } from "./button";
import { cx } from "./cx";
import { useEdges } from "./edges";
import { useScrollStop } from "./scrolls";

/**
 * One page of `size` of the items, and the pager of the others. Every list of the console turns its pages the same way: a list
 * that grew by a button made the page longer on every use.
 */
export function useFew<T>(items: T[], size?: number): { shown: T[]; more: ReactNode } {
  const here = useContext(PageRows);
  return usePages(items, size ?? here);
}

/** The rows of one page of a list that the server sends whole. */
export const PAGE_ROWS = 25;

/**
 * The rows of one page here: a list on a page of its own shows {@link PAGE_ROWS}, a list inside one tab of a record fewer, so that the
 * tab stays within about a screen.
 */
export const PageRows = createContext(PAGE_ROWS);
export const PART_ROWS = 10;

/**
 * A list that the server does not divide into pages is divided here, with the same pager as the others: a list that grew by a
 * button on every use made the page longer and longer. Its selection stays when the page changes, and a list that becomes
 * shorter, by a filter, shows its last page.
 */
export function useRows<T>(
  { rows, paged }: Pick<RecordsProps<T>, "rows" | "paged">,
  list?: RefObject<Element | null>,
): { shown: T[]; more: ReactNode } {
  const here = useContext(PageRows);
  // a list on a page of its own takes the rows that the person chose, or those that the window shows, as the server lists do
  const own = !paged && here === PAGE_ROWS;
  const chosen = own ? chosenRows() : null;
  const [fitting, setFitting] = useState<number | null>(null);
  useLayoutEffect(() => {
    if (own && chosen === null && fitting === null) setFitting(fittingRows(list?.current, ROW_SIZES, PAGE_ROWS));
  });
  return usePages(rows, paged ? rows.length : (chosen ?? (own ? fitting : null) ?? here));
}

/**
 * A list that its screen divides itself, because the screen says something else when the list has pages, such as where its
 * count stands. `box` goes around the list, so that the rows that the window shows can be measured; the list is `paged`.
 */
export function useOwnRows<T>(rows: T[]): { box: RefObject<HTMLDivElement | null>; shown: T[]; more: ReactNode } {
  const box = useRef<HTMLDivElement>(null);
  return { box, ...useRows({ rows }, box) };
}

function usePages<T>(rows: T[], size: number): { shown: T[]; more: ReactNode } {
  const [page, setPage] = useState(0);
  const pager = useRef<HTMLElement>(null);
  // the pager is under the list: the reader of the next page starts at its first row, as after a page from the server
  const turn = (to: number) => {
    setPage(to);
    requestAnimationFrame(() => {
      const list = pager.current?.parentElement;
      if (list && list.getBoundingClientRect().top < 0) list.scrollIntoView({ block: "start" });
    });
  };
  // a list with one or two rows more than a page is shown whole: the pager would take the same room
  if (rows.length <= size + 2) return { shown: rows, more: null };
  const now = Math.min(page, Math.ceil(rows.length / size) - 1);
  const shown = rows.slice(now * size, (now + 1) * size);
  return { shown, more: <Pager ref={pager} now={now} size={size} shown={shown.length} total={rows.length} turn={turn} /> };
}

/** The pager under a list: which rows are shown of how many, and the way to the page before and after. */
function Pager({ ref, now, size, shown, total, turn, waiting }: { ref: RefObject<HTMLElement | null>; now: number; size: number; shown: number; total: number; turn: (to: number) => void; waiting?: boolean }) {
  const first = now * size;
  const range = `${count(first + 1)}–${count(first + shown)}`;
  return (
    <nav ref={ref} aria-label={t("paging.label")} aria-busy={waiting} className="flex items-center gap-2 text-sm text-muted">
      <p className="mr-auto tabular-nums">{t("ui.rangeOf", range, total)}</p>
      <Button label={t("paging.previous")} icon={<ChevronLeft />} disabled={now === 0} onClick={() => turn(now - 1)} />
      <Button label={t("paging.next")} icon={<ChevronRight />} disabled={waiting || first + shown >= total} onClick={() => turn(now + 1)} />
    </nav>
  );
}

/**
 * One page of a list of which the page holds only the `first` of `total` rows: turning past what is here asks `fetchFrom` for
 * the rows after those. The list is `paged`. What was fetched belongs to one `first`: a new answer of the page starts anew.
 */
export function useParts<T>(first: T[], total: number, fetchFrom: (from: number) => Promise<T[]>): { shown: T[]; more: ReactNode; failed: boolean } {
  const size = useContext(PageRows);
  const [held, setHeld] = useState({ first, rows: first, page: 0 });
  const [waiting, setWaiting] = useState(false);
  const [failed, setFailed] = useState(false);
  const pager = useRef<HTMLElement>(null);
  if (held.first !== first) setHeld({ first, rows: first, page: 0 });
  const { rows, page } = held.first === first ? held : { rows: first, page: 0 };
  // a list with one or two rows more than a page is shown whole, once all of them are here
  const whole = total <= size + 2 && rows.length >= total;
  const shown = whole ? rows : rows.slice(page * size, (page + 1) * size);
  const turn = async (to: number) => {
    let next = rows;
    setFailed(false);
    if (next.length < Math.min((to + 1) * size, total)) {
      setWaiting(true);
      try {
        next = [...next, ...(await fetchFrom(next.length))];
      } catch (failure) {
        console.error("the next rows could not be fetched", failure);
        setFailed(true);
        return;
      } finally {
        setWaiting(false);
      }
    }
    // the scope may have become shorter meanwhile
    const last = Math.max(0, Math.ceil(next.length / size) - 1);
    setHeld((now) => (now.first === first ? { first, rows: next, page: Math.min(to, last) } : now));
    requestAnimationFrame(() => {
      const list = pager.current?.parentElement;
      if (list && list.getBoundingClientRect().top < 0) list.scrollIntoView({ block: "start" });
    });
  };
  return {
    shown,
    failed,
    more: whole ? null : <Pager ref={pager} now={page} size={size} shown={shown.length} total={total} turn={turn} waiting={waiting} />,
  };
}

/**
 * A long text that a tab is opened for: it is read in a box of most of the screen, so that the name of the record and its tabs
 * stay in view and the page does not grow to many screens. A box that scrolls takes the focus, so it scrolls from the keyboard too;
 * it is a fieldset (a group) with the name of its text, not a region, because the tab or the section around it is that region already.
 */
export function TextBox({ label, children }: { label: string; children: ReactNode }) {
  const { ref, tabIndex } = useScrollStop<HTMLFieldSetElement>();
  // the end where more of the text is hidden fades, so a cut line tells that the box goes on
  const edges = useEdges(ref, children, true);
  return (
    <fieldset
      ref={ref}
      aria-label={label}
      tabIndex={tabIndex}
      className={cx("min-w-0 max-h-[70dvh] overflow-y-auto rounded-md border bg-surface px-4 py-3 outline-offset-2", edges)}
    >
      {children}
    </fieldset>
  );
}

/**
 * A text that shows its beginning when it is long. What gets the focus inside, such as a link, opens it. Opened, it is read with the
 * page: a box that scrolls inside a page or a popup that scrolls makes two scrollbars for one text.
 */
export function LongText({ children, few }: { children: ReactNode; few?: boolean }) {
  const box = useRef<HTMLDivElement>(null);
  const [long, setLong] = useState(false);
  const [open, setOpen] = useState(false);
  useLayoutEffect(() => {
    const text = box.current!;
    const measure = () =>
      setLong(
        text.scrollHeight >
          1.25 *
            Number.parseFloat(getComputedStyle(text).getPropertyValue("--room")) *
            Number.parseFloat(getComputedStyle(document.documentElement).fontSize),
      );
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(text.firstElementChild ?? text);
    return () => observer.disconnect();
  }, []);
  const cut = long && !open;
  // what holds it may give an opened text more room
  return (
    <div data-whole={(long && open) || undefined}>
      <div
        ref={box}
        onFocusCapture={() => cut && setOpen(true)}
        // a few lines in a cell of a list, a page of them elsewhere
        className={cx(few ? "[--room:4]" : "[--room:22]", cut && (few ? "max-h-[4rem]" : "max-h-[22rem]"), cut && "overflow-hidden mask-b-from-75%")}
      >
        <div>{children}</div>
      </div>
      {long && (
        <Button look="ghost" aria-expanded={open} className="mt-1 text-accent" onClick={() => setOpen(!open)}>
          {t(open ? "ui.showLess" : "ui.showAll")}
        </Button>
      )}
    </div>
  );
}

/** Names beside each other, such as the milestones of a record: the first ones, and the others on request. */
export function Names({ items, first = 5 }: { items: ReactNode[]; first?: number }) {
  const [open, setOpen] = useState(false);
  const long = items.length > first + 2;
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
      {long && !open ? items.slice(0, first) : items}
      {long && (
        <Button look="ghost" aria-expanded={open} className="text-accent" onClick={() => setOpen(!open)}>
          {open ? t("ui.showLess") : t("ui.showOthers", items.length - first)}
        </Button>
      )}
    </div>
  );
}

/**
 * A button of words that stands in a text, such as the one that shows the rest of it or less of it. It has no padding at its
 * sides, so it starts where the text above it starts without
 * sticking out of its place, as a button with a negative margin did.
 */
export function TextToggle({
  open,
  className,
  children,
  ...rest
}: { /** Whether what it shows is shown; none for one that opens something else. */ open?: boolean } & ComponentProps<"button">) {
  return (
    <button
      type="button"
      aria-expanded={open}
      {...rest}
      className={cx(
        "flex min-h-8 min-w-6 items-center text-sm font-medium text-accent underline-offset-3 hover:underline touch:min-h-11 touch:min-w-11 touch:text-base",
        className,
      )}
    >
      {children}
    </button>
  );
}

/** The name of a page. A very long one shows its first three lines, or `lines`, and a button that shows the whole of it. */
export function Title({ children, className, lines = 3 }: { children: string; className: string; lines?: 2 | 3 }) {
  const clamp = lines === 2 ? "line-clamp-2" : "line-clamp-3";
  const text = useRef<HTMLHeadingElement>(null);
  const [long, setLong] = useState(false);
  const [open, setOpen] = useState(false);
  useLayoutEffect(() => {
    const heading = text.current!;
    const measure = () =>
      setLong((before) => (heading.classList.contains(clamp) ? heading.scrollHeight > heading.clientHeight + 1 : before));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(heading);
    return () => observer.disconnect();
  }, [children, clamp]);
  return (
    <>
      <h1 ref={text} className={cx(className, "min-w-0 wrap-anywhere", !open && clamp)}>
        {children}
      </h1>
      {long && (
        // a line of its own, named for the title, so that it is not read as a badge or as the button of the text below
        <div>
          <TextToggle open={open} onClick={() => setOpen(!open)}>
            {t(open ? "ui.showLess" : "ui.showWholeTitle")}
          </TextToggle>
        </div>
      )}
    </>
  );
}
