// SPDX-License-Identifier: AGPL-3.0-or-later
import { http, HttpResponseError, type HttpResponse, router } from "@inertiajs/core";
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

let shown = 0;

/** Whether the page before this one belongs to the console. */
export const cameFromHere = (): boolean => shown > 1 || document.referrer.startsWith(`${location.origin}/`);

/** Sends the forms of the pages as a browser would, with the token against forged requests; what it returns ends that. */
export function connectRequests(first: { component: string; props: BaseProps }): () => void {
  let app = first.props.app;
  let open = first.component;
  let writing = false;
  let asked = "";
  shown = 0;
  tellTrouble(null);
  const keepPage = (answer: HttpResponse) => {
    if (writing && answer.status >= 500) throw new KeepsPage("navigation.writeFailed");
    if (!answer.headers["x-inertia"]) return;
    const page = JSON.parse(answer.data) as { component: string; props: BaseProps };
    if (page.component === "login" && app.signedIn && open !== "login" && !ENDS_SESSION.test(asked)) throw new KeepsPage("navigation.sessionExpired");
    // the same address shown again is no navigation, but its answer can hold a new token
    if (page.props.app) app = page.props.app;
  };
  const failed = (key?: string) => {
    tellTrouble({ key: key ?? (writing ? "navigation.writeFailed" : "navigation.loadFailed"), write: writing });
    return false;
  };
  const stops = [
    router.on("navigate", ({ detail: { page } }) => {
      open = page.component;
      app = (page.props as unknown as BaseProps).app;
      shown += 1;
    }),
    router.on("before", ({ detail: { visit } }) => {
      if (writing && visit.method === "get") {
        tellTrouble({ key: "navigation.writePending", write: false });
        return false;
      }
      tellTrouble(null);
      return undefined;
    }),
    router.on("start", ({ detail: { visit } }) => {
      if (visit.method !== "get") writing = true;
    }),
    router.on("finish", ({ detail: { visit } }) => {
      if (visit.method !== "get") writing = false;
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
      asked = new URL(request.url, location.href).pathname;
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
