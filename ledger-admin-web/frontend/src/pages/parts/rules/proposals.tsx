// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Empty, Facts, Section } from "@/ui/layout";
import { LongText, Names } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, None, Time } from "@/ui/text";
import { Approve, DraftsLink, Reject, rejects } from "./decision";
import { useNarrow } from "./narrow";
import { Compare, PhoneTitle } from "./text";
import type { Proposal, Space, WorkProps } from "./types";

/** The proposal in the popup: read first, or with the form of a decision. */
type Opened = { id: string; mode: "view" | "approve" | "reject" } | null;

const marks = (proposal: Proposal) => (
  <>
    {proposal.ownerOnlyOverride && <Badge tone="bad">{t("rules.proposal.ownerDecision")}</Badge>}
    {proposal.stale && <Badge tone="warn">{t("rules.proposal.stale")}</Badge>}
  </>
);

/** What a proposal is called: its own title, else the one of the rule it changes. */
function useTitle() {
  const { publishedRules } = useProps<WorkProps>();
  return (proposal: Proposal) =>
    proposal.title ??
    (proposal.targetRuleId ? (publishedRules[proposal.targetRuleId]?.title ?? proposal.targetRuleId) : proposal.proposalId);
}

/** What a proposal asks for; a decided one is not compared with the rule that may have taken it in. */
function Content({
  proposal,
  reason,
}: {
  proposal: Proposal;
  /** A rejection is written against why it was proposed. */ reason?: boolean;
}) {
  const { publishedRules } = useProps<WorkProps>();
  const before = proposal.targetRuleId ? publishedRules[proposal.targetRuleId] : undefined;
  const pending = proposal.state === "PENDING";
  return (
    <>
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone="info">{label("ruleAction", proposal.action)}</Badge>
        <Badge tone="warn">{t("rules.proposal.agentAuthored")}</Badge>
        {marks(proposal)}
      </div>
      <Compare
        before={pending || proposal.action === "RETIRE" ? before : undefined}
        after={proposal.action === "RETIRE" ? null : proposal}
      />
      {reason && (
        <p className="break-words whitespace-pre-wrap">
          <strong>{t("history.reason")}</strong>: {proposal.reason}
        </p>
      )}
    </>
  );
}

function View({ space, proposal, decide }: { space: Space; proposal: Proposal; decide: (mode: "approve" | "reject") => void }) {
  const { projectNames } = useProps<WorkProps>();
  const names = useNames();
  const pending = proposal.state === "PENDING";
  return (
    <div className="space-y-3">
      <Content proposal={proposal} />
      <LongText key={proposal.reason}>
        <p className="break-words whitespace-pre-wrap">
          <strong>{t("history.reason")}</strong>: {proposal.reason}
        </p>
      </LongText>
      <Facts
        items={[
          [t("rules.proposal.proposer"), names.session(proposal.proposedBy, proposal.proposedAt)],
          // the page of a project has only its own proposals
          !space.path.startsWith("/projects/") && [t("common.project"), projectNames[proposal.projectId] ?? proposal.projectId],
          [t("col.at"), <Time key="at" at={proposal.proposedAt} full />],
          !!proposal.targetRuleId && [t("rules.proposal.targetRule"), <Code key="rule">{proposal.targetRuleId}</Code>],
          !pending && [
            t("common.status"),
            <Status key="state" state={proposal.state}>
              {label("ruleProposalState", proposal.state)}
            </Status>,
          ],
          !pending && !!proposal.decidedBy && [t("rules.proposal.decider"), names.session(proposal.decidedBy, proposal.decidedAt)],
          !pending && !!proposal.decidedAt && [t("rules.proposal.decidedAt"), <Time key="decided" at={proposal.decidedAt} full />],
          !pending && !!proposal.decisionReason && [t("rules.proposal.decisionReason"), proposal.decisionReason],
        ]}
      />
      {pending && (
        <DialogFooter>
          <Button look="danger" aria-label={`${t("rules.proposal.reject")}: ${proposal.proposalId}`} onClick={() => decide("reject")}>
            {t("rules.proposal.reject")}
          </Button>
          <Button look="primary" aria-label={`${t("rules.proposal.approve")}: ${proposal.proposalId}`} onClick={() => decide("approve")}>
            {t("rules.proposal.approve")}
          </Button>
        </DialogFooter>
      )}
    </div>
  );
}

