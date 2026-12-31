// SPDX-License-Identifier: AGPL-3.0-or-later
// How far a milestone is: the same bar and the same words on every screen that shows one.
import { Fragment } from "react";
import { t } from "@/lib/i18n";
import { cx } from "@/ui/cx";
import type { Readiness } from "./model";

/** Phrases side by side, each of which stays on one line; they wrap between each other. */
function Phrases({ texts, className }: { texts: (string | false)[]; className?: string }) {
  const shown = texts.filter((text) => text !== false);
  if (shown.length === 0) return null;
  return (
    <span className={cx("flex flex-wrap gap-x-1 tabular-nums", className)}>
      {shown.map((text, index) => (
        <Fragment key={text}>
          {index > 0 && <span aria-hidden="true">·</span>}
          <span className="whitespace-nowrap">{text}</span>
        </Fragment>
      ))}
    </span>
  );
}

/**
 * The items of a milestone as verified, waiting for verification and still to be worked on, and below them its tests, which the
 * bar does not draw. The items left out (not an issue, merged, cancelled) are no part of the bar. `excluded` is false where the
 * screen names them itself.
 */
export function MilestoneProgress({ m, excluded = true, className }: { m: Readiness; excluded?: boolean; className?: string }) {
  const counted = m.items - m.closedUnverified;
  const share = (count: number) => ({ width: `${(count * 100) / counted}%` });
  return (
    <span className={cx("block space-y-1", className)}>
      {counted > 0 && (
        <span
          role="img"
          aria-label={t("milestones.items.bar", m.verifiedItems, m.reportedItems, m.unworkedItems)}
          className="flex h-1.5 w-full overflow-hidden rounded-full bg-sunken forced-color-adjust-none forced-colors:bg-[Canvas] forced-colors:outline forced-colors:outline-[CanvasText]"
        >
          <span className="bg-good forced-colors:bg-[CanvasText]" style={share(m.verifiedItems)} />
          <span className="bg-info forced-colors:bg-[Highlight]" style={share(m.reportedItems)} />
        </span>
      )}
      <Phrases
        texts={[
          m.verifiedItems > 0 && t("milestones.items.verified", m.verifiedItems),
          m.reportedItems > 0 && t("milestones.items.reported", m.reportedItems),
          m.unworkedItems > 0 && t("milestones.items.unworked", m.unworkedItems),
        ]}
      />
      {/* the color of a warning is for the one that is about to be closed with them */}
      {excluded && m.closedUnverified > 0 && (
        <span className={cx("block whitespace-nowrap", m.readinessState === "READY_TO_CLOSE" ? "text-warn" : "text-muted")}>
          {t("milestones.excluded", m.closedUnverified)}
        </span>
      )}
      <Phrases
        className="text-muted"
        texts={[
          m.itemTestsTotal > 0 && t("milestones.tests.items", m.itemTestsTotal, m.itemTestsPassed),
          m.testsTotal > 0 && t("milestones.tests.all", m.testsTotal, m.testsPassed),
        ]}
      />
    </span>
  );
}
