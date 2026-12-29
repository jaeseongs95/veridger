// SPDX-License-Identifier: AGPL-3.0-or-later
import { useSyncExternalStore } from "react";

export type Theme = "system" | "light" | "dark";
const KEY = "veridger.theme";
const listeners = new Set<() => void>();

function stored(): Theme {
  try {
    const value = localStorage.getItem(KEY);
    return value === "light" || value === "dark" ? value : "system";
  } catch (failure) {
    console.error("the chosen theme could not be read", failure); // the storage is blocked
    return "system";
  }
}

export function setTheme(theme: Theme): void {
  try {
    if (theme === "system") localStorage.removeItem(KEY);
    else localStorage.setItem(KEY, theme);
  } catch (failure) {
    console.error("the chosen theme could not be kept", failure); // the choice then lasts as long as the page
  }
  const dark = theme === "dark" || (theme === "system" && matchMedia("(prefers-color-scheme: dark)").matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
  listeners.forEach((listener) => listener());
}

export function useTheme(): Theme {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }, stored);
}
