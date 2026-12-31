// SPDX-License-Identifier: AGPL-3.0-or-later
// The parts of one page, one at a time.
import { Tabs } from "@base-ui/react/tabs";
import { router } from "@inertiajs/react";
import { type ReactNode, useEffect, useState } from "react";
import { flushSync } from "react-dom";
import { t } from "@/lib/i18n";
import { cx } from "./cx";

export interface Part {
  /** Stands in the address after the "#", so that a link or a reload opens the same part. */
  key: string;
  title: string;
  count?: number;
  content: ReactNode;
  /** Keeps what was typed into it while another part is open. */
  keep?: boolean;
}

/** The part that the address names. Anyone can write an address, so one that cannot be decoded is taken as it is. */
const hash = () => {
  const written = window.location.hash.slice(1);
  try {
    return decodeURIComponent(written);
  } catch (failure) {
    if (!(failure instanceof URIError)) throw failure;
    console.error("the part in the address could not be decoded", failure);
    return written;
  }
};

/**
 * The address holds the part of the page after its "#". Parts `inside` one part divide it further and keep their choice to
 * themselves: the address has room for one choice, and a second one written there would close the part around them.
 */
export function Parts({
  parts: given,
  inside,
  label,
  className,
}: {
  parts: (Part | false | null | undefined)[];
  /** The name of the row of tabs, for a screen reader. */ label?: string;
  /** They divide one tab of the page, so they do not look like its tabs. */ inside?: boolean;
  className?: string;
}) {
  const parts = given.filter((part) => !!part);
  const known = (key: string) => parts.some((part) => part.key === key);
  const [chosen, setChosen] = useState(() => (inside ? "" : hash()));
  const current = known(chosen) ? chosen : (parts[0]?.key ?? "");
  useEffect(() => {
    if (inside) return;
    const moved = () => setChosen(hash());
    window.addEventListener("hashchange", moved);
    return () => window.removeEventListener("hashchange", moved);
  }, [inside]);
  // the next rows or a filter of this page open it anew, with the same part
  useEffect(() => {
    if (inside) return;
    return router.on("before", ({ detail: { visit } }) => {
      if (visit.method === "get" && visit.url.pathname === window.location.pathname && !visit.url.hash)
        visit.url.hash = window.location.hash;
    });
  }, [inside]);
  if (parts.length < 2) return <div className={className}>{parts[0]?.content}</div>;
  const choose = (key: string) => {
    setChosen(key);
    if (!inside) window.history.replaceState(window.history.state, "", `#${key}`);
  };
  return (
    <Tabs.Root
      value={current}
      onValueChange={choose}
      // a field that the browser refuses in a closed part opens that part: the browser can show a field only when it is on the screen
      onInvalidCapture={(event) => {
        const key = (event.target as HTMLElement).closest<HTMLElement>("[data-part]")?.dataset.part;
        if (key && key !== current) flushSync(() => choose(key));
      }}
      className={cx("min-w-0", className)}
    >
      {/* the tabs go on to a second line where they do not fit, so that no tab is out of sight */}
      <Tabs.List
        aria-label={label ?? t(inside ? "ui.parts.inside" : "ui.parts")}
        className={cx("flex flex-wrap", inside ? "w-fit max-w-full gap-1 rounded-md bg-sunken p-1" : "gap-x-5 border-b")}
      >
        {parts.map((part) => (
          <Tabs.Tab
            key={part.key}
            value={part.key}
            className={cx(
              "flex max-w-full shrink-0 items-center gap-1.5 text-muted -outline-offset-2 hover:text-ink data-active:font-medium data-active:text-ink touch:min-w-11 touch:justify-center",
              inside
                ? "min-h-8 rounded-sm px-3 text-sm data-active:bg-surface data-active:shadow-[0_0_0_1px_var(--line)] touch:min-h-11"
                : "-mb-px min-h-11 border-b-2 border-transparent data-active:border-ink",
            )}
          >
            {part.title}
            {part.count !== undefined && <span className="text-xs text-muted tabular-nums">{part.count}</span>}
          </Tabs.Tab>
        ))}
      </Tabs.List>
      {parts.map((part) => (
        <Tabs.Panel
          key={part.key}
          value={part.key}
          data-part={part.key}
          keepMounted={part.keep}
          className="space-y-6 pt-5 outline-offset-4"
        >
          {part.content}
        </Tabs.Panel>
      ))}
    </Tabs.Root>
  );
}
