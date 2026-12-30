// SPDX-License-Identifier: AGPL-3.0-or-later
import { Combobox } from "@base-ui/react/combobox";
import { Check, X } from "lucide-react";
import { type ReactElement, useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { holdComposingEnter } from "@/lib/ime";
import { Button } from "./button";
import { cx } from "./cx";
import { type Action, Menu } from "./menu";

/** A choice of this many is found faster by its name than by reading the list. */
const MANY = 10;

interface Props {
  label: string;
  trigger: ReactElement;
  choices: Action[];
}

/** One of several choices: a menu, and with many of them a list that is narrowed by typing. */
export const Choices = ({ label, trigger, choices }: Props) => (choices.length > MANY ? <Search label={label} trigger={trigger} choices={choices} /> : <Menu label={label} trigger={trigger} actions={choices} />);

function Search({ label, trigger, choices }: Props) {
  const { touch, sheet } = useKit();
  const [open, setOpen] = useState(false);
  const chosen = choices.find((choice) => choice.checked) ?? null;
  return (
    <Combobox.Root items={choices} itemToStringLabel={(choice: Action) => choice.label} value={chosen} open={open} onOpenChange={setOpen} onValueChange={(choice) => choice?.onSelect?.()}>
      <Combobox.Trigger aria-label={chosen ? `${label}: ${chosen.label}` : label} render={trigger} />
      <Combobox.Portal>
        <Combobox.Positioner positionMethod="fixed" sideOffset={6} align="start" collisionPadding={12} className="z-50">
          <Combobox.Popup aria-label={label} className={cx("flex max-h-[min(28rem,var(--available-height))] max-w-[var(--available-width)] flex-col rounded-md bg-surface shadow-pop outline-none", sheet ? "w-[calc(100vw-24px)]" : "w-80")}>
            {/* a phone shows what is chosen here and the way out of it, as its other popups do */}
            {sheet && (
              <div className="flex shrink-0 items-center gap-2 border-b py-1 pr-1 pl-3">
                <p className="min-w-0 flex-1 truncate font-medium">{label}</p>
                <Button look="ghost" label={t("common.close")} icon={<X />} onClick={() => setOpen(false)} />
              </div>
            )}
            <Combobox.Input
              onKeyDown={holdComposingEnter}
              aria-label={label}
              placeholder={t("ui.findByName")}
              className={cx("m-1.5 shrink-0 rounded-md border border-control bg-surface px-2.5", touch ? "h-11" : "h-8 text-sm")}
            />
            <Combobox.Empty className="px-3 pb-3 text-sm text-muted empty:hidden">{t("ui.nothingFound")}</Combobox.Empty>
            <Combobox.List className="min-h-0 overflow-y-auto overscroll-contain px-1 pb-1">
              {(choice: Action) => (
                <Combobox.Item
                  key={choice.label}
                  value={choice}
                  className={cx("flex items-center gap-2.5 rounded-sm px-2.5 item-highlight select-none", touch ? "min-h-11 py-1.5 text-base" : "min-h-8 py-1 text-sm")}
                >
                  <span className="line-clamp-2 min-w-0 flex-1 break-words" title={choice.label}>
                    {choice.label}
                  </span>
                  {choice.checked && <Check aria-hidden="true" className="size-4 shrink-0 text-accent" />}
                </Combobox.Item>
              )}
            </Combobox.List>
          </Combobox.Popup>
        </Combobox.Positioner>
      </Combobox.Portal>
    </Combobox.Root>
  );
}
