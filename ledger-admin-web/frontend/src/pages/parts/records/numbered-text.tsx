// SPDX-License-Identifier: AGPL-3.0-or-later
import { ArrowDownToLine, ArrowUpToLine, ChevronDown, ChevronUp } from "lucide-react";
import { useState } from "react";
import { t } from "@/lib/i18n";
import { SearchBox } from "@/records/controls";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { useScrollStop } from "@/ui/scrolls";

/**
 * The box of a file read on its own page takes what the head above it and, on a narrow screen, the bar below it leave of the
 * screen; the text is shown in a code block of a record too, so it goes by the width of the screen, not by the kit of a device.
 */
const READING = "max-h-[max(15rem,calc(100dvh-27rem))] sm:max-h-[max(20rem,calc(100dvh-19rem))] lg:max-h-[max(20rem,calc(100dvh-13rem))]";

// the room of the number and the hanging indent of a wrapped line have the same width; five digits need the wider one
const NARROW = "pl-[calc(5ch+1.5rem)] indent-[calc(-5ch-1.5rem)] before:w-[calc(5ch+0.75rem)]";
const WIDE = "pl-[calc(7ch+1.5rem)] indent-[calc(-7ch-1.5rem)] before:w-[calc(7ch+0.75rem)]";

/**
 * A log or a text in a fixed width with the number of each line, read in a box of its own so that the page stays about a screen.
 * Long lines scroll and the numbers stay, or they are wrapped below their first character; `wrapped` sets how it opens. `find`
 * adds a search for lines and the ways to both ends; `short` leaves room for what stands around it in a popup.
 */
export function NumberedText({ text, label, wrapped = false, find, short }: { text: string; label: string; wrapped?: boolean; find?: boolean; short?: boolean }) {
  const lines = text.replace(/\r\n?/g, "\n").replace(/\n$/, "").split("\n");
  const { ref, tabIndex } = useScrollStop<HTMLDivElement>();
  const [wrap, setWrap] = useState(wrapped);
  const [query, setQuery] = useState("");
  const [place, setPlace] = useState(0);
  const gutter = lines.length < 100_000 ? NARROW : WIDE;
  const matching = (words: string) => {
    const sought = words.toLowerCase();
    return sought ? lines.flatMap((line, index) => (line.toLowerCase().includes(sought) ? [index] : [])) : [];
  };
  const matches = matching(query);
  const marked = matches[place];
  // the box scrolls, not the page: what is around it stays where it is
  const show = (index: number) => {
    const line = ref.current?.querySelector<HTMLElement>(`[data-line="${index + 1}"]`);
    if (line) ref.current!.scrollTop = line.offsetTop - ref.current!.clientHeight / 2;
  };
  const step = (found: number[], to: number) => {
    if (found.length === 0) return;
    const next = (to + found.length) % found.length;
    setPlace(next);
    show(found[next]!);
  };
  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        {find && (
          <>
            <SearchBox
              label={t("attachment.find")}
              value={query || null}
              className="min-w-40 flex-1 sm:max-w-72"
              onSearch={(words) => {
                setQuery(words);
                // the same words again go to the next line that has them
                const found = matching(words);
                if (words === query) step(found, place + 1);
                else {
                  setPlace(0);
                  step(found, 0);
                }
              }}
            />
            {query && (
              <span className="flex items-center gap-1">
                <span role="status" className="text-sm text-muted tabular-nums">
                  {matches.length === 0 ? t("attachment.find.none") : t("attachment.find.count", place + 1, matches.length)}
                </span>
                <Button label={t("attachment.find.previous")} icon={<ChevronUp />} disabled={matches.length === 0} onClick={() => step(matches, place - 1)} />
                <Button label={t("attachment.find.next")} icon={<ChevronDown />} disabled={matches.length === 0} onClick={() => step(matches, place + 1)} />
              </span>
            )}
            <span className="flex items-center gap-1">
              <Button look="ghost" icon={<ArrowUpToLine />} onClick={() => ref.current && (ref.current.scrollTop = 0)}>
                {t("attachment.top")}
              </Button>
              <Button look="ghost" icon={<ArrowDownToLine />} onClick={() => ref.current && (ref.current.scrollTop = ref.current.scrollHeight)}>
                {t("attachment.bottom")}
              </Button>
            </span>
          </>
        )}
        <label className="flex w-fit min-h-6 items-center gap-2 text-sm touch:min-h-11">
          <input type="checkbox" checked={wrap} onChange={(event) => setWrap(event.target.checked)} className="size-4 accent-accent" />
          {t("attachment.wrap")}
        </label>
      </div>
      <div
        ref={ref}
        role="region"
        aria-label={label}
        tabIndex={tabIndex}
        className={cx("relative overflow-auto rounded-md border bg-sunken font-mono text-xs leading-5", short ? "max-h-[36dvh]" : find ? READING : "max-h-[70dvh]")}
      >
        <pre className={cx("py-2", wrap ? "break-words whitespace-pre-wrap [overflow-wrap:anywhere]" : "w-max min-w-full")}>
          {lines.map((line, index) => (
            <span
              key={index}
              data-line={index + 1}
              className={cx(
                "block pr-4 before:sticky before:left-0 before:mr-3 before:inline-block before:border-r before:bg-sunken before:pr-2 before:text-right before:indent-0 before:text-muted before:content-[attr(data-line)] before:select-none",
                gutter,
                index === marked && "bg-warn-soft",
              )}
            >
              {index < lines.length - 1 ? `${line}\n` : line}
            </span>
          ))}
        </pre>
      </div>
    </div>
  );
}
