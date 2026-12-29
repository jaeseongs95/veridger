// SPDX-License-Identifier: AGPL-3.0-or-later
// The parts of one page, one at a time.
import { Tabs } from "@base-ui/react/tabs";
import { router } from "@inertiajs/react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { cx } from "./cx";
import { useEdges } from "./edges";

export interface Part {
  /** Stands in the address after the "#", so that a link or a reload opens the same part. */
  key: string;
  title: string;
  count?: number;
  content: ReactNode;
  /** Keeps what was typed into it while another part is open. */
  keep?: boolean;
}

const hash = () => decodeURIComponent(window.location.hash.slice(1));

/**
 * The address holds the part of the page after its "#". Parts `inside` one part divide it further and keep their choice to
 * themselves: the address has room for one choice, and a second one written there would close the part around them.
 */
export function Parts({ parts: given, inside, className }: { parts: (Part | false | null | undefined)[]; /** They divide one tab of the page, so they do not look like its tabs. */ inside?: boolean; className?: string }) {
  const parts = given.filter((part) => !!part);
  const known = (key: string) => parts.some((part) => part.key === key);
  const [chosen, setChosen] = useState(() => (inside ? "" : hash()));
  const list = useRef<HTMLDivElement>(null);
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
      if (visit.method === "get" && visit.url.pathname === window.location.pathname && !visit.url.hash) visit.url.hash = window.location.hash;
    });
  }, [inside]);
  useEffect(() => {
    const tab = list.current?.querySelector<HTMLElement>("[data-active]");
    if (list.current && tab) list.current.scrollLeft = tab.offsetLeft - (list.current.clientWidth - tab.offsetWidth) / 2;
  }, [current]);
  const edges = useEdges(list, parts.length);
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
      <Tabs.List ref={list} className={cx("relative flex snap-x snap-proximity scroll-px-4 overflow-x-auto [scrollbar-width:none] [&>*]:snap-start", edges, inside ? "w-fit max-w-full gap-1 rounded-md bg-sunken p-1" : "gap-5 border-b")}>
        {parts.map((part) => (
          <Tabs.Tab
            key={part.key}
            value={part.key}
            className={cx(
              "flex shrink-0 items-center gap-1.5 text-muted -outline-offset-2 hover:text-ink data-active:font-medium data-active:text-ink touch:min-w-11 touch:justify-center",
              inside ? "min-h-8 rounded-sm px-3 text-sm data-active:bg-surface data-active:shadow-[0_0_0_1px_var(--line)] touch:min-h-11" : "-mb-px min-h-11 border-b-2 border-transparent data-active:border-ink",
            )}
          >
            {part.title}
            {part.count !== undefined && <span className="text-xs text-muted tabular-nums">{part.count}</span>}
          </Tabs.Tab>
        ))}
      </Tabs.List>
      {parts.map((part) => (
        <Tabs.Panel key={part.key} value={part.key} data-part={part.key} keepMounted={part.keep} className="space-y-6 pt-5 outline-offset-4">
          {part.content}
        </Tabs.Panel>
      ))}
    </Tabs.Root>
  );
}
