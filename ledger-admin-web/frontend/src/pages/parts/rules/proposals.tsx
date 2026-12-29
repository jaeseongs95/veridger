// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Empty, Section } from "@/ui/layout";
import { LongText, Names } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, None, Time } from "@/ui/text";
import { Approve, DraftsLink, Reject, rejects } from "./decision";
import { Compare } from "./text";
import type { Proposal, Space, WorkProps } from "./types";

/** The proposal in the popup: read first, or with the form of a decision. */
type Opened = { id: string; mode: "view" | "approve" | "reject" } | null;

const marks = (proposal: Proposal) => (
  <>
    {proposal.ownerOnlyOverride && <Badge tone="bad">{t("rules.proposal.ownerDecision")}</Badge>}
    {proposal.stale && <Badge tone="warn">{t("rules.proposal.stale")}</Badge>}
  </>
);

function View({ proposal, decide }: { proposal: Proposal; decide: (mode: "approve" | "reject") => void }) {
  const { publishedRules } = useProps<WorkProps>();
  const names = useNames();
  const before = proposal.targetRuleId ? publishedRules[proposal.targetRuleId] : undefined;
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone="info">{label("ruleAction", proposal.action)}</Badge>
        <Badge tone="warn">{t("rules.proposal.agentAuthored")}</Badge>
        {marks(proposal)}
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
      <LongText key={proposal.reason}>
        <p className="break-words whitespace-pre-wrap">
          <strong>{t("history.reason")}</strong>: {proposal.reason}
        </p>
      </LongText>
      <div className="flex flex-wrap gap-2">
        <Button look="primary" aria-label={`${t("rules.proposal.approve")}: ${proposal.proposalId}`} onClick={() => decide("approve")}>
          {t("rules.proposal.approve")}
        </Button>
        <Button look="danger" aria-label={`${t("rules.proposal.reject")}: ${proposal.proposalId}`} onClick={() => decide("reject")}>
          {t("rules.proposal.reject")}
        </Button>
      </div>
    </div>
  );
}

function Pending({ decide }: { decide: (opened: Opened) => void }) {
  const { pendingProposals, publishedRules } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const before = (proposal: Proposal) => (proposal.targetRuleId ? publishedRules[proposal.targetRuleId] : undefined);
  const title = (proposal: Proposal) => proposal.title ?? before(proposal)?.title ?? proposal.proposalId;
  const kind = (proposal: Proposal) => (
    <span className="inline-flex flex-wrap items-center gap-1">
      <Badge tone="info">{label("ruleAction", proposal.action)}</Badge>
      {marks(proposal)}
    </span>
  );
  const level = (proposal: Proposal) => {
    const value = proposal.level ?? before(proposal)?.level;
    return value ? label("ruleLevel", value) : "";
  };
  const proposer = (proposal: Proposal) => names.session(proposal.proposedBy, proposal.proposedAt);
  return (
    <Records
      name="rule-proposals-pending"
      label={t("rules.proposals.pendingTitle")}
      rows={pendingProposals}
      rowKey={(proposal) => proposal.proposalId}
      onOpen={(proposal) => decide({ id: proposal.proposalId, mode: "view" })}
      columns={[
        { key: "title", header: t("col.title"), main: true, cell: title },
        { key: "kind", header: t("col.kind"), cell: kind },
        { key: "id", header: t("col.id"), cell: (proposal) => <Code className="text-muted">{proposal.proposalId}</Code> },
        { key: "level", header: t("rules.field.level"), desktopOnly: true, cell: level },
        { key: "proposer", header: t("rules.proposal.proposer"), cell: proposer },
        { key: "at", header: t("col.at"), desktopOnly: true, cell: (proposal) => <Time at={proposal.proposedAt} /> },
      ]}
      item={(proposal) => ({
        title: title(proposal),
        subtitle: proposal.proposalId,
        status: kind(proposal),
        facts: [level(proposal), proposer(proposal), <Time key="at" at={proposal.proposedAt} />],
      })}
      actions={(proposal) => [
        { label: t("rules.proposal.approve"), onSelect: () => decide({ id: proposal.proposalId, mode: "approve" }) },
        { label: t("rules.proposal.reject"), danger: true, onSelect: () => decide({ id: proposal.proposalId, mode: "reject" }) },
      ]}
      empty={<Empty title={t("rules.proposals.pendingEmpty")} />}
    />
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
    <Records
      name="rule-proposals"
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
  );
}

export function Proposals({ space }: { space: Space }) {
  const { pendingProposals, decidedProposals, preview, projectNames, refusedDecision } = useProps<WorkProps>();
  // a refused decision comes back with its popup open
  const [opened, setOpened] = useState<Opened>(() => (refusedDecision ? { id: refusedDecision.proposalId, mode: rejects(refusedDecision.decision) ? "reject" : "approve" } : null));
  const chosen = opened && pendingProposals.find((proposal) => proposal.proposalId === opened.id);
  const close = () => setOpened(null);
  const heading = () => {
    if (!chosen) return "";
    if (opened.mode === "view") return chosen.proposalId;
    return `${t(opened.mode === "reject" ? "rules.proposal.reject" : "rules.proposal.approve")}: ${chosen.proposalId}`;
  };
  return (
    <>
      <DraftsLink space={space} />
      <Parts inside
        parts={[
          {
            key: "pending",
            title: t("rules.proposals.pendingTitle"),
            count: pendingProposals.length,
            content: (
              <Section quiet title={t("rules.proposals.pendingTitle")}>
                {pendingProposals.length > 0 && (
                  <Notice tone="info" title={t("rules.proposals.affected", preview.affectedProjects.length)}>
                    <Names
                      items={preview.affectedProjects.map((project) => (
                        <span key={project.projectId}>{projectNames[project.projectId] ?? project.projectId}</span>
                      ))}
                    />
                  </Notice>
                )}
                <Pending decide={setOpened} />
              </Section>
            ),
          },
          { key: "decided", title: t("rules.proposals.decidedTitle"), count: decidedProposals.length, content: <Decided /> },
        ]}
      />
      <Dialog open={!!chosen} onClose={close} title={heading()} side>
        {chosen &&
          (opened.mode === "view" ? (
            <View proposal={chosen} decide={(mode) => setOpened({ id: chosen.proposalId, mode })} />
          ) : opened.mode === "reject" ? (
            <Reject space={space} proposal={chosen} onSaved={close} />
          ) : (
            <Approve space={space} proposal={chosen} onSaved={close} />
          ))}
      </Dialog>
    </>
  );
}
