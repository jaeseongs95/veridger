// SPDX-License-Identifier: AGPL-3.0-or-later
import "./styles.css";
import { CSPProvider } from "@base-ui/react/csp-provider";
import { createInertiaApp } from "@inertiajs/react";
import { createRoot } from "react-dom/client";
import { type Kit, KitContext } from "./devices/kit";
import { deviceOf } from "./lib/device";
import { loadMessages, t } from "./lib/i18n";
import { connectRequests } from "./lib/requests";
import type { BaseProps, Device } from "./lib/types";
import { resolvePage } from "./pages/resolve";

const KITS: Record<Device, () => Promise<{ kit: Kit }>> = {
  phone: () => import("./devices/phone/kit"),
  tablet: () => import("./devices/tablet/kit"),
  desktop: () => import("./devices/desktop/kit"),
};

const data = document.querySelector('script[data-page="app"]')?.textContent ?? "{}";
const first = (JSON.parse(data) as { props: BaseProps }).props;
const device = deviceOf(first.app);
document.documentElement.dataset.device = device;
const [{ kit }] = await Promise.all([KITS[device](), loadMessages(first.app.locale)]);
connectRequests(first);

await createInertiaApp({
  resolve: (name) => resolvePage(name, device),
  title: (title) => (title ? `${title} · Veridger` : t("app.name")),
  // the content security policy allows no style element, so the bar has its style in styles.css
  progress: { delay: 200, includeCSS: false, showSpinner: false },
  setup({ el, App, props }) {
    if (!el) return;
    createRoot(el).render(
      <KitContext value={kit}>
        <CSPProvider disableStyleElements>
          <App {...props} />
        </CSPProvider>
      </KitContext>,
    );
  },
});
