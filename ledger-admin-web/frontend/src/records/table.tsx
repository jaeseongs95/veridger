// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { ArrowDown, ArrowUp } from "lucide-react";
import type { Column, RecordsProps } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { cx } from "@/ui/cx";
import { Menu } from "@/ui/menu";

function Header<T>({ column, tall }: { column: Column<T>; tall?: boolean }) {
  const { sort } = column;
  if (!sort) return column.header;
  const Arrow = sort.ariaSort === "ascending" ? ArrowUp : ArrowDown;
  return (
    <Link href={sort.href} preserveScroll className={cx("group/sort inline-flex", tall ? "min-h-11" : "min-h-6", "items-center gap-1 hover:text-ink", sort.ariaSort && "text-ink")}>
      {column.header}
      <Arrow aria-hidden="true" className={cx("size-3.5", !sort.ariaSort && "opacity-0 group-hover/sort:opacity-60 group-focus-visible/sort:opacity-60")} />
    </Link>
  );
}

/** The list of a tablet or a desktop: one line for a row, the names of the columns stay on the screen. */
export function RecordTable<T>({ label, rows, rowKey, href, columns: given, actions, selection, empty, tall, top }: RecordsProps<T> & { tall?: boolean; top: string }) {
  if (rows.length === 0) return empty;
  // what a row is called stands first, its number and the rest after it
  const columns = [...given.filter((column) => column.main), ...given.filter((column) => !column.main && !column.hidden)];
  const cell = cx("px-3 first:pl-4 last:pr-4", tall ? "h-12" : "h-10");
  return (
    <div className="rounded-lg border bg-surface">
      <table className="w-full border-separate border-spacing-0">
        <caption className="sr-only">{label}</caption>
        <thead>
          <tr>
            {selection && (
              <th scope="col" className={cx("sticky z-10 h-9 w-10 rounded-tl-lg border-b bg-surface pl-4", top)}>
                <span className="sr-only">{t("ui.select")}</span>
              </th>
            )}
            {columns.map((column) => (
              <th
                key={column.key}
                scope="col"
                aria-sort={column.sort?.ariaSort as "ascending" | "descending" | undefined}
                className={cx(
                  "sticky z-10 h-9 border-b bg-surface px-3 text-xs font-medium whitespace-nowrap text-muted first:rounded-tl-lg first:pl-4 last:rounded-tr-lg last:pr-4",
                  top,
                  column.align === "end" ? "text-right" : "text-left",
                )}
              >
                <Header column={column} tall={tall} />
              </th>
            ))}
            {actions && (
              <th scope="col" className={cx("sticky z-10 h-9 w-12 rounded-tr-lg border-b bg-surface", top)}>
                <span className="sr-only">{t("ui.actions")}</span>
              </th>
            )}
          </tr>
        </thead>
        <tbody className="[&>tr:last-child>td]:border-b-0">
          {rows.map((row) => {
            const key = rowKey(row);
            const address = href?.(row);
            return (
              <tr key={key} className="group hover:bg-hover">
                {selection && (
                  <td className={cx("border-b", cell)}>
                    {(selection.can?.(row) ?? true) && (
                      <label className={cx("-my-1 flex items-center", tall ? "size-11" : "size-6")}>
                        <input type="checkbox" aria-label={selection.name(row)} checked={selection.selected.has(key)} onChange={() => selection.toggle(key)} className="size-4 accent-accent" />
                      </label>
                    )}
                  </td>
                )}
                {columns.map((column) => (
                  <td key={column.key} className={cx("border-b", cell, column.align === "end" && "text-right tabular-nums", column.main ? cx("w-full max-w-0 min-w-44 font-medium", !tall && "truncate") : "whitespace-nowrap")}>
                    {column.main && address ? (
                      <Link href={address} className={cx("flex min-h-10 items-center underline-offset-3 hover:underline", tall && "min-h-12 py-1.5")}>
                        <span className={tall ? "line-clamp-2" : "truncate"}>{column.cell(row)}</span>
                      </Link>
                    ) : (
                      column.cell(row)
                    )}
                  </td>
                ))}
                {actions && (
                  <td className="border-b pr-2 text-right">
                    <Menu actions={actions(row)} />
                  </td>
                )}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
