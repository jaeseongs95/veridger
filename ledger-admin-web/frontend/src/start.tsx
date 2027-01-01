// SPDX-License-Identifier: AGPL-3.0-or-later
import { CSPProvider } from "@base-ui/react/csp-provider";
import type { VisitOptions } from "@inertiajs/core";
import { createInertiaApp } from "@inertiajs/react";
import { createRoot } from "react-dom/client";
import { type Kit, KitContext } from "./devices/kit";
import { deviceOf } from "./lib/device";
import { loadMessages, t } from "./lib/i18n";
import { keptVisit, watchPages } from "./lib/page-visits";
import { connectRequests } from "./lib/requests";
import { rememberRows } from "./lib/rows";
import { followSystemTheme } from "./lib/theme";
import type { BaseProps, Device } from "./lib/types";
import { resolveOrReload } from "./pages/resolve";
import { forgetRefusal } from "./ui/refusal";
import { RequestTrouble } from "./ui/trouble";

const KITS: Record<Device, () => Promise<{ kit: Kit }>> = {
  phone: () => import("./devices/phone/kit"),
  tablet: () => import("./devices/tablet/kit"),
  desktop: () => import("./devices/desktop/kit"),
};

/** The page that the server put into the document. */
export function firstPage(): { component: string; url: string; version?: string; props: BaseProps } {
  const data = document.querySelector('script[data-page="app"]')?.textContent ?? "{}";
  return JSON.parse(data) as ReturnType<typeof firstPage>;
}

/** Draws the page that the document holds; what it returns takes the page down again. */
export async function start(): Promise<() => void> {
  const first = firstPage();
  const device = deviceOf(first.props.app);
  document.documentElement.dataset.device = device;
  const [{ kit }] = await Promise.all([KITS[device](), loadMessages(first.props.app.locale)]);
  const disconnect = connectRequests(first);
  const unwatch = watchPages(first);
  forgetRefusal();
  // a choice from before the cookie is told before the next list is asked for
  rememberRows(null);
  const unfollow = followSystemTheme();
  let unmount = () => {};

  await createInertiaApp({
    defaults: {
      // the kept page of an address is shown while the server is asked for it
      visitOptions: (href, options) => keptVisit(href, options) as VisitOptions,
      // from the pointer over a link to its use; what was fetched ahead is shown without asking again, so it is not kept longer
      prefetch: { cacheFor: 5_000, hoverDelay: 75 },
    },
    resolve: (name, page) => resolveOrReload(name, document.documentElement.dataset.device as Device, page?.url ?? location.href),
    title: (title) => (title ? `${title} · Veridger` : t("app.name")),
    // the content security policy allows no style element, so the bar has its style in styles.css
    progress: { delay: 200, includeCSS: false, showSpinner: false },
    setup({ el, App, props }) {
      if (!el) return;
      const root = createRoot(el);
      unmount = () => root.unmount();
      root.render(
        <KitContext value={kit}>
          <CSPProvider disableStyleElements>
            <App {...props} />
            <RequestTrouble />
          </CSPProvider>
        </KitContext>,
      );
    },
  });
  return () => {
    unmount();
    disconnect();
    unwatch();
    unfollow();
  };
}
