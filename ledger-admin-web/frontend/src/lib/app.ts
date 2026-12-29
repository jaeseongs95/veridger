// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import type { AppInfo, BaseProps } from "./types";

/** The properties of the page on the screen. */
export function useProps<T extends object = object>(): BaseProps & T {
  return usePage().props as unknown as BaseProps & T;
}

/** What the server tells every page. */
export const useApp = (): AppInfo => useProps().app;