function Pending({ decide }: { decide: (opened: Opened) => void }) {
  const { pendingProposals, publishedRules } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const before = (proposal: Proposal) => (proposal.targetRuleId ? publishedRules[proposal.targetRuleId] : undefined);
  const title = useTitle();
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
  // the latest proposal first, as the head of the column tells
  const pending = pendingProposals.toSorted((a, b) => Date.parse(b.proposedAt) - Date.parse(a.proposedAt));
  const narrow = useNarrow(pending, (proposal) => `${proposal.proposalId} ${title(proposal)} ${proposer(proposal)}`, {
    label: t("col.kind"),
    options: ["ADD", "CHANGE", "RETIRE"].map((value) => ({ value, label: label("ruleAction", value) })),
    of: (proposal) => proposal.action,
  });
  return (
    <>
    {narrow.bar}
    <Records
      key={narrow.key}
      name="rule-proposals-pending"
      label={t("rules.proposals.pendingTitle")}
      rows={narrow.shown}
      rowKey={(proposal) => proposal.proposalId}
      onOpen={(proposal) => decide({ id: proposal.proposalId, mode: "view" })}
      columns={[
        { key: "title", header: t("col.title"), main: true, cell: title },
        { key: "kind", header: t("col.kind"), essential: true, cell: kind },
        { key: "id", header: t("col.id"), cell: (proposal) => <Code className="text-muted">{proposal.proposalId}</Code> },
        { key: "level", header: t("rules.field.level"), desktopOnly: true, cell: level },
        { key: "proposer", header: t("rules.proposal.proposer"), cell: proposer },
        { key: "at", header: t("rules.proposal.proposedAtSorted"), essential: true, cell: (proposal) => <Time at={proposal.proposedAt} /> },
      ]}
      item={(proposal) => ({
        title: <PhoneTitle>{title(proposal)}</PhoneTitle>,
        subtitle: proposal.proposalId,
        status: kind(proposal),
        facts: [level(proposal), proposer(proposal), <Time key="at" at={proposal.proposedAt} />],
      })}
      actions={(proposal) => [
        { label: t("rules.proposal.approve"), onSelect: () => decide({ id: proposal.proposalId, mode: "approve" }) },
        { label: t("rules.proposal.reject"), danger: true, onSelect: () => decide({ id: proposal.proposalId, mode: "reject" }) },
      ]}
      empty={narrow.none ?? <Empty title={t("rules.proposals.pendingEmpty")} />}
    />
    </>
  );
}

