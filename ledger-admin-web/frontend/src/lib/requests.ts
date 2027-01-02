// SPDX-License-Identifier: AGPL-3.0-or-later
import { http, HttpResponseError, type HttpResponse, type RequestPayload, router, type VisitOptions } from "@inertiajs/core";
import { mayFetchAhead } from "./connection";
import { forgetFound } from "./found";
import { isOld, standing } from "./page-state";
import { isAhead, sessionEnded, UNSENT } from "./page-visits";
import { tellTrouble } from "./trouble";
import type { BaseProps } from "./types";

/** The fields of a form as the server reads them: form encoded, a list as repeated fields, nothing as an empty text. */
export function formEncoded(data: Record<string, unknown>): string {
  const fields = new URLSearchParams();
  for (const [name, value] of Object.entries(data)) {
    for (const one of Array.isArray(value) ? value : [value]) {
      fields.append(name, one === null || one === undefined ? "" : String(one));
    }
  }
  return fields.toString();
}

/** An answer that must not take the place of the page, because what was typed there would be lost. */
class KeepsPage extends Error {
  constructor(readonly key: string) {
    super(key);
  }
}

/** Forms after which the sign-in page is the right answer. */
const ENDS_SESSION = /^\/(logout|sessions\/revoke)/;

/** The sends of buttons that are on their way, by address and fields. */
const pending = new Set<string>();

/** Why nothing can be written from the old page on the screen, by how it stands. */
function tellOld(): void {
  const now = standing();
  const key = now === "failed" ? "navigation.failed" : now === "expired" ? "navigation.sessionExpired" : "navigation.refreshing";
  tellTrouble({ key, write: false });
}

/**
 * Sends what a button of a page sends, which has no form to hold it shut: the same send a second time, while the first is still on its
 * way, is dropped. It tells whether it was sent.
 */
export function postOnce(url: string, data: Record<string, string | string[]> = {}, options: VisitOptions = {}): boolean {
  const key = JSON.stringify([url, data]);
  if (pending.has(key)) return false;
  if (isOld() && url !== "/logout") {
    tellOld();
    return false;
  }
  pending.add(key);
  router.post(url, data as RequestPayload, {
    ...options,
    onFinish: (visit) => {
      pending.delete(key);
      return options.onFinish?.(visit);
    },
  });
  return true;
}

let shown = 0;

/** Whether the page before this one belongs to the console. */
export const cameFromHere = (): boolean => shown > 1 || document.referrer.startsWith(`${location.origin}/`);

/** Sends the forms of the pages as a browser would, with the token against forged requests; what it returns ends that. */
export function connectRequests(first: { component: string; props: BaseProps }): () => void {
  let app = first.props.app;
  let open = first.component;
  // the writes on their way: one that ends says nothing about the others
  let writes = 0;
  let asked = "";
  shown = 0;
  pending.clear();
  tellTrouble(null);
  // opened at the sign-in page: what an earlier sign-in found is not kept for whoever comes next
  if (first.component === "login") forgetFound();
  const keepPage = (answer: HttpResponse) => {
    if (writes > 0 && answer.status >= 500) throw new KeepsPage("navigation.writeFailed");
    if (!answer.headers["x-inertia"]) {
      // refused before a page could be made: nobody is signed in any more
      if (answer.status !== 401 || !app.signedIn) return;
      sessionEnded();
      throw new KeepsPage("navigation.sessionExpired");
    }
    const page = JSON.parse(answer.data) as { component: string; props: BaseProps };
    // also after signing out and ending the present session, which lead here
    if (page.component === "login") forgetFound();
    if (page.component === "login" && app.signedIn && open !== "login" && !ENDS_SESSION.test(asked)) {
      sessionEnded();
      throw new KeepsPage("navigation.sessionExpired");
    }
    // the same address shown again is no navigation, but its answer can hold a new token
    if (page.props.app) app = page.props.app;
  };
  const failed = (key?: string) => {
    // an old page says by itself that it could not be checked
    if (key !== undefined || writes > 0 || !isOld()) tellTrouble({ key: key ?? (writes > 0 ? "navigation.writeFailed" : "navigation.loadFailed"), write: writes > 0 });
    return false;
  };
  const stops = [
    // the token stays that of the last answer: a page that the browser brings back holds an old one
    router.on("navigate", ({ detail: { page } }) => {
      open = page.component;
      shown += 1;
    }),
    router.on("before", ({ detail: { visit } }) => {
      // every fetch ahead passes here, whatever asks for it
      if (visit.prefetch) return writes > 0 || !mayFetchAhead() ? false : undefined;
      if (visit.method !== "get" && visit.url.pathname !== "/logout" && isOld()) {
        tellOld();
        return false;
      }
      if (writes > 0 && visit.method === "get") {
        tellTrouble({ key: "navigation.writePending", write: false });
        return false;
      }
      tellTrouble(null);
      return undefined;
    }),
    router.on("start", ({ detail: { visit } }) => {
      if (visit.method !== "get") writes += 1;
    }),
    router.on("finish", ({ detail: { visit } }) => {
      if (visit.method !== "get") writes = Math.max(0, writes - 1);
    }),
    router.on("networkError", ({ detail: { error } }) => failed(error instanceof KeepsPage ? error.key : undefined)),
    // a refusal that is a page of the console is shown as one
    router.on("httpException", ({ detail: { response } }) => (response.headers["x-inertia"] ? undefined : failed())),
    http.onResponse((answer) => {
      keepPage(answer);
      return answer;
    }),
    http.onError((error) => {
      if (error instanceof HttpResponseError) keepPage(error.response);
    }),
    http.onRequest((request) => {
      // a fetch ahead sends nothing and ends no session, so it does not stand for what was asked last
      if (!isAhead({ headers: { ...request.headers } }) && !request.headers?.[UNSENT]) asked = new URL(request.url, location.href).pathname;
      if (request.method.toLowerCase() === "get") return request;
      const headers: Record<string, unknown> = { ...request.headers };
      if (app.csrf) headers["X-CSRF-TOKEN"] = app.csrf;
      // a refused form shows its page again under the address of the page, not of the form
      headers["X-Veridger-Page"] = location.pathname + location.search;
      if (request.data instanceof FormData) return { ...request, headers };
      const data = (typeof request.data === "string" ? JSON.parse(request.data) : (request.data ?? {})) as Record<string, unknown>;
      headers["Content-Type"] = "application/x-www-form-urlencoded";
      return { ...request, headers, data: formEncoded(data) };
    }),
  ];
  return () => stops.forEach((stop) => stop());
}
