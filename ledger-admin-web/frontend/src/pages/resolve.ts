// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ComponentType, ReactNode } from "react";
import type { Device } from "@/lib/types";
import { Console, WITHOUT_MENU } from "./frame";

/**
 * A page may bring its own frame (`layout`), as the sign-in does; the others get the menu of the console. A page of the
 * console that some of its props show without the menu says so with `withoutMenu`, and keeps the frame of the console.
 */
export type Page = ComponentType & { layout?: ComponentType<{ children: ReactNode }>; withoutMenu?: (props: Record<string, unknown>) => boolean };
type PageModule = { default: Page };
type Pages = Record<string, () => Promise<PageModule>>;

const PAGES: Pages = import.meta.glob<PageModule>("./{phone,tablet,desktop,shared}/*.tsx");

/**
 * The page that a handler of the server names. A page that a device lays out in its own way has a file in the folder of the
 * device; the others are in `shared` and take their look from the kit of the device. The browser loads only the one it shows.
 */
export async function resolvePage(name: string, device: Device, pages: Pages = PAGES): Promise<Page> {
  const load = pages[`./${device}/${name}.tsx`] ?? pages[`./shared/${name}.tsx`];
  if (!load) throw new Error(`there is no page "${name}" for the device "${device}"`);
  const page = (await load()).default;
  page.layout ??= Console;
  if (page.withoutMenu) WITHOUT_MENU.set(name, page.withoutMenu);
  return page;
}
