// SPDX-License-Identifier: AGPL-3.0-or-later

import { useScrollStop } from "@/ui/scrolls";

/** A log or a text in a fixed width with the number of each line. Long lines scroll; the numbers stay. */
export function NumberedText({ text, label }: { text: string; label: string }) {
  const lines = text.replace(/\r\n?/g, "\n").replace(/\n$/, "").split("\n");
  const { ref, tabIndex } = useScrollStop<HTMLDivElement>();
  return (
    <div ref={ref} role="region" aria-label={label} tabIndex={tabIndex} className="flex max-h-[70dvh] overflow-auto rounded-md border bg-sunken font-mono text-xs leading-5">
      <pre aria-hidden="true" className="sticky left-0 shrink-0 border-r bg-sunken py-2 pr-2 pl-3 text-right text-muted select-none">
        {lines.map((_, index) => index + 1).join("\n")}
      </pre>
      <pre className="py-2 pr-4 pl-3">{lines.join("\n")}</pre>
    </div>
  );
}
