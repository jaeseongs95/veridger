// SPDX-License-Identifier: AGPL-3.0-or-later
import { router, usePage } from "@inertiajs/react";
import { ChevronLeft, ChevronRight } from "lucide-react";
import { useEffect, useRef } from "react";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { chooseRows, chosenRows, fittingRows } from "@/lib/rows";
import type { Paging } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Select } from "@/ui/field";

/** The present address with another number of rows, from its first page. */
function sized(url: string, size: string): string {
  const [path = "/", query] = url.split("?", 2);
  const parameters = new URLSearchParams(query);
  for (const name of [...parameters.keys()]) if (/(cursor|back)$/.test(name)) parameters.delete(name);
  parameters.set("limit", size);
  return `${path}?${parameters}`;
}

/** The pages that were read again for their rows; two lists of one page ask once. */
const reread = new WeakSet<object>();

/**
 * A list that the address gives no size is read again with the size the person chose, or else with as many rows as the window
 * shows. Only a first page that the server drew from its list address is read again: a message or a refused form stays.
 */
function useRowsOfTheWindow(paging: Paging, shown: number, sizes: number[] | undefined) {
  const { url, props } = usePage();
  const nav = useRef<HTMLElement>(null);
  useEffect(() => {
    const { flashKey, flashWarningKey, errors, dialogRefused } = props as Record<string, unknown>;
    if (!sizes?.length || paging.number !== 1 || reread.has(props) || new URLSearchParams(url.split("?", 2)[1]).has("limit")) return;
    if (flashKey || flashWarningKey || dialogRefused || Object.keys(errors ?? {}).length > 0) return;
    const chosen = chosenRows();
    const wanted =
      chosen !== null && sizes.includes(chosen) ? chosen : fittingRows(nav.current?.previousElementSibling, sizes, paging.limit);
    // a list that is shown whole stays so
    if (wanted === null || wanted === paging.limit || !(paging.nextHref || shown > wanted)) return;
    reread.add(props);
    router.get(sized(url, String(wanted)), {}, { replace: true, preserveState: true, preserveScroll: true });
    // once for each address: what the page shows after a form of its own stays as the server drew it
  }, [url]);
  return nav;
}

/** Which rows of the list are on the screen, and the ways to the rows before and after them. */
export function Pager({ paging, total, shown, sizes }: { paging: Paging; total?: number | null; shown: number; sizes?: number[] }) {
  const { url } = usePage();
  const nav = useRowsOfTheWindow(paging, shown, sizes);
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
            router.get(sized(url, event.target.value), {}, { preserveState: true });
          }}
        />
      )}
      {(paging.previousHref || paging.nextHref) &&
        steps.map((step) =>
          step.href ? (
            <ButtonLink key={step.rel} keep rel={step.rel} href={step.href} label={step.label} icon={step.icon} />
          ) : (
            <Button key={step.rel} label={step.label} icon={step.icon} disabled />
          ),
        )}
    </nav>
  );
}
