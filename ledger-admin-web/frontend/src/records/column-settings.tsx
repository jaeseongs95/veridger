// SPDX-License-Identifier: AGPL-3.0-or-later
// The columns of a list changed with buttons, for those who cannot drag.
import { Popover } from "@base-ui/react/popover";
import { ArrowDown, ArrowUp, Minus, Plus, Settings2 } from "lucide-react";
import { useLayoutEffect, useRef } from "react";
import { MAX_WIDTH, MIN_WIDTH } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";

const STEP = 16;

/** Stands in the last head; `ref` tells where the popup opens. */
export function ColumnSettingsButton({ tall, className, ref }: { tall?: boolean; className?: string; ref: (button: HTMLButtonElement | null) => void }) {
  return (
    <Popover.Trigger
      ref={ref}
      data-nodrag
      aria-label={t("ui.columns.settings")}
      title={t("ui.columns.settings")}
      className={cx("inline-flex shrink-0 items-center justify-center rounded-md text-muted hover:bg-hover hover:text-ink", tall ? "-my-1 size-11" : "size-6", className)}
    >
      <Settings2 aria-hidden="true" className="size-4" />
    </Popover.Trigger>
  );
}

interface Props {
  anchor: HTMLElement | null;
  columns: { key: string; name: string; width: number }[];
  changed: boolean;
  move: (key: string, toIndex: number) => void;
  resize: (key: string, width: number) => void;
  reset: () => void;
}

/** Stands beside the table, so that it stays open while its button goes to another head. */
export function ColumnSettings({ anchor, columns, changed, move, resize, reset }: Props) {
  const popup = useRef<HTMLDivElement>(null);
  const pressed = useRef<string | null>(null);
  // a row that moved on the page has lost the focus
  useLayoutEffect(() => {
    if (!pressed.current) return;
    popup.current?.querySelector<HTMLElement>(`[data-press="${pressed.current}"]`)?.focus();
    pressed.current = null;
  });
  // a button at its end stays focusable, so it is not `disabled`
  const button = (key: string, action: string, name: string, icon: React.ReactNode, off: boolean, run: () => void) => (
    <Button
      look="ghost"
      label={t(`ui.columns.${action}`, name)}
      icon={icon}
      data-press={`${key}:${action}`}
      aria-disabled={off}
      className="aria-disabled:opacity-40"
      onClick={() => {
        if (off) return;
        pressed.current = `${key}:${action}`;
        run();
      }}
    />
  );
  return (
    <Popover.Portal>
      <Popover.Positioner anchor={anchor} sideOffset={6} align="end" collisionPadding={12} className="z-40">
        <Popover.Popup ref={popup} aria-label={t("ui.columns.settings")} finalFocus={() => anchor} className="max-h-[var(--available-height)] w-80 max-w-[var(--available-width)] overflow-y-auto rounded-lg bg-surface p-2 text-left font-normal text-ink shadow-pop outline-none">
          <ul>
            {columns.map((column, index) => (
              <li key={column.key} className="flex items-center gap-1">
                <span className="min-w-0 flex-1 truncate px-2 text-sm">{column.name}</span>
                {button(column.key, "forward", column.name, <ArrowUp />, index === 0, () => move(column.key, index - 1))}
                {button(column.key, "backward", column.name, <ArrowDown />, index === columns.length - 1, () => move(column.key, index + 1))}
                {button(column.key, "narrower", column.name, <Minus />, column.width <= MIN_WIDTH, () => resize(column.key, column.width - STEP))}
                {button(column.key, "wider", column.name, <Plus />, column.width >= MAX_WIDTH, () => resize(column.key, column.width + STEP))}
              </li>
            ))}
          </ul>
          <Button look="ghost" aria-disabled={!changed} className="mt-1 w-full aria-disabled:opacity-40" onClick={() => changed && reset()}>
            {t("ui.columns.reset")}
          </Button>
        </Popover.Popup>
      </Popover.Positioner>
    </Popover.Portal>
  );
}
