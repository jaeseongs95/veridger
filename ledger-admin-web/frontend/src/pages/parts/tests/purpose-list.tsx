// SPDX-License-Identifier: AGPL-3.0-or-later
// The purposes of a project, each in one place: a waiting proposal to decide, a confirmed purpose, or a retired one.
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Disclosure, Section } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";
import { CheckCases, type PurposeCheck, Standing, StandingCounts, STANDINGS } from "./purpose-checks";

export interface Purpose {
  id: string;
  projectId: string;
  text: string;
  state: string;
  proposedText: string | null;
  proposedBy: string;
  proposedAt: string;
  version: number;
}

const waits = (purpose: Purpose) => purpose.state === "PROPOSED" || purpose.proposedText !== null;

export function PurposeList({ purposes, checks }: { purposes: Purpose[]; checks: PurposeCheck[] }) {
  const { milestone, operationKey } = useProps<{ milestone: string | null; operationKey: string }>();
  const names = useNames();
  const confirm = useConfirm();
  const [busy, setBusy] = useState(false);
  const [opened, setOpened] = useState<string | null>(null);
  const { Records } = useKit();
  const fields = (purpose: Purpose, action: string) => ({
    project: purpose.projectId,
    id: purpose.id,
    version: String(purpose.version),
    milestone: milestone ?? "",
    operationKey: `${operationKey}-${purpose.id}`,
    action,
  });
  const decide = (purpose: Purpose, action: "confirm" | "refuse") =>
    router.post("/purposes/decide", fields(purpose, action), { preserveScroll: true, preserveState: true, onStart: () => setBusy(true), onFinish: () => setBusy(false) });
  const retire = (purpose: Purpose) =>
    confirm.ask({
      title: t("purposes.retireConfirm", purpose.id),
      body: t("purposes.retireConfirm.body"),
      submit: t("purposes.action.retire"),
      action: "/purposes/decide",
      fields: fields(purpose, "retire"),
    });
  const checkOf = (purpose: Purpose) => checks.find((check) => check.purpose.id === purpose.id);
  const rank = (purpose: Purpose) => STANDINGS.indexOf(checkOf(purpose)?.standing ?? "");
  const proposals = purposes.filter(waits);
  const confirmed = purposes.filter((purpose) => !waits(purpose) && purpose.state === "CONFIRMED").sort((a, b) => rank(a) - rank(b));
  const retired = purposes.filter((purpose) => !waits(purpose) && purpose.state !== "CONFIRMED");
  if (purposes.length === 0) return <p className="text-muted">{t("purposes.none")}</p>;
  const standing = (purpose: Purpose) => {
    const check = checkOf(purpose);
    return check && <Standing check={check} />;
  };
  const proposal = (purpose: Purpose) => (purpose.proposedText === "" ? t("purposes.proposal.retire") : purpose.proposedText);
  const state = (purpose: Purpose) => <Status state={purpose.state}>{label("purposeState", purpose.state)}</Status>;
  const list = (name: string, title: string, rows: Purpose[], mark: (purpose: Purpose) => ReactNode, actions?: (purpose: Purpose) => Action[]) => (
    <Records
      name={name}
      label={title}
      rows={rows}
      rowKey={(purpose) => purpose.id}
      onOpen={(purpose) => setOpened(purpose.id)}
      columns={[
        { key: "state", header: t("common.status"), cell: mark },
        { key: "text", header: t("nav.purposes"), main: true, cell: (purpose) => purpose.text },
        { key: "id", header: t("col.id"), cell: (purpose) => <Code>{purpose.id}</Code> },
      ]}
      item={(purpose) => ({ title: purpose.text, subtitle: purpose.id, status: mark(purpose) })}
      actions={actions}
      empty={<p className="text-muted">{t("purposes.checks.none")}</p>}
    />
  );
  const confirmedPart = (
    <>
      {checks.length > 0 && <StandingCounts checks={checks} />}
      {list("purposes-confirmed", t("purposes.confirmed"), confirmed, standing, (purpose) => [{ label: t("purposes.action.retireNamed", purpose.id), danger: true, onSelect: () => retire(purpose) }])}
      {retired.length > 0 && (
        <Disclosure plain title={t("purposes.retired", retired.length)}>
          {list("purposes-retired", t("purposes.retired", retired.length), retired, state)}
        </Disclosure>
      )}
    </>
  );
  const proposalPart = list("purposes-proposals", t("purposes.decide"), proposals, state, (purpose) => [
    { label: t("purposes.action.confirmNamed", purpose.id), disabled: busy, onSelect: () => decide(purpose, "confirm") },
    { label: t("purposes.action.refuseNamed", purpose.id), disabled: busy, onSelect: () => decide(purpose, "refuse") },
  ]);
  const hasConfirmed = confirmed.length + retired.length > 0;
  // one part alone has no tab, so it says itself what it is
  const alone = !hasConfirmed || proposals.length === 0;
  const named = (title: string, count: number, content: ReactNode) => (
    <Section quiet={!alone} title={title} count={count}>
      {content}
    </Section>
  );
  const purpose = purposes.find((one) => one.id === opened);
  const check = purpose && checkOf(purpose);
  return (
    <>
      <Parts inside
        parts={[
          hasConfirmed && { key: "confirmed", title: t("purposes.confirmed"), count: confirmed.length, content: named(t("purposes.confirmed"), confirmed.length, confirmedPart) },
          proposals.length > 0 && { key: "proposals", title: t("purposes.decide"), count: proposals.length, content: named(t("purposes.decide"), proposals.length, proposalPart) },
        ]}
      />
      <Dialog open={purpose !== undefined} onClose={() => setOpened(null)} title={purpose?.id ?? ""} wide>
        {purpose && (
          <div className="space-y-3">
            <p className="font-medium break-words whitespace-pre-wrap">{purpose.text}</p>
            {waits(purpose) && (
              <>
                {purpose.proposedText !== null && purpose.proposedText !== purpose.text && (
                  <p className="break-words whitespace-pre-wrap">
                    <span className="font-medium">{t("purposes.col.proposal")}: </span>
                    {proposal(purpose)}
                  </p>
                )}
                <p className="text-xs text-muted">{t("purposes.proposal.by", names.session(purpose.proposedBy, purpose.proposedAt))}</p>
              </>
            )}
            {check ? (
              <>
                <Standing check={check} />
                <CheckCases check={check} />
              </>
            ) : (
              <None />
            )}
            {waits(purpose) && (
              <div className="flex gap-2">
                <Button look="primary" disabled={busy} aria-label={t("purposes.action.confirmNamed", purpose.id)} onClick={() => decide(purpose, "confirm")}>
                  {t("purposes.action.confirm")}
                </Button>
                <Button disabled={busy} aria-label={t("purposes.action.refuseNamed", purpose.id)} onClick={() => decide(purpose, "refuse")}>
                  {t("purposes.action.refuse")}
                </Button>
              </div>
            )}
          </div>
        )}
      </Dialog>
      {confirm.dialog}
    </>
  );
}
