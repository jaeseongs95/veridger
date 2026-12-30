// SPDX-License-Identifier: AGPL-3.0-or-later
import type { AppInfo, Device } from "./types";

/**
 * The kind of device the pages are made for. The server tells it by the headers of the request; an iPad names itself a Mac there,
 * and only its touch points tell it apart. What the person chose always counts.
 */
export function deviceOf(app: Pick<AppInfo, "device" | "deviceChosen">, browser: Pick<Navigator, "userAgent" | "maxTouchPoints"> = navigator): Device {
  const ipad = browser.maxTouchPoints > 1 && browser.userAgent.includes("Macintosh");
  return !app.deviceChosen && app.device === "desktop" && ipad ? "tablet" : app.device;
}
