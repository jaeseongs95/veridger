// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { cx } from "@/ui/cx";

/** The name of a row that has no page of its own: it opens what the row holds in a dialog. */
export function Opener({ text, onOpen }: { text: string; onOpen: () => void }) {
  const { touch } = useKit();
  return (
    <button type="button" aria-haspopup="dialog" onClick={onOpen} className={cx("block w-full truncate text-left underline-offset-3 hover:underline", touch ? "min-h-11" : "min-h-6")}>
      {text}
    </button>
  );
}
