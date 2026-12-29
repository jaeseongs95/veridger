// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Card, Empty, Section } from "@/ui/layout";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, None, Time } from "@/ui/text";
import { Approve, DraftsLink, Reject, rejects } from "./decision";
import { Compare } from "./text";
import type { Proposal, Space, WorkProps } from "./types";

type Deciding = { id: string; reject: boolean } | null;

function PendingCard({ proposal, decide }: { proposal: Proposal; decide: (reject: boolean) => void }) {
  const { publishedRules } = useProps<WorkProps>();
  const names = useNames();
  const before = proposal.targetRuleId ? publishedRules[proposal.targetRuleId] : undefined;
  return (
    <Card className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <Code className="text-muted">{proposal.proposalId}</Code>
        <Badge tone="info">{label("ruleAction", proposal.action)}</Badge>
        <Badge tone="warn">{t("rules.proposal.agentAuthored")}</Badge>
        {proposal.ownerOnlyOverride && <Badge tone="bad">{t("rules.proposal.ownerDecision")}</Badge>}
        {proposal.stale && <Badge tone="warn">{t("rules.proposal.stale")}</Badge>}
      </div>
      {/* the content of an added rule begins with its title */}
      {before && proposal.title && <h3 className="font-semibold">{proposal.title}</h3>}
      <p className="flex flex-wrap gap-x-3 text-sm text-muted">
        <span>{names.session(proposal.proposedBy, proposal.proposedAt)}</span>
        <Code>{proposal.projectId}</Code>
        <Time at={proposal.proposedAt} />
        {proposal.targetRuleId && (
          <span>
            {t("rules.proposal.targetRule")}: <Code>{proposal.targetRuleId}</Code>
          </span>
        )}
      </p>
      <Compare before={before} after={proposal.action === "RETIRE" ? null : proposal} />
      <p className="break-words whitespace-pre-wrap">
        <strong>{t("history.reason")}</strong>: {proposal.reason}
      </p>
      <div className="flex flex-wrap gap-2">
        <Button look="primary" aria-label={`${t("rules.proposal.approve")}: ${proposal.proposalId}`} onClick={() => decide(false)}>
          {t("rules.proposal.approve")}
        </Button>
        <Button look="danger" aria-label={`${t("rules.proposal.reject")}: ${proposal.proposalId}`} onClick={() => decide(true)}>
          {t("rules.proposal.reject")}
        </Button>
      </div>
    </Card>
  );
}

function Decided() {
  const { decidedProposals } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const state = (proposal: Proposal) => <Status state={proposal.state}>{label("ruleProposalState", proposal.state)}</Status>;
  const proposer = (proposal: Proposal) => names.session(proposal.proposedBy, proposal.proposedAt);
  const decider = (proposal: Proposal) => (proposal.decidedBy ? names.session(proposal.decidedBy, proposal.decidedAt) : <None />);
  return (
    <Section title={t("rules.proposals.decidedTitle")} count={decidedProposals.length}>
      <Records
        label={t("rules.proposals.decidedTitle")}
        rows={decidedProposals}
        rowKey={(proposal) => proposal.proposalId}
        columns={[
          { key: "id", header: t("col.id"), cell: (proposal) => <Code className="text-muted">{proposal.proposalId}</Code> },
          { key: "status", header: t("common.status"), cell: state },
          { key: "reason", header: t("history.reason"), main: true, cell: (proposal) => <span title={proposal.decisionReason ?? undefined}>{proposal.decisionReason}</span> },
          { key: "proposer", header: t("rules.proposal.proposer"), cell: proposer },
          { key: "decider", header: t("rules.proposal.decider"), desktopOnly: true, cell: decider },
        ]}
        item={(proposal) => ({
          title: proposal.decisionReason ?? proposal.title ?? proposal.proposalId,
          subtitle: proposal.proposalId,
          status: state(proposal),
          facts: [proposer(proposal), decider(proposal)],
        })}
        empty={<Empty title={t("rules.proposals.decidedEmpty")} />}
      />
    </Section>
  );
}

export function Proposals({ space }: { space: Space }) {
  const { pendingProposals, preview, projectNames, refusedDecision } = useProps<WorkProps>();
  const [deciding, setDeciding] = useState<Deciding>(() => (refusedDecision ? { id: refusedDecision.proposalId, reject: rejects(refusedDecision.decision) } : null));
  const chosen = deciding && pendingProposals.find((proposal) => proposal.proposalId === deciding.id);
  const close = () => setDeciding(null);
  return (
    <>
      <Section title={t("rules.proposals.pendingTitle")} count={pendingProposals.length}>
        <DraftsLink space={space} />
        {pendingProposals.length === 0 && <Empty title={t("rules.proposals.pendingEmpty")} />}
        {pendingProposals.length > 0 && (
          <Notice tone="info" title={t("rules.proposals.affected", preview.affectedProjects.length)}>
            {preview.affectedProjects.map((project) => projectNames[project.projectId] ?? project.projectId).join(", ")}
          </Notice>
        )}
        {pendingProposals.map((proposal) => (
          <PendingCard key={proposal.proposalId} proposal={proposal} decide={(reject) => setDeciding({ id: proposal.proposalId, reject })} />
        ))}
      </Section>
      <Decided />
      <Dialog open={!!chosen} onClose={close} title={chosen ? `${t(deciding.reject ? "rules.proposal.reject" : "rules.proposal.approve")}: ${chosen.proposalId}` : ""}>
        {chosen && (deciding.reject ? <Reject space={space} proposal={chosen} onSaved={close} /> : <Approve space={space} proposal={chosen} onSaved={close} />)}
      </Dialog>
    </>
  );
}
