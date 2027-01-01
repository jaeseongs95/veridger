// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronRight } from "lucide-react";
import { shouldIntercept } from "@inertiajs/core";
import { type ReactNode, useState } from "react";
import { t } from "@/lib/i18n";
import { cx } from "./cx";
import { Link } from "@/ui/link";

/** A part of a page with its name. Parts are told apart by space and one line, not by a box in a box. */
export const Section = ({
  id,
  title,
  quiet,
  count,
  description,
  actions,
  children,
  className,
}: {
  id?: string;
  title: string;
  /** The name is on the tab above; it is only told to a screen reader. */ quiet?: boolean;
  count?: number;
  description?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) => (
  <section id={id} aria-label={title} className={cx("space-y-3", className)}>
    <div className={cx("flex flex-wrap items-center gap-x-3 gap-y-1", !quiet && "min-h-8")}>
      <h2 className={quiet ? "sr-only" : "text-md font-semibold"}>
        {title}
        {count !== undefined && <span className="ml-2 font-normal text-muted tabular-nums">{count}</span>}
      </h2>
      {actions && <div className="ml-auto flex items-center gap-2">{actions}</div>}
      {description && <p className="basis-full text-sm text-muted">{description}</p>}
    </div>
    {children}
  </section>
);

/** A surface for things that belong together, such as the settings of one kind. */
export const Card = ({ children, className }: { children: ReactNode; className?: string }) => (
  <div className={cx("rounded-lg border bg-surface p-5", className)}>{children}</div>
);

/** Names and values of one record. */
export const Facts = ({ items, className }: { items: ([string, ReactNode] | false | null | undefined)[]; className?: string }) => (
  <dl className={cx("grid grid-cols-[fit-content(38%)_minmax(0,1fr)] max-[19rem]:grid-cols-1 items-baseline gap-x-5 gap-y-2.5", className)}>
    {items
      .filter((item) => !!item)
      .map(([name, value]) => (
        <div key={name} className="contents">
          <dt className="text-muted">{name}</dt>
          <dd className="min-w-0">{value}</dd>
        </div>
      ))}
  </dl>
);

/** Why there is nothing here, and what to do next. */
export const Empty = ({ title, children, action }: { title: string; children?: ReactNode; action?: ReactNode }) => (
  <div data-empty="" className="grid justify-items-center gap-2 rounded-lg border border-dashed px-6 py-12 text-center">
    <p className="font-medium">{title}</p>
    {children && <div className="max-w-[56ch] text-muted">{children}</div>}
    {action && <div className="mt-2">{action}</div>}
  </div>
);

export interface Tab {
  label: string;
  href: string;
  count?: number;
  /** The number is told to a screen reader only. */
  quietCount?: boolean;
  current: boolean;
  /** Shows the tab with what the page already has; its address stays a link, which also opens it in a new window. */
  onShow?: () => void;
}

/** The pages of one subject, as a row that goes on to a second line on a narrow screen, so that every page is in sight. */
export function Tabs({ label, tabs, className }: { label: string; tabs: Tab[]; className?: string }) {
  return (
    <nav aria-label={label} className={cx("flex flex-wrap gap-x-5 border-b", className)}>
      {tabs.map((tab) => {
        const look = "-mb-px flex min-h-11 shrink-0 items-center gap-1.5 touch:min-w-11 touch:justify-center border-b-2 border-transparent text-muted -outline-offset-2 hover:text-ink aria-[current]:border-ink aria-[current]:font-medium aria-[current]:text-ink";
        const words = (
          <>
            {tab.label}
            {tab.count !== undefined && <span className={tab.quietCount ? "sr-only" : "text-xs text-muted tabular-nums"}>{tab.count}</span>}
          </>
        );
        const { onShow } = tab;
        if (!onShow) {
          return (
            <Link key={tab.href} href={tab.href} preserveScroll aria-current={tab.current ? "page" : undefined} className={look}>
              {words}
            </Link>
          );
        }
        return (
          <a
            key={tab.href}
            href={tab.href}
            aria-current={tab.current ? "page" : undefined}
            className={look}
            onClick={(event) => {
              // a press that asks for a new window or a download is left to the browser
              if (!shouldIntercept(event)) return;
              event.preventDefault();
              onShow();
            }}
          >
            {words}
          </a>
        );
      })}
    </nav>
  );
}

/**
 * A part that most readers do not need, closed until it is asked for. Inside a card it is `plain`: a box in a box is noise. What
 * is `later` is drawn at the first opening and kept then; the search of the browser does not find it before that.
 */
export function Disclosure({
  title,
  open,
  plain,
  later,
  children,
}: {
  title: ReactNode;
  open?: boolean;
  plain?: boolean;
  later?: boolean;
  children: ReactNode;
}) {
  const [opened, setOpened] = useState(false);
  if (open && !opened) setOpened(true);
  return (
    // the event tells of an opening from elsewhere, such as by the browser; a press draws at once, without waiting for it
    <details open={open} onToggle={(event) => event.currentTarget.open && setOpened(true)} className={cx("group", !plain && "rounded-md border bg-surface")}>
      <summary
        onClick={() => setOpened(true)}
        className={cx(
          "flex min-h-8 touch:min-h-11 list-none items-center gap-2 rounded-md font-medium [&::-webkit-details-marker]:hidden",
          plain ? "w-fit pr-2 text-sm text-muted hover:text-ink" : "min-h-11 px-4 py-2 hover:bg-hover",
        )}
      >
        <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted transition-transform group-open:rotate-90" />
        {title}
      </summary>
      <div className={plain ? "pt-2" : "border-t p-4"}>{(!later || opened) && children}</div>
    </details>
  );
}

/** How much of something is done. */
export const Meter = ({ done, total, className }: { done: number; total: number; className?: string }) => (
  // nothing to do is an empty bar: the largest value of a progress element has to be above zero
  <progress
    value={done}
    max={total || 1}
    aria-label={t("ui.progress", done, total)}
    className={cx("block h-1.5 w-full overflow-hidden rounded-full", className)}
  />
);
