// SPDX-License-Identifier: AGPL-3.0-or-later
// The columns of a list changed with buttons, for those who cannot drag.
import { Popover } from "@base-ui/react/popover";
import { ArrowLeft, ArrowRight, Eye, EyeOff, Minus, Plus, Settings2 } from "lucide-react";
import { type ReactNode, useLayoutEffect, useRef } from "react";
import { MIN_WIDTH } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";

const STEP = 16;
// every row has columns of the same fixed widths, those of its buttons, so that each name stands over its buttons; a subgrid
// would say it once, but the oldest browsers of the build have none and the rows fell into one column
const ROW = "grid grid-cols-[minmax(0,1fr)_4rem_4rem_2rem] items-center gap-x-1 touch:grid-cols-[minmax(0,1fr)_5.5rem_5.5rem_2.75rem]";

/**
 * Stands in the last head; `ref` tells where the popup opens. The number of the columns that the narrow list leaves out stands on it.
 * As `room` it only holds the place of the button, so that the widths stay as they are while the button stands elsewhere.
 */
export function ColumnSettingsButton({
  left,
  tall,
  className,
  ref,
  room,
}: {
  left: number;
  tall?: boolean;
  className?: string;
  ref?: (button: HTMLButtonElement | null) => void;
  room?: boolean;
}) {
  const name = left > 0 ? t("ui.columns.settingsLeft", left) : t("ui.columns.settings");
  const look = cx(
    "inline-flex shrink-0 items-center justify-center gap-1 rounded-md text-muted hover:bg-hover hover:text-ink",
    tall ? "-my-1 h-11 min-w-11" : "h-6 min-w-6",
    // the short lists of a popup keep their columns as they come: a popup over the popup would be needed to change them
    "in-[[role=dialog]]:hidden",
    left > 0 && "px-1.5",
    className,
  );
  const inside = (
    <>
      <Settings2 aria-hidden="true" className="size-4" />
      {/* the columns that the narrow list leaves out are told in words, not by a bare number */}
      {left > 0 && (
        <span aria-hidden="true" className="text-xs font-medium whitespace-nowrap text-ink">
          {t("ui.columns.leftShort", left)}
        </span>
      )}
    </>
  );
  return room ? (
    <span aria-hidden="true" className={cx(look, "invisible")}>
      {inside}
    </span>
  ) : (
    <Popover.Trigger ref={ref} data-nodrag aria-label={name} title={name} className={look}>
      {inside}
    </Popover.Trigger>
  );
}

interface Props {
  anchor: HTMLElement | null;
  columns: { key: string; name: string; width: number; kept: boolean }[];
  /** What the narrow list leaves out. */
  left: { key: string; name: string }[];
  keep: (key: string, on: boolean) => void;
  changed: boolean;
  move: (key: string, toIndex: number) => void;
  resize: (key: string, width: number) => void;
  reset: () => void;
}

/** Stands beside the table, so that it stays open while its button goes to another head. */
export function ColumnSettings({ anchor, columns, left, changed, move, resize, keep, reset }: Props) {
  const popup = useRef<HTMLDivElement>(null);
  const pressed = useRef<string | null>(null);
  // a row that moved on the page has lost the focus
  useLayoutEffect(() => {
    const button = pressed.current && popup.current?.querySelector<HTMLElement>(`[data-press="${pressed.current}"]`);
    if (!button) return;
    button.focus();
    pressed.current = null;
  });
  // a button at its end stays focusable, so it is not `disabled`
  const button = (key: string, action: string, name: string, icon: ReactNode, off: boolean, run: () => void, then = action) => (
    <Button
      look="ghost"
      label={t(`ui.columns.${action}`, name)}
      icon={icon}
      data-press={`${key}:${action}`}
      aria-disabled={off}
      className="aria-disabled:opacity-40"
      onClick={() => {
        if (off) return;
        pressed.current = `${key}:${then}`;
        run();
      }}
    />
  );
  return (
    <Popover.Portal>
      <Popover.Positioner positionMethod="fixed" anchor={anchor} sideOffset={6} align="end" collisionPadding={12} className="z-50">
        <Popover.Popup
          ref={popup}
          aria-label={t("ui.columns.settings")}
          finalFocus={() => anchor}
          className="max-h-[var(--available-height)] w-80 touch:w-96 max-w-[var(--available-width)] overflow-y-auto rounded-lg bg-surface p-2 text-left font-normal text-ink shadow-pop outline-none"
        >
          <h2 className="px-2 pt-1 pb-2 text-sm font-medium">{t("ui.columns.settings")}</h2>
          <ul>
            {/* the names over the buttons tell what each pair changes: the place of a column and its width */}
            <li aria-hidden="true" className={cx(ROW, "text-xs text-muted")}>
              <span className="px-2">{t("ui.columns.column")}</span>
              <span className="text-center">{t("ui.columns.order")}</span>
              <span className="text-center">{t("ui.columns.width")}</span>
              <span />
            </li>
            {columns.map((column, index) => (
              <li key={column.key} className={ROW}>
                <span className="min-w-0 px-2 text-sm break-words">{column.name}</span>
                <span className="flex">
                  {button(column.key, "forward", column.name, <ArrowLeft />, index === 0, () => move(column.key, index - 1))}
                  {button(column.key, "backward", column.name, <ArrowRight />, index === columns.length - 1, () =>
                    move(column.key, index + 1),
                  )}
                </span>
                <span className="flex">
                  {button(column.key, "narrower", column.name, <Minus />, column.width <= MIN_WIDTH, () =>
                    resize(column.key, column.width - STEP),
                  )}
                  {button(column.key, "wider", column.name, <Plus />, false, () => resize(column.key, column.width + STEP))}
                </span>
                <span className="flex">
                  {column.kept && button(column.key, "leaveOut", column.name, <EyeOff />, false, () => keep(column.key, false), "show")}
                </span>
              </li>
            ))}
          </ul>
          {left.length > 0 && (
            <section aria-label={t("ui.columns.left")} className="mt-1 border-t pt-1">
              <h3 className="px-2 py-1 text-xs text-muted">{t("ui.columns.left")}</h3>
              <ul>
                {left.map((column) => (
                  <li key={column.key} className="flex items-center gap-1">
                    <span className="min-w-0 flex-1 px-2 text-sm break-words">{column.name}</span>
                    {button(column.key, "show", column.name, <Eye />, false, () => keep(column.key, true), "leaveOut")}
                  </li>
                ))}
              </ul>
            </section>
          )}
          <Button look="ghost" aria-disabled={!changed} className="mt-1 w-full aria-disabled:opacity-40" onClick={() => changed && reset()}>
            {t("ui.columns.reset")}
          </Button>
        </Popover.Popup>
      </Popover.Positioner>
    </Popover.Portal>
  );
}
