// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ComponentProps } from "react";
import { usePageState } from "@/lib/page-state";
import { cx } from "./cx";

/**
 * Holds what writes while its page is old. While the page is being checked it takes no input and keeps its look, which changes
 * only when the check takes long; once the check has failed it is disabled as well. What only reads stands outside.
 */
export function Lock({ className, inert, ...rest }: ComponentProps<"fieldset">) {
  const { standing, slow } = usePageState();
  // inert and not disabled while it is checked, so that the focus stays on the control that has it
  return (
    <fieldset
      {...rest}
      disabled={standing !== "current" && standing !== "checking"}
      inert={inert || standing === "checking"}
      // on the controls themselves: a fieldset that is laid out as its content cannot be faded as a whole
      className={cx("min-w-0", slow && "[&_:is(button,input,select,textarea)]:opacity-50", className)}
    />
  );
}
