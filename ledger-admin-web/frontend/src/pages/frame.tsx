// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";

/** The menu around a page of the console. */
export function Console({ children }: { children: ReactNode }) {
  const { Shell } = useKit();
  return <Shell>{children}</Shell>;
}
