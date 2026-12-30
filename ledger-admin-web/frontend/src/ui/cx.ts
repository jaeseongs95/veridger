// SPDX-License-Identifier: AGPL-3.0-or-later
import { clsx, type ClassValue } from "clsx";
import { extendTailwindMerge } from "tailwind-merge";

const merge = extendTailwindMerge({ extend: { classGroups: { "font-size": [{ text: ["xs", "sm", "base", "md", "lg", "xl"] }] } } });

/** Joins class names; a later one of the same kind wins. */
export const cx = (...names: ClassValue[]): string => merge(clsx(names));
