// SPDX-License-Identifier: AGPL-3.0-or-later
import { useSyncExternalStore } from "react";

export type Theme = "system" | "light" | "dark";
const KEY = "veridger.theme";
const listeners = new Set<() => void>();
const DARK = "(prefers-color-scheme: dark)";
/** The choice that the storage did not take; it holds as long as the page does. */
let unsaved: Theme | null = null;

function stored(): Theme {
  if (unsaved !== null) return unsaved;
  try {
    const value = localStorage.getItem(KEY);
    return value === "light" || value === "dark" ? value : "system";
  } catch (failure) {
    console.error("the chosen theme could not be read", failure); // the storage is blocked
    return "system";
  }
}

function apply(theme: Theme) {
  const dark = theme === "dark" || (theme === "system" && matchMedia(DARK).matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
}

/** While the choice is the one of the system, a change of the system changes the page too; returns the way to stop. */
export function followSystemTheme(): () => void {
  const system = matchMedia(DARK);
  const changed = () => {
    if (stored() === "system") apply("system");
  };
  system.addEventListener("change", changed);
  return () => system.removeEventListener("change", changed);
}

export function setTheme(theme: Theme): void {
  try {
    if (theme === "system") localStorage.removeItem(KEY);
    else localStorage.setItem(KEY, theme);
    unsaved = null;
  } catch (failure) {
    console.error("the chosen theme could not be kept", failure); // the choice then lasts as long as the page
    unsaved = theme;
  }
  apply(theme);
  listeners.forEach((listener) => listener());
}

export function useTheme(): Theme {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }, stored);
}
