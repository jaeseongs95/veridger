// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { t } from "@/lib/i18n";
import { cx } from "@/ui/cx";
import { useScrollStop } from "@/ui/scrolls";

// the room of the number and the hanging indent of a wrapped line have the same width; five digits need the wider one
const NARROW = "pl-[calc(5ch+1.5rem)] indent-[calc(-5ch-1.5rem)] before:w-[calc(5ch+0.75rem)]";
const WIDE = "pl-[calc(7ch+1.5rem)] indent-[calc(-7ch-1.5rem)] before:w-[calc(7ch+0.75rem)]";

/**
 * A log or a text in a fixed width with the number of each line. Long lines scroll and the numbers stay, or they are wrapped
 * below their first character; `wrapped` sets how it opens, `whole` leaves the scrolling to the page.
 */
export function NumberedText({ text, label, wrapped = false, whole }: { text: string; label: string; wrapped?: boolean; whole?: boolean }) {
  const lines = text.replace(/\r\n?/g, "\n").replace(/\n$/, "").split("\n");
  const { ref, tabIndex } = useScrollStop<HTMLDivElement>();
  const [wrap, setWrap] = useState(wrapped);
  const gutter = lines.length < 100_000 ? NARROW : WIDE;
  return (
    <div className="space-y-2">
      <label className="flex w-fit min-h-6 items-center gap-2 text-sm touch:min-h-11">
        <input type="checkbox" checked={wrap} onChange={(event) => setWrap(event.target.checked)} className="size-4 accent-accent" />
        {t("attachment.wrap")}
      </label>
      <div ref={ref} role="region" aria-label={label} tabIndex={tabIndex} className={cx("overflow-auto rounded-md border bg-sunken font-mono text-xs leading-5", !whole && "max-h-[70dvh]")}>
        <pre className={cx("py-2", wrap ? "break-words whitespace-pre-wrap [overflow-wrap:anywhere]" : "w-max min-w-full")}>
          {lines.map((line, index) => (
            <span
              key={index}
              data-line={index + 1}
              className={cx(
                "block pr-4 before:sticky before:left-0 before:mr-3 before:inline-block before:border-r before:bg-sunken before:pr-2 before:text-right before:indent-0 before:text-muted before:content-[attr(data-line)] before:select-none",
                gutter,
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
