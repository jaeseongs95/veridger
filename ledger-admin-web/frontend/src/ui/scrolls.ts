// SPDX-License-Identifier: AGPL-3.0-or-later
import { useLayoutEffect, useRef, useState } from "react";

/** The tab stop of a box without a control inside: the keyboard has to reach it only where there is something to scroll to. */
export function useScrollStop<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const [scrolls, setScrolls] = useState(false);
  useLayoutEffect(() => {
    const box = ref.current!;
    const measure = () => setScrolls(box.scrollWidth > box.clientWidth || box.scrollHeight > box.clientHeight);
    // a box at its full height does not change its size when its content grows, so the content is watched too
    const sizes = new ResizeObserver(measure);
    const watch = () => {
      sizes.observe(box);
      for (const part of box.children) sizes.observe(part);
      measure();
    };
    watch();
    const parts = new MutationObserver(watch);
    parts.observe(box, { childList: true });
    return () => {
      sizes.disconnect();
      parts.disconnect();
    };
  }, []);
  const tabIndex = scrolls ? 0 : undefined;
  return { ref, tabIndex };
}