function Decided({ open }: { open: (opened: Opened) => void }) {
  const { decidedProposals } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const title = useTitle();
  const state = (proposal: Proposal) => <Status state={proposal.state}>{label("ruleProposalState", proposal.state)}</Status>;
  const proposer = (proposal: Proposal) => names.session(proposal.proposedBy, proposal.proposedAt);
  const decider = (proposal: Proposal) => (proposal.decidedBy ? names.session(proposal.decidedBy, proposal.decidedAt) : <None />);
  // the latest decision first
  const decided = decidedProposals.toSorted((a, b) => Date.parse(b.decidedAt ?? b.proposedAt) - Date.parse(a.decidedAt ?? a.proposedAt));
  const narrow = useNarrow(decided, (proposal) => `${proposal.proposalId} ${title(proposal)} ${proposal.decisionReason ?? ""}`, {
    label: t("common.status"),
    options: ["ACCEPTED", "REJECTED"].map((value) => ({ value, label: label("ruleProposalState", value) })),
    of: (proposal) => proposal.state,
  });
  return (
    <>
      {narrow.bar}
      <Records
        key={narrow.key}
        name="rule-proposals"
        label={t("rules.proposals.decidedTitle")}
        rows={narrow.shown}
        rowKey={(proposal) => proposal.proposalId}
        onOpen={(proposal) => open({ id: proposal.proposalId, mode: "view" })}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: (proposal) => <span title={title(proposal)}>{title(proposal)}</span> },
          { key: "id", header: t("col.id"), cell: (proposal) => <Code className="text-muted">{proposal.proposalId}</Code> },
          { key: "status", header: t("common.status"), essential: true, cell: state },
          {
            key: "decidedAt",
            header: t("rules.proposal.decidedAtSorted"),
            essential: true,
            cell: (proposal) => <Time at={proposal.decidedAt} />,
          },
          {
            key: "reason",
            header: t("history.reason"),
            desktopOnly: true,
            cell: (proposal) => <span className="block w-max max-w-48 whitespace-normal break-words">{proposal.decisionReason}</span>,
          },
          { key: "proposer", header: t("rules.proposal.proposer"), wideOnly: true, cell: proposer },
          { key: "decider", header: t("rules.proposal.decider"), desktopOnly: true, cell: decider },
        ]}
        item={(proposal) => ({
          title: <PhoneTitle>{title(proposal)}</PhoneTitle>,
          subtitle: proposal.proposalId,
          status: state(proposal),
          facts: [
            <Time key="at" at={proposal.decidedAt} />,
            <span key="proposer">
              {t("rules.proposal.proposer")}: {proposer(proposal)}
            </span>,
            <span key="decider">
              {t("rules.proposal.decider")}: {decider(proposal)}
            </span>,
          ],
        })}
        empty={narrow.none ?? <Empty title={t("rules.proposals.decidedEmpty")} />}
      />
    </>
  );
}

export function Proposals({ space }: { space: Space }) {
  const { pendingProposals, decidedProposals, preview, projectNames, refusedDecision } = useProps<WorkProps>();
  // a refused decision comes back with its popup open
  const [opened, setOpened] = useState<Opened>(() =>
    refusedDecision ? { id: refusedDecision.proposalId, mode: rejects(refusedDecision.decision) ? "reject" : "approve" } : null,
  );
  const title = useTitle();
  const chosen =
    opened &&
    (pendingProposals.find((proposal) => proposal.proposalId === opened.id) ??
      decidedProposals.find((proposal) => proposal.proposalId === opened.id));
  const close = () => setOpened(null);
  const heading = () => {
    if (!chosen) return "";
    if (opened.mode === "view") return title(chosen);
    return `${t(opened.mode === "reject" ? "rules.proposal.reject" : "rules.proposal.approve")}: ${title(chosen)}`;
  };
  return (
    <>
      <DraftsLink space={space} />
      <Parts inside
        parts={[
          {
            key: "pending",
            // the tab of the page counts the pending ones
            title: t("rules.proposals.pendingTab"),
            content: (
              <Section quiet title={t("rules.proposals.pendingTitle")}>
                {/* on the page of a project the one project that changes is that project */}
                {pendingProposals.length > 0 && (preview.affectedProjects.length > 1 || !space.path.startsWith("/projects/")) && (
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
          { key: "decided", title: t("rules.proposals.decidedTab"), count: decidedProposals.length, content: <Decided open={setOpened} /> },
        ]}
      />
      <Dialog open={!!chosen} onClose={close} title={heading()} description={chosen ? chosen.proposalId : undefined} side>
        {chosen && opened.mode !== "view" && (
          <div className="mb-5 space-y-3 border-b pb-4">
            <Content proposal={chosen} reason={opened.mode === "reject"} />
          </div>
        )}
        {chosen &&
          (opened.mode === "view" ? (
            <View space={space} proposal={chosen} decide={(mode) => setOpened({ id: chosen.proposalId, mode })} />
          ) : opened.mode === "reject" ? (
            <Reject space={space} proposal={chosen} onSaved={close} />
          ) : (
            <Approve space={space} proposal={chosen} onSaved={close} />
          ))}
      </Dialog>
    </>
  );
}
