// SPDX-License-Identifier: AGPL-3.0-or-later
import { Popover } from "@base-ui/react/popover";
import { ArrowDown, ArrowUp } from "lucide-react";
import { useEffect, useLayoutEffect, useReducer, useRef, useState } from "react";
import type { Column, RecordsProps } from "@/devices/kit";
import { sortAsAsked, useAsked } from "@/lib/asked";
import { MIN_WIDTH, useColumns } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { cx } from "@/ui/cx";
import { Menu } from "@/ui/menu";
import { useRows } from "@/ui/more";
import { useColumnMove } from "./column-drag";
import { ColumnHandle } from "./column-handle";
import { ColumnSettings, ColumnSettingsButton } from "./column-settings";
import { Link } from "@/ui/link";

function Header<T>({ column, tall }: { column: Column<T>; tall?: boolean }) {
  const { sort } = column;
  useAsked();
  if (!sort) return column.header;
  const Arrow = sort.ariaSort === "ascending" ? ArrowUp : ArrowDown;
  return (
    <Link
      href={sortAsAsked(sort.href)}
      preserveScroll
      preserveState
      draggable={false}
      className={cx(
        "group/sort inline-flex max-w-full",
        tall ? "min-h-11 min-w-11" : "min-h-6",
        "items-center gap-1 hover:text-ink",
        sort.ariaSort && "text-ink",
      )}
    >
      <span className="min-w-0 truncate">{column.header}</span>
      <Arrow
        aria-hidden="true"
        className={cx("size-3.5 shrink-0", !sort.ariaSort && "opacity-0 group-hover/sort:opacity-60 group-focus-visible/sort:opacity-60")}
      />
    </Link>
  );
}

/**
 * The columns left out for want of room, with the width each took, and the greatest width of the box at which one that came back did
 * not fit.
 */
interface Squeezed {
  left: { key: string; width: number }[];
  tried: Record<string, number>;
  /** The column that came back last, and the width of the box then. */
  back?: { key: string; room: number };
}

/** What the last layout of the table showed. */
interface Seen {
  /** The widths of the columns when the browser chooses them. */
  natural: Record<string, number>;
  /** The widths on the screen now. */
  current: Record<string, number>;
  /** The table is wider than its box. */
  overflowing: boolean;
  /** The width of the button of the columns, once it was shown. */
  button: number;
}

type TableProps<T> = RecordsProps<T> & { tall?: boolean; top: "top-0" | "top-14" };

/** The place where the heads stick, for the cell that the style draws after them. */
const AFTER_TOP = { "top-0": "after:top-0", "top-14": "after:top-14" } as const;

/** The list of a tablet or a desktop: one line for a row, the names of the columns stay on the screen. */
export function RecordTable<T>(props: TableProps<T>) {
  return props.rows.length === 0 ? props.empty : <Table {...props} />;
}

/**
 * How early a column that the list says it can do without gives way: the higher, the earlier. Columns leave only where the
 * table does not fit its box, which the table measures; a width of the screen alone hides nothing.
 */
const givesWay = <T,>(column: Column<T>) => (column.largeOnly ? 3 : column.wideOnly ? 2 : column.desktopOnly ? 1 : 0);

/** The columns that number the rows. */
const NUMBER = ["id", "no", "code", "case", "rule"];

