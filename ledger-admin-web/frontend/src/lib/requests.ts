// SPDX-License-Identifier: AGPL-3.0-or-later
import { http, router } from "@inertiajs/react";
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

/** Sends the forms of the pages as a browser would, with the token against forged requests. */
export function connectRequests(first: BaseProps): void {
  let csrf = first.app.csrf;
  router.on("navigate", (event) => {
    csrf = (event.detail.page.props as unknown as BaseProps).app.csrf;
  });
  http.onRequest((request) => {
    if (request.method.toLowerCase() === "get") return request;
    const headers: Record<string, unknown> = { ...request.headers };
    if (csrf) headers["X-CSRF-TOKEN"] = csrf;
    // a refused form shows its page again under the address of the page, not of the form
    headers["X-Veridger-Page"] = location.pathname + location.search;
    if (request.data instanceof FormData) return { ...request, headers };
    const data = (typeof request.data === "string" ? JSON.parse(request.data) : (request.data ?? {})) as Record<string, unknown>;
    headers["Content-Type"] = "application/x-www-form-urlencoded";
    return { ...request, headers, data: formEncoded(data) };
  });
}
