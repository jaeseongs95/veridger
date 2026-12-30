// SPDX-License-Identifier: AGPL-3.0-or-later
// Dragging the heads of a table: a head to another place, and the edge of a head to another width.
import { type DragEvent, type MouseEvent, type PointerEvent, useEffect, useRef, useState } from "react";
import { clampWidth } from "@/lib/columns";

/** How far a pointer goes before a press on a head is a move. */
const SLACK = 6;

export interface Drop {
  /** The head that shows where the column comes to stand, at its left or right edge. */
  key: string;
  side: "before" | "after";
}

/** Moving a column among `keys`, the columns on the screen from left to right. */
export function useColumnMove(keys: string[], move: (key: string, toIndex: number) => void) {
  const [drop, setDrop] = useState<Drop | null>(null);
  const dragged = useRef(false);
  const stop = useRef<(() => void) | null>(null);
  useEffect(() => () => stop.current?.(), []);

  function start(key: string, event: PointerEvent<HTMLElement>) {
    const head = event.currentTarget;
    const target = event.target as Element;
    // a popup is a child of its head for React, not on the page
    if (event.button !== 0 || !head.contains(target) || target.closest("[data-nodrag]")) return;
    stop.current?.();
    dragged.current = false;
    const { pointerId, clientX, clientY } = event;
    const row = head.parentElement!;
    const from = keys.indexOf(key);
    let to = from;

    const moved = (next: globalThis.PointerEvent) => {
      if (next.pointerId !== pointerId) return;
      if (!dragged.current && Math.hypot(next.clientX - clientX, next.clientY - clientY) <= SLACK) return;
      dragged.current = true;
      // the place among the other columns: behind every one whose middle the pointer has passed
      to = keys.filter((other) => {
        if (other === key) return false;
        const box = row.querySelector(`[data-column="${other}"]`)?.getBoundingClientRect();
        return !!box && box.width > 0 && box.left + box.width / 2 < next.clientX;
      }).length;
      setDrop(to === from ? null : { key: keys[to]!, side: to > from ? "after" : "before" });
    };
    const end = () => {
      window.removeEventListener("pointermove", moved);
      window.removeEventListener("pointerup", released);
      window.removeEventListener("pointercancel", cancelled);
      window.removeEventListener("keydown", pressed);
      stop.current = null;
      setDrop(null);
    };
    const released = (next: globalThis.PointerEvent) => {
      if (next.pointerId !== pointerId) return;
      end();
      if (!dragged.current) return;
      if (to !== from) move(key, to);
      // the click of this release comes before the timer
      setTimeout(() => (dragged.current = false));
    };
    const cancelled = (next: globalThis.PointerEvent) => {
      if (next.pointerId === pointerId) end();
    };
    const pressed = (next: KeyboardEvent) => {
      if (next.key !== "Escape") return;
      // the button may still be down: its release must not sort
      to = from;
      setDrop(null);
      window.removeEventListener("pointermove", moved);
      next.preventDefault();
    };
    window.addEventListener("pointermove", moved);
    window.addEventListener("pointerup", released);
    window.addEventListener("pointercancel", cancelled);
    window.addEventListener("keydown", pressed);
    stop.current = end;
  }

  return {
    drop,
    head: (key: string) => ({
      onPointerDown: (event: PointerEvent<HTMLElement>) => start(key, event),
      onClickCapture: (event: MouseEvent) => {
        if (!dragged.current) return;
        event.preventDefault();
        event.stopPropagation();
      },
      onDragStart: (event: DragEvent) => event.preventDefault(),
    }),
  };
}

/** Dragging the edge of a head: `preview` follows the pointer, `commit` keeps the width it was let go at. */
export function useColumnResize(width: number, preview: (width: number | null) => void, commit: (width: number) => void) {
  const drag = useRef<{ x: number; from: number; to: number | null } | null>(null);
  const finish = (keep: boolean) => {
    const done = drag.current;
    drag.current = null;
    if (!done || done.to === null) return;
    if (keep) commit(done.to);
    preview(null);
  };
  return {
    onPointerDown: (event: PointerEvent<HTMLElement>) => {
      event.stopPropagation();
      if (event.button !== 0) return;
      event.preventDefault();
      event.currentTarget.setPointerCapture?.(event.pointerId);
      event.currentTarget.querySelector("input")?.focus();
      drag.current = { x: event.clientX, from: width, to: null };
    },
    onPointerMove: (event: PointerEvent) => {
      const now = drag.current;
      if (!now || (now.to === null && event.clientX === now.x)) return;
      now.to = clampWidth(now.from + event.clientX - now.x);
      preview(now.to);
    },
    onPointerUp: () => finish(true),
    onPointerCancel: () => finish(false),
    onLostPointerCapture: () => finish(false),
  };
}
