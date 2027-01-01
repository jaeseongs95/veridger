// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ComponentType, ReactNode } from "react";
import { tellTrouble } from "@/lib/trouble";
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

/** The pages whose code this document has, by device and name. */
const loaded = new Set<string>();

export const isLoaded = (name: string, device: Device): boolean => loaded.has(`${device}/${name}`);
export const forgetLoaded = (): void => {
  loaded.clear();
  reloaded = false;
};

/** The names of all pages of a device. */
export const pageNames = (device: Device, pages: Pages = PAGES): string[] => [
  ...new Set(Object.keys(pages).flatMap((path) => [new RegExp(`^\\./(?:${device}|shared)/(.+)\\.tsx$`).exec(path)?.[1] ?? []].flat())),
];

/** Where the address is noted for which the document was loaded anew, so that a page that never loads does not do it without end. */
const RELOADED = "veridger.reloaded";

/** This document already asked for itself anew. */
let reloaded = false;

/** The address that is noted, or null: also where the browser blocks its storage, which `note` then tells. */
function noted(): string | null {
  try {
    return sessionStorage.getItem(RELOADED);
  } catch (failure) {
    console.error("the note of the reload could not be read", failure);
    return null;
  }
}

/** Notes the address, or takes the note away with null. Whether the browser let it. */
function note(url: string | null): boolean {
  try {
    if (url === null) sessionStorage.removeItem(RELOADED);
    else sessionStorage.setItem(RELOADED, url);
    return true;
  } catch (failure) {
    console.error("the note of the reload could not be kept", failure);
    return false;
  }
}

/**
 * Loads the code of a page that is to be shown. After a new build the old files are gone: the whole document is then loaded anew at
 * the address of the page, once. Without that, or without a connection, the failure is the caller's. Where nothing can be noted, a
 * document loads itself anew at most once, and never for its first page, which the new document would fail on again.
 */
export async function resolveOrReload(
  name: string,
  device: Device,
  url: string,
  { pages = PAGES, go = (to: string) => location.assign(to) }: { pages?: Pages; go?: (to: string) => void } = {},
): Promise<Page> {
  try {
    const page = await resolvePage(name, device, pages);
    if (noted() === url) note(null);
    return page;
  } catch (failure) {
    if (!navigator.onLine || reloaded || noted() === url || (!note(url) && loaded.size === 0)) {
      tellTrouble({ key: "navigation.loadFailed", write: false });
      throw failure;
    }
    console.error("the code of the page could not be loaded", failure);
    reloaded = true;
    go(url);
    // nothing is drawn while the browser leaves the document
    return new Promise<never>(() => {});
  }
}

/**
 * The page that a handler of the server names. A page that a device lays out in its own way has a file in the folder of the
 * device; the others are in `shared` and take their look from the kit of the device. The browser loads only the one it shows.
 */
export async function resolvePage(name: string, device: Device, pages: Pages = PAGES): Promise<Page> {
  const load = pages[`./${device}/${name}.tsx`] ?? pages[`./shared/${name}.tsx`];
  if (!load) throw new Error(`there is no page "${name}" for the device "${device}"`);
  const page = (await load()).default;
  loaded.add(`${device}/${name}`);
  page.layout ??= Console;
  if (page.withoutMenu) WITHOUT_MENU.set(name, page.withoutMenu);
  return page;
}
