// SPDX-License-Identifier: AGPL-3.0-or-later
// The purposes of a project, each in one place: a waiting proposal to decide, a confirmed purpose, or a retired one.
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Disclosure, Section } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Code } from "@/ui/text";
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

const Rows = ({ children }: { children: ReactNode }) => <ul className="divide-y rounded-lg border bg-surface">{children}</ul>;

const Name = ({ purpose }: { purpose: Purpose }) => (
  <>
    <p className="font-medium">{purpose.text}</p>
    <Code className="text-muted">{purpose.id}</Code>
  </>
);

export function PurposeList({ purposes, checks }: { purposes: Purpose[]; checks: PurposeCheck[] }) {
  const { milestone, operationKey } = useProps<{ milestone: string | null; operationKey: string }>();
  const names = useNames();
  const confirm = useConfirm();
  const [busy, setBusy] = useState(false);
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
  if (purposes.length === 0) return <p className="text-muted">{t("purposes.none")}</p>;
  const checkOf = (purpose: Purpose) => checks.find((check) => check.purpose.id === purpose.id);
  const rank = (purpose: Purpose) => STANDINGS.indexOf(checkOf(purpose)?.standing ?? "");
  const proposals = purposes.filter(waits);
  const confirmed = purposes.filter((purpose) => !waits(purpose) && purpose.state === "CONFIRMED").sort((a, b) => rank(a) - rank(b));
  const retired = purposes.filter((purpose) => !waits(purpose) && purpose.state !== "CONFIRMED");
  return (
    <>
      {proposals.length > 0 && (
        <Section title={t("purposes.decide")} count={proposals.length}>
          <Rows>
            {proposals.map((purpose) => {
              const check = checkOf(purpose);
              return (
                <li key={purpose.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3">
                  <Status state={purpose.state} className="w-24">
                    {label("purposeState", purpose.state)}
                  </Status>
                  <div className="min-w-0 flex-1 basis-60 space-y-1">
                    <Name purpose={purpose} />
                    {purpose.proposedText !== null && purpose.proposedText !== purpose.text && (
                      <p>
                        <span className="font-medium">{t("purposes.col.proposal")}: </span>
                        {purpose.proposedText === "" ? t("purposes.proposal.retire") : purpose.proposedText}
                      </p>
                    )}
                    <p className="text-xs text-muted">{t("purposes.proposal.by", names.session(purpose.proposedBy, purpose.proposedAt))}</p>
                    {/* a confirmed purpose with a proposed change still stands in the milestone, and is not listed again below */}
                    {check && (
                      <>
                        <Standing check={check} />
                        <CheckCases check={check} />
                      </>
                    )}
                  </div>
                  <div className="flex gap-2">
                    <Button look="primary" disabled={busy} aria-label={t("purposes.action.confirmNamed", purpose.id)} onClick={() => decide(purpose, "confirm")}>
                      {t("purposes.action.confirm")}
                    </Button>
                    <Button disabled={busy} aria-label={t("purposes.action.refuseNamed", purpose.id)} onClick={() => decide(purpose, "refuse")}>
                      {t("purposes.action.refuse")}
                    </Button>
                  </div>
                </li>
              );
            })}
          </Rows>
        </Section>
      )}
      <Section title={t("purposes.confirmed")} count={confirmed.length}>
        {checks.length > 0 && <StandingCounts checks={checks} />}
        {confirmed.length === 0 ? (
          <p className="text-muted">{t("purposes.checks.none")}</p>
        ) : (
          <Rows>
            {confirmed.map((purpose) => {
              const check = checkOf(purpose);
              return (
                <li key={purpose.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3">
                  {check && <Standing check={check} className="w-24" />}
                  <div className="min-w-0 flex-1 basis-60 space-y-1">
                    <Name purpose={purpose} />
                    {check && <CheckCases check={check} />}
                  </div>
                  <Button look="ghost" className="text-bad" aria-label={t("purposes.action.retireNamed", purpose.id)} onClick={() => retire(purpose)}>
                    {t("purposes.action.retire")}
                  </Button>
                </li>
              );
            })}
          </Rows>
        )}
      </Section>
      {retired.length > 0 && (
        <Disclosure plain title={t("purposes.retired", retired.length)}>
          <Rows>
            {retired.map((purpose) => (
              <li key={purpose.id} className="space-y-1 px-4 py-3">
                <Name purpose={purpose} />
              </li>
            ))}
          </Rows>
        </Disclosure>
      )}
      {confirm.dialog}
    </>
  );
}
