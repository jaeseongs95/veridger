// SPDX-License-Identifier: AGPL-3.0-or-later
// The purposes of a project, each in one place: a waiting proposal to decide, a confirmed purpose, or a retired one.
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Section } from "@/ui/layout";
import { LongText, PageRows, PART_ROWS } from "@/ui/more";
import { Parts } from "@/ui/parts";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { Code } from "@/ui/text";
import { CheckCases, type PurposeCheck, Standing, StandingCounts, STANDINGS } from "./purpose-checks";
import { shortTitle } from "./types";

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
  const [only, setOnly] = useState<string | null>(null);
  const { Records, device } = useKit();
  const phone = device === "phone";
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
      // the question shows what is retired, not only its number
      body: (
        <div className="space-y-2">
          <p className="font-medium text-ink wrap-anywhere">{shortTitle(purpose.text, 120)}</p>
          <p>{t("purposes.retireConfirm.body")}</p>
        </div>
      ),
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
  // another milestone or a decision can leave nothing of the chosen standing: then every purpose is listed
  const chosen = checks.some((check) => check.standing === only) ? only : null;
  const standing = (purpose: Purpose) => {
    const check = checkOf(purpose);
    return check && <Standing check={check} />;
  };
  const proposal = (purpose: Purpose) => (purpose.proposedText === "" ? t("purposes.proposal.retire") : purpose.proposedText);
  const state = (purpose: Purpose) => <Status state={purpose.state}>{label("purposeState", purpose.state)}</Status>;
  const list = (name: string, title: string, rows: Purpose[], mark: ((purpose: Purpose) => ReactNode) | null, actions?: (purpose: Purpose) => Action[], decides?: (purpose: Purpose) => ReactNode) => (
    <Records
      name={name}
      label={title}
      rows={rows}
      rowKey={(purpose) => purpose.id}
      onOpen={(purpose) => setOpened(purpose.id)}
      columns={[
        { key: "state", header: t("common.status"), hidden: !mark, essential: true, cell: (purpose) => mark?.(purpose) },
        { key: "text", header: t("nav.purposes"), main: true, cell: (purpose) => purpose.text },
        { key: "id", header: t("col.id"), cell: (purpose) => <Code>{purpose.id}</Code> },
        { key: "decide", header: t("ui.actions"), align: "end", hidden: !decides, essential: true, cell: (purpose) => decides?.(purpose) },
      ]}
      // one line of the text keeps a row of a phone to two lines; the popup of the row has all of it
      item={(purpose) => ({ title: <span className="line-clamp-1">{purpose.text}</span>, subtitle: purpose.id, status: mark?.(purpose) })}
      actions={actions}
      empty={<p className="text-muted">{t("purposes.checks.none")}</p>}
    />
  );
  const confirmedPart = (
    <>
      {checks.length > 0 && <StandingCounts checks={checks} chosen={chosen} onChoose={setOnly} />}
      {milestone === null && <p className="text-sm text-muted">{t("purposes.standing.needsMilestone")}</p>}
      {list(
        "purposes-confirmed",
        t("purposes.confirmed"),
        chosen ? confirmed.filter((purpose) => checkOf(purpose)?.standing === chosen) : confirmed,
        checks.length > 0 ? standing : null,
        (purpose) => [{ label: t("purposes.action.retireNamed", purpose.id), danger: true, onSelect: () => retire(purpose) }],
      )}
    </>
  );
  const decisions = (purpose: Purpose) => (
    // plain buttons: a primary one in every row leaves no main action on the screen
    <span className="inline-flex gap-2">
      <Button disabled={busy} aria-label={t("purposes.action.confirmNamed", purpose.id)} onClick={() => decide(purpose, "confirm")}>
        {t("purposes.action.confirm")}
      </Button>
      <Button disabled={busy} aria-label={t("purposes.action.refuseNamed", purpose.id)} onClick={() => decide(purpose, "refuse")}>
        {t("purposes.action.refuse")}
      </Button>
    </span>
  );
  // the row of a phone is one button, so there the two stay in its menu
  const proposalPart = list(
    "purposes-proposals",
    t("purposes.decide"),
    proposals,
    state,
    phone
      ? (purpose) => [
          { label: t("purposes.action.confirmNamed", purpose.id), disabled: busy, onSelect: () => decide(purpose, "confirm") },
          { label: t("purposes.action.refuseNamed", purpose.id), disabled: busy, onSelect: () => decide(purpose, "refuse") },
        ]
      : undefined,
    phone ? undefined : decisions,
  );
  const retiredPart = list("purposes-retired", t("purposes.retired"), retired, state);
  // one part alone has no tab, so it says itself what it is
  const alone = [confirmed, proposals, retired].filter((part) => part.length > 0).length === 1;
  const named = (title: string, content: ReactNode) => (
    <Section quiet={!alone} title={title}>
      {content}
    </Section>
  );
  const purpose = purposes.find((one) => one.id === opened);
  const check = purpose && checkOf(purpose);
  return (
    <>
      {/* fewer rows than a page of its own: the tabs, the counts and the pager stay within about a screen */}
      <PageRows value={PART_ROWS}>
      <Parts inside
        parts={[
          confirmed.length > 0 && { key: "confirmed", title: t("purposes.confirmed"), count: confirmed.length, content: named(t("purposes.confirmed"), confirmedPart) },
          proposals.length > 0 && { key: "proposals", title: t("purposes.decide"), count: proposals.length, content: named(t("purposes.decide"), proposalPart) },
          retired.length > 0 && { key: "retired", title: t("purposes.retired"), count: retired.length, content: named(t("purposes.retired"), retiredPart) },
        ]}
      />
      </PageRows>
      <Dialog open={purpose !== undefined} onClose={() => setOpened(null)} title={purpose ? `${t("nav.purposes")} ${purpose.id}` : ""} wide>
        {purpose && (
          <div className="space-y-3">
            <LongText>
              <p className="font-medium break-words whitespace-pre-wrap">{purpose.text}</p>
            </LongText>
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
                {/* what to do next where nothing has checked the purpose */}
                {check.standing === "NO_TEST" && (
                  <p>
                    <ButtonLink href={href("/tests/new", { project: purpose.projectId })}>{t("coverage.why.addCase")}</ButtonLink>
                  </p>
                )}
                {check.standing === "NOT_RUN" && <p className="text-sm text-muted">{t("purposes.standing.notRunHelp")}</p>}
                <CheckCases check={check} />
              </>
            ) : (
              <p className="text-sm text-muted">{t(milestone === null ? "purposes.standing.needsMilestone" : "purposes.standing.unconfirmed")}</p>
            )}
            {waits(purpose) && (
              <DialogFooter>
                <Button disabled={busy} aria-label={t("purposes.action.refuseNamed", purpose.id)} onClick={() => decide(purpose, "refuse")}>
                  {t("purposes.action.refuse")}
                </Button>
                <Button look="primary" disabled={busy} aria-label={t("purposes.action.confirmNamed", purpose.id)} onClick={() => decide(purpose, "confirm")}>
                  {t("purposes.action.confirm")}
                </Button>
              </DialogFooter>
            )}
          </div>
        )}
      </Dialog>
      {confirm.dialog}
    </>
  );
}
