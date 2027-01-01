// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { Fragment, type ReactNode, useLayoutEffect } from "react";
import { useKit } from "@/devices/kit";
import { takeFocusBack, usePageState } from "@/lib/page-state";
import { NotChecked, SessionExpired } from "@/ui/standing";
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
  const { standing, drawn } = usePageState();
  useLayoutEffect(takeFocusBack, [standing, drawn]);
  // what was kept leaves the screen with its menu
  if (standing === "expired") {
    return (
      <Entry>
        <SessionExpired />
      </Entry>
    );
  }
  // what writes is locked where it stands (`ui/lock`), so that what only reads stays usable while the page is old
  const page = <Fragment key={drawn}>{children}</Fragment>;
  // the frame of the pages without a menu says by itself that a page was not checked
  return WITHOUT_MENU.get(component)?.(props) ? (
    <Entry>{page}</Entry>
  ) : (
    <Shell>
      <NotChecked />
      {page}
    </Shell>
  );
}
