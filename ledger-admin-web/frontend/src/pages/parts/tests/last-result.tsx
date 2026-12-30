// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Status } from "@/ui/status";
import { Code, TextLink, Time } from "@/ui/text";
import type { LastResult } from "./types";

/** The newest published result of a case: what it was, on which commit, when and in which run; `short` leaves the commit to the run. */
export const LastResultLine = ({ last, short }: { last: LastResult; short?: boolean }) => (
  <span className="inline-flex flex-wrap items-center gap-x-3 gap-y-1">
    <Status state={last.outcome}>{label("testOutcome", last.outcome)}</Status>
    {short ? null : last.commit ? (
      <span title={last.commit}>
        {t("tests.cases.lastResult.commit")} <Code>{last.commit.slice(0, 9)}</Code>
      </span>
    ) : (
      <span className="text-muted">{t("tests.cases.lastResult.noCommit")}</span>
    )}
    <Time at={last.publishedAt} full />
    <span>
      {t("tests.runs.run")}{" "}
      <TextLink href={`/tests/runs/${encodeURIComponent(last.runId)}`} className="font-mono text-[0.92em]" inText>
        {last.runId}
      </TextLink>
    </span>
  </span>
);
