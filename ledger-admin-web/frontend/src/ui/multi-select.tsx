// SPDX-License-Identifier: AGPL-3.0-or-later
// A choice of several values: a button that opens a list with a mark at each chosen one.
import { Menu } from "@base-ui/react/menu";
import { Check } from "lucide-react";
import type { ReactElement } from "react";
import { useKit } from "@/devices/kit";
import { cx } from "./cx";
import type { Option } from "./field";

/**
 * The values after `option` was pressed, in the order of the options. A value that is not among the options stays, so that what
 * narrows the list is not lost. An option that stands alone replaces the others, and another one replaces it. The option without
 * a value ("any") clears the choice.
 */
function pressed(options: Option[], value: string[], option: Option): string[] {
  if (option.value === "") return [];
  if (value.includes(option.value)) return value.filter((one) => one !== option.value);
  if (option.alone) return [option.value];
  const alone = new Set(options.filter((one) => one.alone).map((one) => one.value));
  const next = [...value.filter((one) => !alone.has(one)), option.value];
  const order = options.map((one) => one.value);
  return next.sort((a, b) => order.indexOf(a) - order.indexOf(b));
}

export function MultiSelect({ label, options, value, onChange, onOpenChange, trigger }: { label: string; options: Option[]; value: string[]; onChange: (value: string[]) => void; onOpenChange?: (open: boolean) => void; trigger: ReactElement }) {
  const { touch } = useKit();
  const item = cx("flex items-center gap-2.5 rounded-sm px-2.5 item-highlight select-none", touch ? "min-h-11 py-1.5 text-base" : "min-h-8 py-1 text-sm");
  const mark = (checked: boolean) => (
    <span aria-hidden="true" className={cx("grid size-4 shrink-0 place-content-center rounded-sm border", checked ? "border-accent bg-accent text-surface" : "border-control")}>
      {checked && <Check className="size-3" />}
    </span>
  );
  return (
    <Menu.Root onOpenChange={onOpenChange}>
      <Menu.Trigger render={trigger} />
      <Menu.Portal>
        <Menu.Positioner positionMethod="fixed" sideOffset={6} align="start" collisionPadding={12} className="z-50">
          <Menu.Popup aria-label={label} className="max-h-[var(--available-height)] max-w-[min(24rem,var(--available-width))] min-w-48 overflow-y-auto overscroll-contain rounded-md bg-surface p-1 shadow-pop outline-none">
            {options.map((option) =>
              option.value === "" ? (
                <Menu.Item key="" onClick={() => onChange([])} className={item}>
                  {mark(value.length === 0)}
                  {option.label}
                </Menu.Item>
              ) : (
                <Menu.CheckboxItem key={option.value} checked={value.includes(option.value)} onCheckedChange={() => onChange(pressed(options, value, option))} closeOnClick={false} className={item}>
                  {mark(value.includes(option.value))}
                  <span className="min-w-0 flex-1 break-words">{option.label}</span>
                </Menu.CheckboxItem>
              ),
            )}
          </Menu.Popup>
        </Menu.Positioner>
      </Menu.Portal>
    </Menu.Root>
  );
}
