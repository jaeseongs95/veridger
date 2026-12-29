// SPDX-License-Identifier: AGPL-3.0-or-later
import { type RefObject, useEffect, useState } from "react";
import { cx } from "./cx";

/**
 * A row wider than its room, such as a row of tabs, fades out on the side where more of it is hidden: without a scrollbar nothing
 * else tells that there is more. `again` names what changes the width of the row.
 */
export function useEdges(row: RefObject<HTMLElement | null>, again: unknown): string {
  const [hidden, setHidden] = useState({ before: false, after: false });
  useEffect(() => {
    const box = row.current;
    if (!box) return;
    const measure = () => setHidden({ before: box.scrollLeft > 1, after: box.scrollLeft + box.clientWidth < box.scrollWidth - 1 });
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(box);
    box.addEventListener("scroll", measure, { passive: true });
    return () => {
      observer.disconnect();
      box.removeEventListener("scroll", measure);
    };
  }, [row, again]);
  return cx(hidden.before && "mask-l-from-[calc(100%-3rem)]", hidden.after && "mask-r-from-[calc(100%-3rem)]");
}
