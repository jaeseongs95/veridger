// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { ChevronRight } from "lucide-react";
import { type ReactNode, useEffect, useRef } from "react";
import { t } from "@/lib/i18n";
import { cx } from "./cx";
import { useEdges } from "./edges";

/** A part of a page with its name. Parts are told apart by space and one line, not by a box in a box. */
export const Section = ({ id, title, quiet, count, description, actions, children, className }: { id?: string; title: string; /** The name is on the tab above; it is only told to a screen reader. */ quiet?: boolean; count?: number; description?: ReactNode; actions?: ReactNode; children: ReactNode; className?: string }) => (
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
export const Card = ({ children, className }: { children: ReactNode; className?: string }) => <div className={cx("rounded-lg border bg-surface p-5", className)}>{children}</div>;

/** Names and values of one record. */
export const Facts = ({ items, className }: { items: ([string, ReactNode] | false | null | undefined)[]; className?: string }) => (
  <dl className={cx("grid grid-cols-[fit-content(38%)_minmax(0,1fr)] items-baseline gap-x-5 gap-y-2.5", className)}>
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
  <div className="grid justify-items-center gap-2 rounded-lg border border-dashed px-6 py-12 text-center">
    <p className="font-medium">{title}</p>
    {children && <div className="max-w-[56ch] text-muted">{children}</div>}
    {action && <div className="mt-2">{action}</div>}
  </div>
);

export interface Tab {
  label: string;
  href: string;
  count?: number;
  current: boolean;
}

/** The pages of one subject, as a row that scrolls on a narrow screen. */
export function Tabs({ label, tabs, className }: { label: string; tabs: Tab[]; className?: string }) {
  const row = useRef<HTMLElement>(null);
  const current = tabs.find((tab) => tab.current)?.href;
  useEffect(() => {
    const tab = row.current?.querySelector<HTMLElement>("[aria-current]");
    if (row.current && tab) row.current.scrollLeft = tab.offsetLeft - (row.current.clientWidth - tab.offsetWidth) / 2;
  }, [current]);
  const edges = useEdges(row, tabs.length);
  return (
    <nav ref={row} aria-label={label} className={cx("relative flex snap-x snap-proximity scroll-px-4 gap-5 overflow-x-auto border-b [scrollbar-width:none] [&>*]:snap-start", edges, className)}>
      {tabs.map((tab) => (
        <Link
          key={tab.href}
          href={tab.href}
          preserveScroll
          aria-current={tab.current ? "page" : undefined}
          className="-mb-px flex min-h-11 shrink-0 items-center gap-1.5 touch:min-w-11 touch:justify-center border-b-2 border-transparent text-muted -outline-offset-2 hover:text-ink aria-[current]:border-ink aria-[current]:font-medium aria-[current]:text-ink"
        >
          {tab.label}
          {tab.count !== undefined && <span className="text-xs text-muted tabular-nums">{tab.count}</span>}
        </Link>
      ))}
    </nav>
  );
}

/** A part that most readers do not need, closed until it is asked for. Inside a card it is `plain`: a box in a box is noise. */
export const Disclosure = ({ title, open, plain, children }: { title: ReactNode; open?: boolean; plain?: boolean; children: ReactNode }) => (
  <details open={open} className={cx("group", !plain && "rounded-md border bg-surface")}>
    <summary className={cx("flex min-h-8 touch:min-h-11 list-none items-center gap-2 rounded-md font-medium [&::-webkit-details-marker]:hidden", plain ? "w-fit pr-2 text-sm text-muted hover:text-ink" : "min-h-11 px-4 py-2 hover:bg-hover")}>
      <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted transition-transform group-open:rotate-90" />
      {title}
    </summary>
    <div className={plain ? "pt-2" : "border-t p-4"}>{children}</div>
  </details>
);

/** How much of something is done. */
export const Meter = ({ done, total, className }: { done: number; total: number; className?: string }) => (
  <div
    role="progressbar"
    aria-valuemin={0}
    aria-valuemax={total}
    aria-valuenow={done}
    aria-label={t("ui.progress", done, total)}
    className={cx("h-1.5 overflow-hidden rounded-full bg-sunken", className)}
  >
    <svg aria-hidden="true" className="block size-full">
      <rect width={`${total === 0 ? 0 : (done / total) * 100}%`} height="100%" rx="3" className="fill-good" />
    </svg>
  </div>
);
