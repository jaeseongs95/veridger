// SPDX-License-Identifier: AGPL-3.0-or-later
// Fetches pages before they are asked for: a link under the pointer or the finger, and on a desktop the pages of the menu.
import { router } from "@inertiajs/react";
import { navGroups, navHref, type PageProjects, projectOf, rememberedProject } from "@/devices/nav";
import { pageNames, resolvePage } from "@/pages/resolve";
import { isAhead } from "./page-visits";
import type { BaseProps, Device } from "./types";

/** The pause between two fetches ahead: short enough to have the menu within a few seconds, long enough to leave the server idle. */
export const AHEAD_GAP_MS = 300;

interface Connection {
  type?: string;
  saveData?: boolean;
}

const connection = (): Connection | undefined => (navigator as Navigator & { connection?: Connection }).connection;

export const savesData = (): boolean => connection()?.saveData === true;

/** A touch is fetched ahead only where data costs nothing; a browser that does not say is taken to pay for it. */
export const onOwnNetwork = (): boolean => !savesData() && ["wifi", "ethernet"].includes(connection()?.type ?? "");

/**
 * An address that starts something or costs something outside the ledger when it is asked for: a sign-in, a download, the end of
 * the session, the completion of a consent, or the updates, whose page asks the release server.
 */
export const startsSomething = (address: string): boolean => /^\/(reauth|api|logout|updates|oauth2?\/(authoriz|complete))/.test(address) || address.includes("/download");

/**
 * After the first page: the code of the other pages one after the other, then the pages of the menu one after the other. What the
 * person asks for goes first, and after a write nothing is fetched again. What it returns ends it.
 */
export function fetchAhead(first: BaseProps, device: Device, names: string[] = pageNames(device)): () => void {
  const { app } = first;
  if (device !== "desktop" || !app.console || !app.signedIn || savesData()) return () => {};
  const code = [...names];
  let menu: string[] | null = null;
  let last = "";
  /** The navigation or write of the person that is on its way. */
  let busy = "";
  let stopped = false;
  let timer = 0;
  const later = () => {
    if (!stopped) timer = window.setTimeout(step, AHEAD_GAP_MS);
  };
  function step(): void {
    if (busy || (last && router.getPrefetching(last))) return later();
    const name = code.shift();
    if (name !== undefined) {
      void resolvePage(name, device)
        .catch((failure) => console.error("the code of a page could not be fetched ahead", failure))
        .finally(later);
      return;
    }
    menu ??= navGroups(app)
      .flatMap((group) => group.items)
      .map((item) => navHref(item, rememberedProject(projectOf(first as PageProjects))))
      .filter((address) => !startsSomething(address));
    const next = menu.shift();
    if (next === undefined) return;
    last = next;
    router.prefetch(next);
    later();
  }
  const stops = [
    router.on("start", ({ detail: { visit } }) => {
      if (isAhead(visit) || visit.async || visit.cancelled) return;
      busy = visit.id;
      if (visit.method === "get") return;
      // what would be fetched now is kept over what the write changed
      stopped = true;
      window.clearTimeout(timer);
    }),
    router.on("finish", ({ detail: { visit } }) => {
      if (visit.id === busy) busy = "";
    }),
    router.on("success", ({ detail: { visitId } }) => {
      if (visitId === busy) busy = "";
    }),
  ];
  later();
  return () => {
    stopped = true;
    window.clearTimeout(timer);
    stops.forEach((stop) => stop());
  };
}