function Table<T>(props: TableProps<T>) {
  const { name, label, rowKey, href, onOpen, columns: given, actions, selection, tall, top, plain } = props;
  // by default the number of a row stands first in every list, then what it is called, then the rest
  const rank = (column: Column<T>) => (NUMBER.includes(column.key) ? 0 : column.main ? 1 : 2);
  const usual = given.toSorted((a, b) => rank(a) - rank(b));
  const chosen = useColumns(name, usual.map((column) => column.key));
  const box = useRef<HTMLDivElement>(null);
  const { shown: rows, more } = useRows(props, box);
  const useful = chosen.order.map((key) => usual.find((column) => column.key === key)!).filter((column) => column.main || !column.hidden);
  // the columns that the box had no room for, each with the width it took; a column that came back and did not fit is not
  // tried again until the box is wider than it was then
  const [squeezed, setSqueezed] = useState<Squeezed>({ left: [], tried: {} });
  // once the person keeps another set of columns, what gives way is measured anew: a column that they no longer keep must
  // leave again where it left before, and not stay in the place of one that gave way for it
  const kept = chosen.kept.join(".");
  const [measuredFor, setMeasuredFor] = useState(kept);
  if (measuredFor !== kept) {
    setMeasuredFor(kept);
    setSqueezed({ left: [], tried: {} });
  }
  // what another choice of filters took away is not left out for want of room any more
  const out = squeezed.left.filter((one) => useful.some((column) => column.key === one.key));
  const columns = useful.filter((column) => !out.some((one) => one.key === column.key));
  const keys = columns.map((column) => column.key);

  const table = useRef<HTMLTableElement>(null);
  const [seen, setSeen] = useState<Seen>({ natural: {}, current: {}, overflowing: false, button: 0 });
  const [draft, setDraft] = useState<Record<string, number> | null>(null);
  const [settings, setSettings] = useState<HTMLButtonElement | null>(null);
  const [, redraw] = useReducer((count: number) => count + 1, 0);

  const widths = draft ?? chosen.widths;
  const left = useful.filter((column) => !columns.includes(column));
  const places = columns.map((column) => column.key);
  /** Puts a column at the place of the one that stands `toIndex`th on the screen. */
  const move = (key: string, toIndex: number) => chosen.move(key, chosen.order.indexOf(places[toIndex]!));
  const moving = useColumnMove(places, move);
  const width = (column: Column<T>) => widths[column.key] ?? seen.natural[column.key];
  // a column without a width lets the browser lay the table out once more, to learn the width it would give
  const fixed = keys.some((key) => widths[key] !== undefined) && columns.every((column) => width(column) !== undefined);
  const selectionWidth = tall ? 72 : 52;
  // the box in the head takes the rows of this page that can be selected
  const pageKeys = selection ? rows.filter((row) => selection.can?.(row) ?? true).map(rowKey) : [];
  const allChosen = pageKeys.length > 0 && pageKeys.every((key) => selection!.selected.has(key));
  // a small table keeps its columns as they come, unless one had to leave: then the button brings it back
  const settingsShown = !plain || left.length > 0;
  // the column at the end, of the actions or of the button of the columns; the button says in words how many columns are left
  // out, which takes as much room as its words do in the language and the text size of the person, beside the inset of the head
  const endWidth = left.length > 0 ? Math.max(112, seen.button + 16) : tall ? 60 : 48;
  // what the columns of data, the boxes and the actions take; the empty column before the actions takes the room left over
  const taken =
    (selection ? selectionWidth : 0) +
    (actions ? endWidth : 0) +
    columns.reduce((sum, column) => sum + (width(column) ?? MIN_WIDTH), 0);
  // without actions the button of the columns stands in the last head of the data, where it takes no room of its own. It has
  // a column of its own at the right edge where chosen widths make the list scroll sideways, as a head of data that stuck
  // there would hide the others, and where the last column was made so narrow that the button would leave no room to press
  // its head. Both follow from chosen widths only: they hold whatever stands beside them, so the column cannot change the
  // answer.
  const last = columns.at(-1);
  // the least that the last head takes with the button in it: its insets, of which the left one is wider in the first cell of a
  // row, then what is pressed to sort it, or one letter of a head that does not sort, then the gap and the button, which
  // keeps away from the edge of the width. The place of the button does not change its width, which is therefore measured.
  const headBesideButton = () =>
    (!selection && columns.length === 1 ? 16 : 12) +
    16 +
    (last!.sort ? (tall ? 44 : 24) : 12) +
    4 +
    (seen.button || (tall ? 44 : 24)) +
    (last!.align === "end" ? 0 : tall ? 24 : 16);
  const narrow = !actions && settingsShown && fixed && width(last!)! < headBesideButton();
  const pinned = !actions && settingsShown && fixed && (narrow || seen.overflowing);
  // Where the browser chooses the widths, a list that still does not fit, such as one in large text, has the button above the
  // right edge of its box, and its room stays in the head: a column for it would change the widths and with them the answer.
  const floating = !actions && settingsShown && !fixed && seen.overflowing;
  const endShown = !!actions || pinned;
  const total = taken + (pinned ? endWidth : 0);
  // what has to fit the box: a column that the button has only because the list scrolls does not make it scroll
  const needed = narrow ? total : taken;

  useLayoutEffect(() => {
    const current: Record<string, number> = {};
    for (const head of table.current!.querySelectorAll<HTMLElement>("th[data-column]")) {
      const size = Math.ceil(head.getBoundingClientRect().width);
      if (size > 0) current[head.dataset.column!] = size;
    }
    const room = box.current!.clientWidth;
    // chosen widths are sums that nothing on the screen changes, so whether they fit is told by them; a box that is not shown
    // has no room to fill
    const next: Seen = {
      natural: fixed ? seen.natural : current,
      current,
      overflowing: fixed ? room > 0 && needed > room : table.current!.offsetWidth > room,
      // a button that just moved to another head, or that a popup hides, has no width to tell
      button: settings?.offsetWidth || seen.button,
    };
    // a list that does not fit leaves out a column from its end, never its number, its name, its order or one that is kept;
    // widths that the person chose make it scroll instead, so there only a column without a chosen width leaves
    const chosenWidths = keys.some((key) => widths[key] !== undefined);
    // the columns that the list marks as the first to give way go first, then the others, and the essential ones last: a list never
    // grows wider than its box, but it keeps what tells what a row is about for as long as there is room for it
    const candidates = columns.filter(
      (column) =>
        !column.main &&
        !NUMBER.includes(column.key) &&
        !column.sort?.ariaSort &&
        !chosen.kept.includes(column.key) &&
        !(chosenWidths && widths[column.key] !== undefined),
    );
    const others = candidates.filter((column) => !column.essential);
    const dropped = next.overflowing ? (others.toSorted((a, b) => givesWay(a) - givesWay(b)).at(-1) ?? candidates.at(-1)) : undefined;
    if (dropped) {
      // a column can take the very room that it came back for: a longer page has a scroll bar, which goes again with the column.
      // What did not fit is therefore the width that it was tried at, not the narrower one that it left behind
      const back = squeezed.back?.key === dropped.key ? squeezed.back : undefined;
      setSqueezed({
        left: [...out, { key: dropped.key, width: current[dropped.key] ?? MIN_WIDTH }],
        tried: back ? { ...squeezed.tried, [dropped.key]: Math.max(back.room, room) } : squeezed.tried,
        // another column may leave first for the one that came back, which is still the one that was tried
        ...(!back && squeezed.back && { back: squeezed.back }),
      });
      return;
    }
    // the room to spare is what the name column has above its least width, or what the widths leave: of the columns left out, the
    // one left out last that fits there comes back, so that no room stays empty behind a wider one
    const name = table.current!.querySelector<HTMLElement>("tbody td[data-main]");
    if (out.length > 0 && !next.overflowing && name) {
      const spare = fixed ? room - needed : name.getBoundingClientRect().width - Number.parseFloat(getComputedStyle(name).minWidth || "0");
      const fits = out.findLast((column) => spare >= column.width && room > (squeezed.tried[column.key] ?? 0));
      if (fits) {
        setSqueezed({ left: out.filter((column) => column !== fits), tried: squeezed.tried, back: { key: fits.key, room } });
        return;
      }
    }
    if (JSON.stringify(next) !== JSON.stringify(seen)) setSeen(next);
  });
  useEffect(() => {
    const observer = new ResizeObserver(redraw);
    observer.observe(box.current!);
    observer.observe(table.current!);
    return () => observer.disconnect();
  }, []);

  const now = (column: Column<T>) => seen.current[column.key] ?? width(column) ?? MIN_WIDTH;
  /**
   * The widths on the screen: all of them hold once one is chosen, so that an edge stays under the pointer
   * that drags it. A width is rounded up so that no text is cut, and the title gives the room for that. */
  const others = () =>
    Object.fromEntries(
      columns.map((column) => [column.key, column.main && widths[column.key] === undefined ? now(column) - columns.length : now(column)]),
    );
  const resize = (key: string, size: number) => chosen.resize(key, size, others());
  const preview = (key: string) => (size: number | null) => setDraft(size === null ? null : { ...others(), ...chosen.widths, [key]: size });

  // the header row leaves the screen with the page once the box scrolls sideways: it would stick to the box, not the page
  // in a popup it sticks to the top edge of the popup's scrolling body, above the room of its padding, and not below the head of the page
  const stick = cx("sticky z-10", seen.overflowing ? "top-0" : cx(top, "in-[[role=dialog]]:-top-5"));
  // The room that the chosen widths leave is a cell that only the style draws: a cell of the markup, even an empty one hidden
  // from readers, counts as a control to the checks, and none is wanted there. The rows have such a cell below the column of
  // the button too. A head is drawn this way only where no column stands at the end; it sticks with the other heads.
  const roomHead = fixed && !endShown && cx("after:table-cell after:border-b after:bg-surface after:rounded-tr-lg after:sticky after:z-10",
      seen.overflowing ? "after:top-0" : cx(AFTER_TOP[top], "in-[[role=dialog]]:after:-top-5"));
  const roomRow = !actions && (fixed || pinned) && "after:table-cell after:border-b";
  // the button of the columns and the menus of the rows stay at the right edge of a list that scrolls sideways
  const atEnd = seen.overflowing && "right-0 z-20";
  const cell = cx(
    "px-3 first:pl-4",
    !pinned && "last:pr-4",
    tall ? "h-12" : "h-10",
    "overflow-hidden text-ellipsis [&_:focus-visible]:-outline-offset-2",
    // the word that floats above a copied value stands outside of its cell for a moment
    "has-[output:not(:empty)]:overflow-visible",
    // a chosen width holds: what cuts itself or keeps a width of its own follows the cell instead, and nothing is cut unsaid
    fixed && "[&_.truncate]:max-w-full [&_.w-max]:w-auto [&_.w-max]:max-w-full");
  return (
    <Popover.Root>
      <div ref={box} className={cx("@container relative rounded-lg border bg-surface", seen.overflowing && "overflow-x-auto")}>
        {floating && (
          // a line of its own, which stays in the box while the columns are scrolled: it covers no head and no cell
          <div className="sticky left-0 flex justify-end border-b px-1">
            <ColumnSettingsButton ref={setSettings} left={left.length} tall={tall} />
          </div>
        )}
        <table
          ref={table}
          width={fixed ? total : undefined}
          className={cx("border-separate border-spacing-0", fixed ? "min-w-full table-fixed" : "w-full")}
        >
          <caption className="sr-only">{label}</caption>
          {fixed && (
            <colgroup>
              {selection && <col width={selectionWidth} />}
              {columns.map((column) => (
                <col key={column.key} width={width(column)} />
              ))}
              <col />
              {actions && <col width={endWidth} />}
            </colgroup>
          )}
          <thead>
            <tr className={roomHead || undefined}>
              {selection && (
                <th scope="col" className={cx("h-9 w-10 rounded-tl-lg border-b bg-surface pl-4", stick)}>
                  {selection.setAll && pageKeys.length > 0 ? (
                    <label className={cx("-ml-4 grid place-content-center pl-4", tall ? "size-11" : "h-9 w-10")}>
                      <input
                        type="checkbox"
                        aria-label={t("ui.selectPage")}
                        checked={allChosen}
                        ref={(box) => {
                          if (box) box.indeterminate = !allChosen && pageKeys.some((key) => selection.selected.has(key));
                        }}
                        onChange={() => selection.setAll!(pageKeys, !allChosen)}
                        className="size-4 accent-accent"
                      />
                    </label>
                  ) : (
                    <span className="sr-only">{t("ui.select")}</span>
                  )}
                </th>
              )}
              {columns.map((column) => {
                // what a head says lies over the edge that changes its width, which keeps the room beside it
                const header = (
                  <span data-head="" className="relative z-1">
                    <Header column={column} tall={tall} />
                  </span>
                );
                const drop = moving.drop?.key === column.key ? moving.drop.side : null;
                return (
                  <th
                    key={column.key}
                    scope="col"
                    data-column={column.key}
                    aria-label={column.header}
                    aria-sort={column.sort?.ariaSort as "ascending" | "descending" | undefined}
                    {...moving.head(column.key)}
                    className={cx(
                      "group/th h-9 border-b bg-surface px-3 text-xs font-medium whitespace-nowrap text-muted select-none first:rounded-tl-lg first:pl-4 last:pr-4 touch:touch-none",
                      // the corner is that of the last head, which the drawn one is where it stands
                      !roomHead && "last:rounded-tr-lg",
                      stick,
                      column.align === "end" ? "text-right" : "text-left",
                      fixed && "overflow-hidden text-ellipsis [&_:focus-visible]:-outline-offset-2",
                      drop && "after:pointer-events-none after:absolute after:inset-y-0 after:border-accent",
                      drop === "before" && "after:left-0 after:border-l-2",
                      drop === "after" && "after:right-0 after:border-r-2",
                    )}
                  >
                    {!actions && !pinned && settingsShown && column.key === places.at(-1) ? (
                      // a column that ends at its right edge has the button before its head, which stays over the values
                      <span className={cx("flex items-center gap-1", column.align === "end" && "flex-row-reverse")}>
                        {/* beside the button a head keeps its words whole; a chosen width cuts them as it cuts every head */}
                        <span className={cx("flex-1", fixed && "min-w-0 truncate")}>{header}</span>
                        <ColumnSettingsButton
                          ref={setSettings}
                          left={left.length}
                          tall={tall}
                          room={floating}
                          className={column.align === "end" ? undefined : tall ? "mr-6" : "mr-4"}
                        />
                      </span>
                    ) : (
                      header
                    )}
                    <ColumnHandle
                      name={column.header}
                      width={now(column)}
                      preview={preview(column.key)}
                      commit={(size) => resize(column.key, size)}
                      restore={() => chosen.resize(column.key, null)}
                    />
                  </th>
                );
              })}
              {endShown && (
                <th
                  scope="col"
                  colSpan={actions && fixed ? 2 : undefined}
                  aria-label={t(actions ? "ui.actions" : "ui.columns.settings")}
                  // a popup hides the button of the columns: its column must not hide a head there either
                  className={cx(
                    "h-9 rounded-tr-lg border-b bg-surface pr-2 text-right",
                    // Only where the browser chooses the widths: over two columns its width would be shared out between them, and the
                    // column of a button that has its own takes what the sum of the table leaves it
                    actions && !fixed && (tall ? "w-15" : "w-12"),
                    !actions && "in-[[role=dialog]]:invisible",
                    stick,
                    atEnd,
                  )}
                >
                  {actions && <span className="sr-only">{t("ui.actions")}</span>}
                  {settingsShown && <ColumnSettingsButton ref={setSettings} left={left.length} tall={tall} />}
                </th>
              )}
            </tr>
          </thead>
          <tbody className="[&>tr:last-child>*]:border-b-0 [&>tr:last-child]:after:border-b-0">
            {rows.map((row) => {
              const key = rowKey(row);
              const address = href?.(row);
              return (
                <tr key={key} className={cx("group hover:bg-hover", roomRow)}>
                  {selection && (
                    <td className={cx("border-b", cell)}>
                      {(selection.can?.(row) ?? true) && (
                        <label className={cx("-my-1 flex items-center", tall ? "size-11" : "size-6")}>
                          <input
                            type="checkbox"
                            aria-label={selection.name(row)}
                            checked={selection.selected.has(key)}
                            onChange={() => selection.toggle(key)}
                            className="size-4 accent-accent"
                          />
                        </label>
                      )}
                    </td>
                  )}
                  {columns.map((column) => (
                    <td
                      key={column.key}
                      data-main={column.main ? "" : undefined}
                      className={cx(
                        "border-b",
                        cell,
                        column.align === "end" && "text-right tabular-nums",
                        column.main
                          ? // a name is cut only where the whole of it is reached: on the record it opens
                            cx(
                              "font-medium",
                              !fixed && "w-full max-w-0 min-w-42 @max-[40rem]:min-w-36",
                              !tall && (address || onOpen) ? "truncate" : "break-words",
                            )
                          : cx(
                              // a value such as a date takes more lines in a column that was made narrower than it
                              fixed ? "whitespace-normal" : "max-w-96 whitespace-nowrap has-data-whole:max-w-none",
                              column.wrap && !fixed && "@max-3xl:min-w-32 @max-3xl:whitespace-normal",
                            ),
                      )}
                    >
                      {column.main && address ? (
                        <Link
                          href={address}
                          className={cx("flex min-h-10 items-center underline-offset-3 hover:underline", tall && "min-h-12 py-1.5")}
                        >
                          <span className={tall ? "line-clamp-2" : "truncate"}>{column.cell(row)}</span>
                        </Link>
                      ) : column.main && onOpen ? (
                        <button
                          type="button"
                          aria-haspopup="dialog"
                          onClick={() => onOpen(row)}
                          className={cx(
                            "flex min-h-10 max-w-full items-center text-left underline-offset-3 hover:underline",
                            tall && "min-h-12 min-w-11 py-1.5",
                          )}
                        >
                          <span className={tall ? "line-clamp-2" : "truncate"}>{column.cell(row)}</span>
                        </button>
                      ) : column.main && tall ? (
                        <div className="py-1">{column.cell(row)}</div>
                      ) : (
                        column.cell(row)
                      )}
                    </td>
                  ))}
                  {actions && (
                    <td
                      colSpan={fixed ? 2 : undefined}
                      className={cx("border-b pr-2 text-right", seen.overflowing && "sticky right-0 bg-surface group-hover:bg-hover")}
                    >
                      <Menu actions={actions(row)} />
                    </td>
                  )}
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {more}
      <ColumnSettings
        anchor={settings}
        columns={columns.map((column) => ({
          key: column.key,
          name: column.header,
          width: now(column),
          kept: chosen.kept.includes(column.key),
        }))}
        left={left.map((column) => ({ key: column.key, name: column.header }))}
        keep={chosen.keep}
        changed={chosen.changed}
        move={move}
        resize={resize}
        reset={chosen.reset}
      />
    </Popover.Root>
  );
}
