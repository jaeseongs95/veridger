// SPDX-License-Identifier: AGPL-3.0-or-later
import { Menu as Base } from "@base-ui/react/menu";
import { Link } from "@inertiajs/react";
import { Check, Ellipsis } from "lucide-react";
import type { ReactElement, ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Button, ButtonLink } from "./button";
import { cx } from "./cx";

/** One thing that can be done: a place to go or something to run. */
export interface Action {
  label: string;
  icon?: ReactNode;
  href?: string;
  /** Leaves the pages of the console, such as a download. */
  plain?: boolean;
  onSelect?: () => void;
  danger?: boolean;
  disabled?: boolean;
  /** The present choice of a menu of choices. */
  checked?: boolean;
}

/** The actions that do not fit on the page or are seldom needed. */
export function Menu({ actions, trigger, label = t("ui.more"), header }: { actions: (Action | false | null | undefined)[]; trigger?: ReactElement; label?: string; header?: ReactNode }) {
  const { touch } = useKit();
  const shown = actions.filter((action): action is Action => !!action);
  if (shown.length === 0) return null;
  // a menu of one thing hides it behind a click: it stands as its own button, unless it destroys something
  const [only] = shown;
  if (shown.length === 1 && only && !trigger && !header && !only.danger && only.checked === undefined) {
    const look = "max-w-56";
    return only.href ? (
      <ButtonLink look="ghost" href={only.href} plain={only.plain} icon={only.icon} className={look}>
        <span className="truncate">{only.label}</span>
      </ButtonLink>
    ) : (
      <Button look="ghost" icon={only.icon} disabled={only.disabled} onClick={only.onSelect} className={look}>
        <span className="truncate">{only.label}</span>
      </Button>
    );
  }
  const item = (action: Action) =>
    cx(
      "flex w-full items-center gap-2.5 rounded-sm px-2.5 outline-none select-none data-highlighted:bg-hover data-disabled:opacity-50 [&_svg]:size-4 [&_svg]:shrink-0",
      touch ? "min-h-11 text-base" : "min-h-8 text-sm",
      action.danger && "text-bad",
    );
  const inside = (action: Action) => (
    <>
      {action.icon}
      <span className="min-w-0 flex-1 break-words">{action.label}</span>
      {action.checked && <Check className="text-accent" />}
    </>
  );
  return (
    <Base.Root>
      <Base.Trigger render={trigger ?? <Button look="ghost" label={label} icon={<Ellipsis />} />} />
      <Base.Portal>
        <Base.Positioner sideOffset={6} align="end" collisionPadding={12} className="z-50">
          <Base.Popup className="max-h-[var(--available-height)] max-w-[min(24rem,var(--available-width))] min-w-48 overflow-y-auto rounded-md bg-surface p-1 shadow-pop outline-none">
            {header}
            {shown.map((action) =>
              action.href ? (
                <Base.LinkItem key={action.label} closeOnClick render={action.plain ? <a href={action.href} /> : <Link href={action.href} />} className={item(action)}>
                  {inside(action)}
                </Base.LinkItem>
              ) : (
                <Base.Item key={action.label} disabled={action.disabled} onClick={action.onSelect} className={item(action)}>
                  {inside(action)}
                </Base.Item>
              ),
            )}
          </Base.Popup>
        </Base.Positioner>
      </Base.Portal>
    </Base.Root>
  );
}
