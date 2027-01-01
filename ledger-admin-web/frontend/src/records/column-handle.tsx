// SPDX-License-Identifier: AGPL-3.0-or-later
import { MIN_WIDTH } from "@/lib/columns";
import { t } from "@/lib/i18n";
import { useColumnResize } from "./column-drag";

const STEP = 16;

interface Props {
  name: string;
  width: number;
  preview: (width: number | null) => void;
  commit: (width: number) => void;
  /** Gives the column its own width back. */
  restore: () => void;
}

/**
 * The right edge of a head, dragged with the pointer. The range input in it is what the keyboard and a screen reader
 * use; it takes no pointer, so a press goes to the edge.
 */
export function ColumnHandle({ name, width, preview, commit, restore }: Props) {
  const drag = useColumnResize(width, preview, commit);
  return (
    <span
      {...drag}
      data-nodrag
      onDoubleClick={restore}
      className="group/handle absolute inset-y-0 right-0 flex w-6 cursor-col-resize touch-none justify-end has-focus-visible:outline-2 has-focus-visible:-outline-offset-2 has-focus-visible:outline-accent"
    >
      <input
        type="range"
        aria-label={t("ui.columns.resize", name)}
        min={MIN_WIDTH}
        // a range needs an end: it is the window, and past that always one step more than the column has
        max={Math.max(window.innerWidth, width + STEP)}
        value={width}
        onChange={(event) => commit(Number(event.target.value))}
        onKeyDown={(event) => {
          if (event.key !== "ArrowLeft" && event.key !== "ArrowRight" && event.key !== "Home") return;
          event.preventDefault();
          if (event.key === "Home") restore();
          else commit(width + (event.key === "ArrowLeft" ? -STEP : STEP));
        }}
        className="pointer-events-none absolute inset-0 size-full opacity-0"
      />
      {/* a border, not a background: a high contrast theme keeps it */}
      <span
        aria-hidden="true"
        className="my-2 border-r border-control opacity-0 group-hover/th:opacity-60 group-hover/handle:border-r-2 group-hover/handle:border-accent group-hover/handle:opacity-100 group-has-focus-visible/handle:border-r-2 group-has-focus-visible/handle:border-accent group-has-focus-visible/handle:opacity-100 touch:opacity-60"
      />
    </span>
  );
}
