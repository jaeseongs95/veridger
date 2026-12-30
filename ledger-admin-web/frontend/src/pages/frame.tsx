// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { Entry } from "./entry";

/** When a page of the console is shown without the menu, by the name of the page; `resolvePage` fills it. */
export const WITHOUT_MENU = new Map<string, (props: Record<string, unknown>) => boolean>();

/**
 * The menu around a page of the console. Every page of the console has this one frame, so React keeps the menu, and the
 * place it was scrolled to, from one page to the next; a frame of its own would draw the menu anew on the way in and out.
 */
export function Console({ children }: { children: ReactNode }) {
  const { Shell } = useKit();
  const { component, props } = usePage();
  return WITHOUT_MENU.get(component)?.(props) ? <Entry>{children}</Entry> : <Shell>{children}</Shell>;
}
