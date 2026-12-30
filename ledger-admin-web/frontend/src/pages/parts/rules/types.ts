// SPDX-License-Identifier: AGPL-3.0-or-later
// What the page of a project's rules and the page of a shared set are told in the same way.
import type { CodeValue, Limits } from "@/lib/types";

export interface RuleText {
  level: string | null;
  phases: string[];
  role: string | null;
  kindCode: string | null;
  sortOrder?: number | null;
  title: string | null;
  body: string | null;
  adrRef: string | null;
  sourceQuote: string | null;
  overridesRuleId: string | null;
}

export interface Rule extends RuleText {
  ruleId: string;
  setCode: string;
  verNo: number;
  level: string;
  role: string;
  kindCode: string;
  sortOrder: number;
  title: string;
  createdBy: string;
  createdAt: string;
}

export interface Draft extends RuleText {
  ruleId: string;
  setCode: string;
  action: "ADD" | "CHANGE" | "RETIRE";
  originAuthor: string | null;
  originProposalId: string | null;
}

export interface Proposal extends RuleText {
  proposalId: string;
  projectId: string;
  action: "ADD" | "CHANGE" | "RETIRE";
  targetRuleId: string | null;
  stale: boolean;
  ownerOnlyOverride: boolean;
  reason: string;
  state: string;
  proposedBy: string;
  proposedAt: string;
  decidedBy: string | null;
  decidedAt: string | null;
  decisionReason: string | null;
  version: number;
}

export interface Revision {
  revNo: number;
  sha256: string;
  publishedBy: string;
  publishedAt: string;
  reason: string;
  delegated: boolean;
}

export interface RevisionDiff {
  added: Rule[];
  changed: { ruleId: string; fromVerNo: number; toVerNo: number; rule: Rule }[];
  retired: Rule[];
}

export interface Preview {
  draftRev: number;
  noChange: boolean;
  activeRuleCount: number;
  diff: { added: Draft[]; changed: Draft[]; retired: string[] };
  affectedProjects: { projectId: string; totalRules: number; canonicalBytes: number }[];
}

/** A rule form that was refused, as it was sent. */
export interface SentDraft {
  ruleId: string | null;
  level: string | null;
  phases: string[] | null;
  role: string | null;
  kindCode: string | null;
  adrRef: string | null;
  sourceQuote: string | null;
  overridesRuleId: string | null;
  sortOrder: number | null;
  title: string | null;
  body: string | null;
  reason: string | null;
}

export interface RuleFilter {
  level: string[] | null;
  phase: string[] | null;
  role: string[] | null;
  kind: string[] | null;
}

export interface WorkProps {
  activeTab: string;
  filter: RuleFilter;
  drafts: Draft[];
  draftCount: number;
  preview: Preview;
  revisions: Revision[];
  fromRev: number | null;
  toRev: number | null;
  revDiff: RevisionDiff | null;
  pendingProposals: Proposal[];
  decidedProposals: Proposal[];
  publishedRules: Record<string, Rule>;
  draftRev: number;
  addDraftKey: string;
  changeDraftKeys: Record<string, string>;
  retireDraftKeys: Record<string, string>;
  addDraft?: SentDraft;
  changeDraft?: SentDraft;
  retireDraft?: SentDraft;
  /** A refused edit of a draft, and the keys of the forms that edit the drafts. */
  editDraft?: SentDraft;
  editDraftKeys?: Record<string, string>;
  /** The decision records that a rule of a project can name; a shared set names them by hand. */
  adrRefs?: { id: string; title: string }[];
  refusedPublication?: { reason: string | null };
  refusedDecision?: { proposalId: string; decision: string | null; reason: string | null };
  levels: string[];
  phases: string[];
  roles: string[];
  kinds: CodeValue[];
  projectNames: Record<string, string>;
  limits: Limits;
}

/** Which rules a page works on. */
export interface Space {
  /** The address of the page; its forms are sent below it. */
  path: string;
  /** The set whose rules this page changes. */
  ownSet: string;
  /** A retired set is only read. */
  editable: boolean;
  /** What is changed takes effect in every project, so the owner confirms the sign-in once more. */
  global: boolean;
}

export const tabHref = (space: Space, tab: string) => `${space.path}?tab=${tab}`;
