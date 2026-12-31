// SPDX-License-Identifier: AGPL-3.0-or-later
import { CSPProvider } from "@base-ui/react/csp-provider";
import { createInertiaApp } from "@inertiajs/react";
import { createRoot } from "react-dom/client";
import { type Kit, KitContext } from "./devices/kit";
import { deviceOf } from "./lib/device";
import { loadMessages, t } from "./lib/i18n";
import { connectRequests } from "./lib/requests";
import { followSystemTheme } from "./lib/theme";
import type { BaseProps, Device } from "./lib/types";
import { resolvePage } from "./pages/resolve";
import { forgetRefusal } from "./ui/refusal";
import { RequestTrouble } from "./ui/trouble";

const KITS: Record<Device, () => Promise<{ kit: Kit }>> = {
  phone: () => import("./devices/phone/kit"),
  tablet: () => import("./devices/tablet/kit"),
  desktop: () => import("./devices/desktop/kit"),
};

/** The kind of device of the last start: the router keeps the resolver of the first one, so the resolver reads it here. */
let drawnFor: Device;

/** Draws the page that the document holds; what it returns takes the page down again. */
export async function start(): Promise<() => void> {
  const data = document.querySelector('script[data-page="app"]')?.textContent ?? "{}";
  const first = JSON.parse(data) as { component: string; props: BaseProps };
  const device = deviceOf(first.props.app);
  document.documentElement.dataset.device = device;
  drawnFor = device;
  const [{ kit }] = await Promise.all([KITS[device](), loadMessages(first.props.app.locale)]);
  const disconnect = connectRequests(first);
  forgetRefusal();
  const unfollow = followSystemTheme();
  let unmount = () => {};

  await createInertiaApp({
    resolve: (name) => resolvePage(name, drawnFor),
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
    unfollow();
  };
}
