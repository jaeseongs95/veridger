// SPDX-License-Identifier: AGPL-3.0-or-later
// The pages that were shown before, so that one of them is on the screen at once when it is opened again. What is kept is always
// taken as old. Others change the ledger too, so nothing that is known here could tell that a kept page is still right.
import { router } from "@inertiajs/react";
import { clearDisk, closeDisk, generation, readDisk, removeFromDisk, writeDisk } from "./page-disk";
import type { AppInfo, BaseProps } from "./types";

type Props = Record<string, unknown>;

export interface ShownPage {
  component: string;
  url: string;
  props: Props;
}

export interface Kept extends ShownPage {
  /** The names of the sessions that stand in this page; the rest of `app` is that of the page on the screen. */
  sessions: AppInfo["sessions"];
  at: number;
}

/** What was known when a page was asked for. A clearing after that means that its answer is not kept. */
export interface Ticket {
  epoch: number;
  generation: Promise<number | null>;
}

/** The longest life of a sign-in session (spring.session.timeout). */
export const MAX_AGE_MS = 12 * 60 * 60 * 1000;

type Stored = Kept & { buster: string };

const pages = new Map<string, Kept>();
/** The addresses dropped by an error, so that a reading of the disk that is still under way does not bring them back. */
const dropped = new Set<string>();
/** The build, the language and the device that the kept pages were made for: another one discards them. */
let buster = "";
let others: BroadcastChannel | null = null;
let epoch = 0;

/** The address without its origin and its part (`#`), as the server names a page. */
export function addressOf(url: string): string {
  const { pathname, search } = new URL(url, location.href);
  return pathname + search;
}

const fresh = (kept: Kept) => Date.now() - kept.at < MAX_AGE_MS;

export function keptPage(url: string): Kept | undefined {
  const kept = pages.get(addressOf(url));
  return kept && fresh(kept) ? kept : undefined;
}

export const askedNow = (): Ticket => ({ epoch, generation: generation() });

export function dropPage(url: string): void {
  const address = addressOf(url);
  pages.delete(address);
  dropped.add(address);
  void removeFromDisk(address);
}

/** Keeps the answer for a page that was asked for, without what is made anew for every answer (`app`, and with it the token). */
export function keepPage(page: ShownPage, ticket: Ticket): void {
  if (ticket.epoch !== epoch) return;
  const { app, ...props } = page.props as unknown as BaseProps & Props;
  // an error takes the page of its address away, and so does an answer that the server does not want kept
  if (page.component === "error" || page.component === "login" || app.keep !== true) return dropPage(page.url);
  const url = addressOf(page.url);
  const kept: Kept = { component: page.component, url, props, sessions: app.sessions, at: Date.now() };
  pages.set(url, kept);
  dropped.delete(url);
  void writeDisk(url, { ...kept, buster }, ticket.generation);
}

function forgetHere(): void {
  epoch += 1;
  pages.clear();
  router.flushAll();
}

/** Forgets every kept and fetched page, here, on the disk and in the other tabs: at a write, and when nobody is signed in. */
export function forgetPages(): void {
  forgetHere();
  others?.postMessage("forget");
  void clearDisk();
}

async function restore(): Promise<void> {
  const started = epoch;
  const found = await readDisk<Stored>((one) => one.buster === buster && fresh(one));
  if (epoch !== started) return;
  for (const [url, one] of found) if (!pages.has(url) && !dropped.has(url)) pages.set(url, one);
}

/** Starts to keep pages for the document that shows `first`; what it returns ends that. */
export function openPages(first: { version?: string | null; props: BaseProps }): () => void {
  const { app } = first.props;
  buster = [first.version, app.locale, app.device].join(" ");
  pages.clear();
  dropped.clear();
  epoch += 1;
  // a new document has fetched nothing yet
  router.flushAll();
  others = typeof BroadcastChannel === "undefined" ? null : new BroadcastChannel("veridger-pages");
  others?.addEventListener("message", forgetHere);
  if (app.console && app.signedIn) void restore();
  else forgetPages();
  return () => {
    others?.close();
    others = null;
    closeDisk();
  };
}
