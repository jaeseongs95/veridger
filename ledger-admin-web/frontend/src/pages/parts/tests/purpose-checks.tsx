// SPDX-License-Identifier: AGPL-3.0-or-later
// How a confirmed purpose stands in a milestone, by its test cases.
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { RecordLink } from "@/records/item/sections";
import { Disclosure } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Status, toneOf } from "@/ui/status";
import { Code, Time } from "@/ui/text";

interface Check {
  caseId: string;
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

export const StandingCounts = ({ checks }: { checks: PurposeCheck[] }) => (
  <p className="flex flex-wrap gap-x-5 gap-y-1">
    {STANDINGS.map((standing) => (
      <span key={standing} className="inline-flex items-center gap-1.5 tabular-nums">
        <Status tone={toneOf(standing)}>{label("purposeStanding", standing)}</Status>
        {checks.filter((check) => check.standing === standing).length}
      </span>
    ))}
  </p>
);

export const Standing = ({ check, className }: { check: PurposeCheck; className?: string }) => (
  <Status state={check.standing} className={className}>
    {label("purposeStanding", check.standing)}
  </Status>
);

/** The end-to-end cases of a purpose, and the other linked cases for reference. */
export function CheckCases({ check }: { check: PurposeCheck }) {
  const endToEnd = useFew(check.endToEnd, 5);
  const reference = useFew(check.reference, 5);
  return (
    <>
      {check.endToEnd.length > 0 && (
        <ul aria-label={t("purposes.col.cases")} className="space-y-1 text-sm">
          {endToEnd.shown.map((one) => (
            <li key={one.caseId} className="flex flex-wrap items-center gap-x-3">
              <RecordLink entity="test_case" id={one.caseId} />
              <span>{t(one.bypass ? "purposes.flow.bypass" : "purposes.flow.main")}</span>
              <Status state={one.standing}>{one.standing === null ? t("purposes.case.outside") : label("testStanding", one.standing)}</Status>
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
          <ul className="space-y-1">
            {reference.shown.map((one) => (
              <li key={one.caseId}>
                <RecordLink entity="test_case" id={one.caseId} />
              </li>
            ))}
          </ul>
          {reference.more}
        </Disclosure>
      )}
    </>
  );
}
