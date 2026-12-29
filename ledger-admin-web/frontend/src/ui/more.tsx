// SPDX-License-Identifier: AGPL-3.0-or-later
// Long content that starts short: the first of many things, and the beginning of a long text.
import { type ReactNode, useLayoutEffect, useRef, useState } from "react";
import type { RecordsProps } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Button } from "./button";
import { cx } from "./cx";

/** The first `first` of the items, and the button that shows more of them or the first ones again. */
export function useFew<T>(items: T[], first: number, step = 20): { shown: T[]; more: ReactNode } {
  const [added, setAdded] = useState(0);
  const count = first + added;
  const left = items.length - count;
  // a list with one or two more than that is shown whole: a button would take the same room
  if (items.length <= first + 2) return { shown: items, more: null };
  return {
    shown: items.slice(0, count),
    more: (
      <Button look="ghost" onClick={() => setAdded(left > 0 ? added + step : 0)}>
        {left > 0 ? t("ui.showMore", Math.min(step, left), left) : t("ui.showLess")}
      </Button>
    ),
  };
}

/** The first rows of a list that the server does not divide into pages, always with those that are selected. */
export function useRows<T>({ rows, paged, rowKey, selection }: RecordsProps<T>) {
  const last = selection ? rows.findLastIndex((row) => selection.selected.has(rowKey(row))) : -1;
  return useFew(rows, paged ? rows.length : Math.max(50, last + 1), 50);
}

/** A text that shows its beginning when it is long. What gets the focus inside, such as a link, opens it. */
export function LongText({ children }: { children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null);
  const [long, setLong] = useState(false);
  const [open, setOpen] = useState(false);
  useLayoutEffect(() => {
    const text = box.current!;
    const measure = () => setLong(text.scrollHeight > 1.25 * Number.parseFloat(getComputedStyle(text).getPropertyValue("--room")) * Number.parseFloat(getComputedStyle(document.documentElement).fontSize));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(text.firstElementChild ?? text);
    return () => observer.disconnect();
  }, []);
  const cut = long && !open;
  return (
    <div>
      <div ref={box} onFocusCapture={() => cut && setOpen(true)} className={cx("[--room:22]", cut && "max-h-[22rem] overflow-hidden mask-b-from-75%")}>
        <div>{children}</div>
      </div>
      {long && (
        <Button look="ghost" aria-expanded={open} className="mt-1" onClick={() => setOpen(!open)}>
          {t(open ? "ui.showLess" : "ui.showAll")}
        </Button>
      )}
    </div>
  );
}

/** Names beside each other, such as the milestones of a record: the first ones, and the others on request. */
export function Names({ items, first = 5 }: { items: ReactNode[]; first?: number }) {
  const { shown, more } = useFew(items, first, items.length);
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
      {shown}
      {more}
    </div>
  );
}

/** The name of a page. A very long one shows its first lines. */
export function Title({ children, className }: { children: string; className: string }) {
  const text = useRef<HTMLHeadingElement>(null);
  const [long, setLong] = useState(false);
  const [open, setOpen] = useState(false);
  useLayoutEffect(() => {
    const heading = text.current!;
    const measure = () => setLong((before) => (heading.classList.contains("line-clamp-3") ? heading.scrollHeight > heading.clientHeight + 1 : before));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(heading);
    return () => observer.disconnect();
  }, [children]);
  return (
    <>
      <h1 ref={text} className={cx(className, "min-w-0 wrap-anywhere", !open && "line-clamp-3")}>
        {children}
      </h1>
      {long && (
        <Button look="ghost" aria-expanded={open} className="-mx-3 text-muted" onClick={() => setOpen(!open)}>
          {t(open ? "ui.showLess" : "ui.showAll")}
        </Button>
      )}
    </>
  );
}
