// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ComponentProps } from "react";
import { usePageState } from "@/lib/page-state";
import { cx } from "./cx";

/**
 * Holds what writes while its page is old. While the page is being checked, which takes a moment, it takes no input and keeps
 * its look; once the check has failed it looks disabled as well. What only reads stands outside.
 */
export function Lock({ className, inert, ...rest }: ComponentProps<"fieldset">) {
  const { standing } = usePageState();
  return <fieldset {...rest} disabled={standing !== "current" && standing !== "checking"} inert={inert || standing === "checking"} className={cx("min-w-0", className)} />;
}
