// SPDX-License-Identifier: AGPL-3.0-or-later
// How a confirmed purpose stands in a milestone, by its test cases.
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { RecordLink } from "@/records/item/references";
import { cx } from "@/ui/cx";
import { Disclosure } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Status, toneOf } from "@/ui/status";
import { Code, Time } from "@/ui/text";

interface Check {
  caseId: string;
  title?: string;
  bypass: boolean;
  standing: string | null;
  commit: string | null;
  at: string | null;
  otherCommit: boolean;
}

export interface PurposeCheck {
  purpose: { id: string; text: string };
  standing: string;
  endToEnd: Check[];
  reference: Check[];
}

/** The standings from the one that needs work most. */
export const STANDINGS = ["FAILED", "NO_TEST", "NOT_RUN", "CHECKED"];

/** How many confirmed purposes stand how; a count shows only those, and pressing it again shows all. */
export const StandingCounts = ({ checks, chosen, onChoose }: { checks: PurposeCheck[]; chosen: string | null; onChoose: (standing: string | null) => void }) => (
  <fieldset aria-label={t("purposes.filter")} className="flex min-w-0 flex-wrap gap-2">
    {STANDINGS.map((standing) => {
      const many = checks.filter((check) => check.standing === standing).length;
      // a standing that no purpose has is left out, so that the others stay on one line of a phone
      if (many === 0) return null;
      return (
        <button
          key={standing}
          type="button"
          aria-pressed={chosen === standing}
          onClick={() => onChoose(chosen === standing ? null : standing)}
          className={cx("inline-flex min-h-8 touch:min-h-11 items-center gap-1.5 rounded-md border px-2.5 text-sm tabular-nums", chosen === standing ? "border-accent bg-accent-soft" : "hover:bg-hover")}
        >
          <Status tone={toneOf(standing)}>{label("purposeStanding", standing)}</Status>
          {many}
        </button>
      );
    })}
  </fieldset>
);

export const Standing = ({ check, className }: { check: PurposeCheck; className?: string }) => (
  <Status state={check.standing} className={className}>
    {label("purposeStanding", check.standing)}
  </Status>
);

/** A case by its number, what it checks and how it stands. */
const CaseLine = ({ one }: { one: Check }) => (
  <>
    <RecordLink entity="test_case" id={one.caseId} />
    {one.title && (
      // the whole of it is on the page of the case
      <span className="line-clamp-2 min-w-0 basis-full wrap-anywhere" title={one.title}>
        {one.title}
      </span>
    )}
    <Status state={one.standing}>{one.standing === null ? t("purposes.case.outside") : label("testStanding", one.standing)}</Status>
  </>
);

/** The end-to-end cases of a purpose, and the other linked cases for reference. */
export function CheckCases({ check }: { check: PurposeCheck }) {
  const endToEnd = useFew(check.endToEnd, 5);
  const reference = useFew(check.reference, 5);
  return (
    <>
      {check.endToEnd.length > 0 && (
        <ul aria-label={t("purposes.col.cases")} className="space-y-2 text-sm">
          {endToEnd.shown.map((one) => (
            <li key={one.caseId} className="flex flex-wrap items-center gap-x-3">
              <CaseLine one={one} />
              <span className="text-muted">{t(one.bypass ? "purposes.flow.bypass" : "purposes.flow.main")}</span>
              {one.commit && (
                <Code className="text-muted">
                  <span title={one.commit}>{one.commit.length > 12 ? `${one.commit.slice(0, 9)}...` : one.commit}</span>
                </Code>
              )}
              {one.at && <Time at={one.at} className="text-muted" />}
              {one.otherCommit && <Badge tone="warn">{t("purposes.case.otherCommit")}</Badge>}
            </li>
          ))}
        </ul>
      )}
      {endToEnd.more}
      {check.reference.length > 0 && (
        <Disclosure plain title={t("purposes.reference", check.reference.length)}>
          <p className="mb-2 text-sm text-muted">{t("purposes.reference.help")}</p>
          <ul className="space-y-2 text-sm">
            {reference.shown.map((one) => (
              <li key={one.caseId} className="flex flex-wrap items-center gap-x-3">
                <CaseLine one={one} />
              </li>
            ))}
          </ul>
          {reference.more}
        </Disclosure>
      )}
    </>
  );
}
