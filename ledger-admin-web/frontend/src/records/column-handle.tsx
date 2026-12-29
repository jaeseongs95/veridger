// SPDX-License-Identifier: AGPL-3.0-or-later
import { MAX_WIDTH, MIN_WIDTH } from "@/lib/columns";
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

/** The right edge of a head, dragged or moved with the arrow keys. */
export function ColumnHandle({ name, width, preview, commit, restore }: Props) {
  const drag = useColumnResize(width, preview, commit);
  return (
    <button
      type="button"
      {...drag}
      role="separator"
      aria-orientation="vertical"
      aria-label={t("ui.columns.resize", name)}
      aria-valuenow={width}
      aria-valuemin={MIN_WIDTH}
      aria-valuemax={MAX_WIDTH}
      data-nodrag
      onDoubleClick={restore}
      onKeyDown={(event) => {
        if (event.key !== "ArrowLeft" && event.key !== "ArrowRight" && event.key !== "Home") return;
        event.preventDefault();
        if (event.key === "Home") restore();
        else commit(width + (event.key === "ArrowLeft" ? -STEP : STEP));
      }}
      className="group/handle absolute inset-y-0 right-0 flex w-6 cursor-col-resize touch-none justify-end -outline-offset-2"
    >
      {/* a border, not a background: a high contrast theme keeps it */}
      <span
        aria-hidden="true"
        className="my-2 border-r border-control opacity-0 group-hover/th:opacity-60 group-hover/handle:border-r-2 group-hover/handle:border-accent group-hover/handle:opacity-100 group-focus-visible/handle:border-r-2 group-focus-visible/handle:border-accent group-focus-visible/handle:opacity-100 touch:opacity-60"
      />
    </button>
  );
}
