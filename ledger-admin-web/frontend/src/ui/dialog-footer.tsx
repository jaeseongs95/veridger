// SPDX-License-Identifier: AGPL-3.0-or-later
// The actions of a dialog stand under its content, outside of what scrolls: stuck over it, they covered the controls below them.
import { type ComponentProps, createContext, useContext } from "react";
import { createPortal } from "react-dom";
import { cx } from "./cx";

/** Where a row of actions goes: the foot of the dialog around it (`null` until that is there), or `false` for where it is written. */
export const FooterPlace = createContext<HTMLElement | null | false>(false);

/** The row of actions of a dialog, the way forward at the right; outside of a dialog it stays where it is written. */
export function DialogFooter({ className, ...rest }: ComponentProps<"div">) {
  const place = useContext(FooterPlace);
  const row = <div {...rest} className={cx("flex flex-wrap items-center justify-end gap-2", className)} />;
  if (place === false) return row;
  return place && createPortal(row, place);
}
