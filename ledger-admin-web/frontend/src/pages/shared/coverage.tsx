// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import type { ProjectChoice } from "@/lib/types";
import { NeedsProject } from "@/records/list";
import { ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Section } from "@/ui/layout";
import { coverageAddress, Entries, Kinds, Rows } from "../parts/tests/coverage-lists";
import type { Entry, OfKind, Row } from "../parts/tests/coverage-types";
import { type ByMilestone, MilestoneFilter } from "../parts/tests/milestone-filter";

interface Props extends ByMilestone {
  choice: ProjectChoice;
  coverage: { kinds: OfKind[] } | null;
  rows: Row[];
  kind: string | null;
  standing: string | null;
  withoutRegression: boolean;
  listing: string | null;
  listedRecord: string | null;
  entries: Entry[];
}

function Body() {
  const props = useProps<Props>();
  const { choice, milestone, coverage, rows, kind, standing, withoutRegression, listing, listedRecord, entries } = props;
  const address = coverageAddress(choice.selected, milestone);
  const narrowed = [kind && label("entity", kind), standing && label("coverageStanding", standing), withoutRegression && t("coverage.withoutRegression")].filter(Boolean).join(" · ");
  return (
    <>
      <MilestoneFilter
        path="/coverage"
        project={choice.selected}
        none={t("coverage.milestone.none")}
        label={t("coverage.milestone")}
        milestone={milestone}
        milestones={props.milestones}
        milestoneListed={props.milestoneListed}
      />
      {coverage && (
        <>
          <Section
            quiet
            title={t("coverage.counts")}
            actions={milestone !== null && <ButtonLink href={address({ kind: "issue", withoutRegression: true })}>{t("coverage.withoutRegression")}</ButtonLink>}
          >
            <Kinds kinds={coverage.kinds} address={address} />
          </Section>
          <Section
            title={t("coverage.rows")}
            count={rows.length}
            description={narrowed || undefined}
            actions={narrowed && <ButtonLink href={address({})}>{t("common.resetFilters")}</ButtonLink>}
          >
            <Rows rows={rows} address={address} />
          </Section>
          {/* what a count is made of lies over the page, so that the records do not move down */}
          <Dialog
            wide
            open={listing !== null}
            onClose={() => router.get(address({ kind, standing }), {}, { preserveState: true, preserveScroll: true })}
            title={listing ? `${label("coverageListing", listing)}${listedRecord ? ` — ${listedRecord}` : ""} (${entries.length})` : ""}
          >
            <Entries entries={entries} />
          </Dialog>
        </>
      )}
    </>
  );
}

export default function CoveragePage() {
  const { Page } = useKit();
  return (
    <Page title={t("nav.coverage")} description={t("coverage.intro")}>
      <NeedsProject>
        <Body />
      </NeedsProject>
    </Page>
  );
}
