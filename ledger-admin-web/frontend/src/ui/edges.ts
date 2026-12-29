// SPDX-License-Identifier: AGPL-3.0-or-later
import { type RefObject, useEffect, useState } from "react";
import { cx } from "./cx";

/**
 * A row wider than its room, such as a row of tabs, fades out on the side where more of it is hidden: without a scrollbar nothing
 * else tells that there is more. `again` names what changes the width of the row; `down` measures a column that scrolls down,
 * such as a menu on a phone, whose scrollbar shows only while it moves.
 */
export function useEdges(row: RefObject<HTMLElement | null>, again: unknown, down = false): string {
  const [hidden, setHidden] = useState({ before: false, after: false });
  useEffect(() => {
    const box = row.current;
    if (!box) return;
    const measure = () => {
      const now = down
        ? { before: box.scrollTop > 1, after: box.scrollTop + box.clientHeight < box.scrollHeight - 1 }
        : { before: box.scrollLeft > 1, after: box.scrollLeft + box.clientWidth < box.scrollWidth - 1 };
      // the same edges keep the same state: `again` may be new at every render, and a new state would render again without end
      setHidden((before) => (before.before === now.before && before.after === now.after ? before : now));
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(box);
    box.addEventListener("scroll", measure, { passive: true });
    return () => {
      observer.disconnect();
      box.removeEventListener("scroll", measure);
    };
  }, [row, again, down]);
  if (down) return cx(hidden.before && "mask-t-from-[calc(100%-3rem)]", hidden.after && "mask-b-from-[calc(100%-3rem)]");
  return cx(hidden.before && "mask-l-from-[calc(100%-3rem)]", hidden.after && "mask-r-from-[calc(100%-3rem)]");
}
