// SPDX-License-Identifier: AGPL-3.0-or-later
// How far a milestone is: the same bar and the same words on every screen that shows one.
import { t } from "@/lib/i18n";
import { cx } from "@/ui/cx";
import type { ItemTests, Readiness } from "./model";

interface Phrase {
  text: string;
  /** The color of the part of the bar that the text is about. */
  dot?: string;
}

/** Phrases side by side; one that does not fit beside the others goes to the next line, and only one longer than a line breaks. */
function Phrases({ phrases, className }: { phrases: (Phrase | false)[]; className?: string }) {
  const shown = phrases.filter((phrase) => phrase !== false);
  if (shown.length === 0) return null;
  return (
    // each phrase has the room of its dot before it, and that room of the first one of a line is cut off: no line ends or
    // starts with a dot
    <span className={cx("block overflow-hidden", className)}>
      <span className="-ml-3 flex flex-wrap tabular-nums">
        {shown.map(({ text, dot }, index) => (
          <span key={text} className="relative min-w-0 pl-3">
            {index > 0 && (
              <span aria-hidden="true" className="absolute left-1">
                ·
              </span>
            )}
            {dot && <span aria-hidden="true" className={cx("mr-1 inline-block size-2 rounded-full forced-color-adjust-none", dot)} />}
            {text}
          </span>
        ))}
      </span>
    </span>
  );
}

/**
 * The items of a milestone as a bar of the verified ones and those that wait for verification, the rest left empty. The items left
 * out (not an issue, merged, cancelled) are no part of it, and a milestone without an item has none.
 */
export function MilestoneBar({ m, className }: { m: Readiness; className: string }) {
  const counted = m.items - m.closedUnverified;
  if (counted <= 0) return null;
  return (
    <svg
      role="img"
      aria-label={t("milestones.items.bar", m.verifiedItems, m.reportedItems, m.unworkedItems)}
      viewBox={`0 0 ${counted} 1`}
      preserveAspectRatio="none"
      className={cx(
        "block h-1.5 overflow-hidden rounded-full bg-sunken forced-color-adjust-none forced-colors:bg-[Canvas] forced-colors:outline forced-colors:outline-[CanvasText]",
        className,
      )}
    >
      <rect width={m.verifiedItems} height={1} className="fill-good forced-colors:fill-[CanvasText]" />
      <rect x={m.verifiedItems} width={m.reportedItems} height={1} className="fill-info forced-colors:fill-[Highlight]" />
    </svg>
  );
}

/**
 * The bar of a milestone with its numbers as verified, waiting for verification and still to be worked on, and below them its tests,
 * which the bar does not draw. `excluded` is false where the screen names the items left out itself; `itemTests` is given by the
 * page of one milestone.
 */
export function MilestoneProgress({ m, excluded = true, itemTests, className }: { m: Readiness; excluded?: boolean; itemTests?: ItemTests; className?: string }) {
  return (
    <span className={cx("block space-y-1", className)}>
      <MilestoneBar m={m} className="w-full" />
      <Phrases
        phrases={[
          m.verifiedItems > 0 && { text: t("milestones.items.verified", m.verifiedItems), dot: "bg-good forced-colors:bg-[CanvasText]" },
          m.reportedItems > 0 && { text: t("milestones.items.reported", m.reportedItems), dot: "bg-info forced-colors:bg-[Highlight]" },
          m.unworkedItems > 0 && {
            text: t("milestones.items.unworked", m.unworkedItems),
            dot: "border border-control bg-sunken forced-colors:border-[CanvasText] forced-colors:bg-[Canvas]",
          },
        ]}
      />
      {/* the color of a warning is for the one that is about to be closed with them */}
      {excluded && m.closedUnverified > 0 && (
        <span className={cx("block", m.readinessState === "READY_TO_CLOSE" ? "text-warn" : "text-muted")}>
          {t("milestones.excluded", m.closedUnverified)}
        </span>
      )}
      <Phrases
        className="text-muted"
        phrases={[
          !!itemTests?.total && { text: t("milestones.tests.items", itemTests.total, itemTests.passed) },
          m.testsTotal > 0 && { text: t("milestones.tests.all", m.testsTotal, m.testsPassed) },
        ]}
      />
    </span>
  );
}
