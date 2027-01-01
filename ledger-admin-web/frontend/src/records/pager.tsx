// SPDX-License-Identifier: AGPL-3.0-or-later
import { router, usePage } from "@inertiajs/react";
import { ChevronLeft, ChevronRight } from "lucide-react";
import { useEffect, useRef } from "react";
import { askedFor, stepAsAsked, useAsked } from "@/lib/asked";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { chooseRows, fittingRows, rememberRows } from "@/lib/rows";
import type { Paging } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Select } from "@/ui/field";
import { PAGE_ROWS } from "@/ui/more";

/** The present address with another number of rows, from its first page. */
function sized(url: string, size: string): string {
  const [path = "/", query] = url.split("?", 2);
  const parameters = new URLSearchParams(query);
  for (const name of [...parameters.keys()]) if (/(cursor|back)$/.test(name)) parameters.delete(name);
  parameters.set("limit", size);
  return `${path}?${parameters}`;
}

/**
 * Remembers for the next openings how many rows of this list the window shows; the list on the screen stays as the server
 * answered it. The count goes up to the rows of a list without a choice, also where this answer holds fewer. A list that is a
 * part of a page stands lower, so what the window shows of it is not remembered.
 */
function useRememberedRows(sizes: number[] | undefined, part: boolean) {
  const { url, props } = usePage();
  const nav = useRef<HTMLElement>(null);
  useEffect(() => {
    if (!sizes?.length) return;
    // a message or a refused form takes room above the list, which it does not take at the next opening
    const { flashKey, flashWarningKey, errors, dialogRefused } = props as Record<string, unknown>;
    if (flashKey || flashWarningKey || dialogRefused || Object.keys(errors ?? {}).length > 0) return;
    rememberRows(part ? null : fittingRows(nav.current?.previousElementSibling, sizes, PAGE_ROWS));
    // once for each address
  }, [url]);
  return nav;
}

/** Which rows of the list are on the screen, and the ways to the rows before and after them. */
export function Pager({
  paging,
  total,
  shown,
  sizes,
  part = false,
}: {
  paging: Paging;
  total?: number | null;
  shown: number;
  sizes?: number[];
  /** The list is a part of the page of a record or a milestone. */
  part?: boolean;
}) {
  const { url } = usePage();
  const nav = useRememberedRows(sizes, part);
  useAsked();
  if (shown === 0) return null;
  const first = (paging.number - 1) * paging.limit + 1;
  const range = `${count(first)}–${count(first + shown - 1)}`;
  const steps = [
    { href: paging.previousHref, label: t("paging.previous"), icon: <ChevronLeft />, rel: "prev" },
    { href: paging.nextHref, label: t("paging.next"), icon: <ChevronRight />, rel: "next" },
  ];
  return (
    <nav ref={nav} aria-label={t("paging.label")} className="flex flex-wrap items-center gap-2 text-sm text-muted">
      <p className="mr-auto tabular-nums">{total === null || total === undefined ? t("ui.range", range) : t("ui.rangeOf", range, total)}</p>
      {/* a list that fits on the smallest page has nothing to choose */}
      {sizes && sizes.length > 0 && (paging.previousHref || paging.nextHref || shown > Math.min(...sizes)) && (
        <Select
          aria-label={t("paging.size")}
          className="w-auto"
          value={String(paging.limit)}
          options={sizes.map((size) => ({ value: String(size), label: t("ui.rows", size) }))}
          onChange={(event) => {
            chooseRows(Number(event.target.value));
            const [path = ""] = url.split("?", 1);
            const asked = askedFor(path);
            router.get(sized(asked ? `${path}?${asked}` : url, event.target.value), {}, { preserveState: true });
          }}
        />
      )}
      {(paging.previousHref || paging.nextHref) &&
        steps.map((step) =>
          step.href ? (
            <ButtonLink key={step.rel} keep rel={step.rel} href={stepAsAsked(step.href, url)} label={step.label} icon={step.icon} />
          ) : (
            <Button key={step.rel} label={step.label} icon={step.icon} disabled />
          ),
        )}
    </nav>
  );
}
