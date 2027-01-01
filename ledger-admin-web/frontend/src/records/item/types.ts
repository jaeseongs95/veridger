// SPDX-License-Identifier: AGPL-3.0-or-later
// What the pages of one issue, specification and task share (DetailScreens).
import type { MilestoneName } from "@/lib/types";

export type ItemKind = "issue" | "spec" | "task" | "adr";

export interface Deliverable {
  id: number;
  kind: string;
  deliverableRef: string;
  location: string | null;
  summary: string | null;
  checkRef: string | null;
  checkResult: string | null;
  attachmentId: string | null;
  by: string;
  at: string | null;
}

export interface Change {
  id: number;
  at: string;
  author: string;
  op: string;
  reason: string | null;
}

export interface AttachedFile {
  seq: number;
  fileName: string;
}

export interface Milestone {
  id: string;
  name: string;
  description: string | null;
  status: string;
}

interface VerificationSummary {
  id: string;
  result: string;
  retracted: boolean;
  recordedAt: string;
  performedBy: string;
  passed: number;
  items: number;
}

export interface VerificationState {
  required: boolean;
  enforced: boolean;
  status: string;
  latest: VerificationSummary | null;
  recent: VerificationSummary[];
  total: number;
  waivers: { reason: string; waivedAt: string }[];
}

export interface CaseStanding {
  caseId: string;
  title: string;
  standing: string;
}

export interface TestsCard {
  supported: boolean;
  gateEnabled: boolean;
  hasScope: boolean;
  projectId: string;
  milestoneId: string | null;
  milestoneName: string | null;
  members: number;
  met: number;
  unmet: number;
  blocks: boolean;
  owes: boolean;
  links: { linkNo: number; mode: string; kind: string; pattern: string; itemText: string | null; recheck: boolean }[];
  outside: string[];
  retired: string[];
  milestoneLeft: boolean;
  /** The first cases of each list; the server sends the others when the person turns the pages. */
  unmetCases: CaseStanding[];
  metCases: CaseStanding[];
  /** How the cases that a link names stand, for those in the scope. */
  linkStandings: Record<string, string>;
  completionWaivers: { reason: string; waivedAt: string }[];
  dropped: { caseId: string; title: string; droppedBy: string; droppedAt: string; reason: string }[];
  asked: { historyId: number; caseId: string; title: string; askedBy: string; askedAt: string; reason: string; met: boolean }[];
  items: { no: number; text: string; caseIds: string[]; standing: string }[];
  droppedItems: string[];
  /** The titles of the cases that the card names only by their number: linked, outside the milestone and retired. */
  caseTitles?: Record<string, string>;
}

export interface StatusChoices {
  entity: ItemKind;
  id: string;
  state: string;
  version: number;
  targets: string[];
  /** The state that opens a judged record again. */
  reopen: string | null;
  completion: string | null;
  verificationGap: string | null;
  testsBlocked: boolean;
  testsUnmet: number;
  testsMembers: number;
}

export interface RuleCheckWarning {
  missing: { ruleId: string; verNo: number; title: string }[];
}

/** The properties of the page of one item, beside the item itself. */
export interface ItemPage {
  verification: VerificationState | null;
  testsCard: TestsCard | null;
  linkedMilestones: Milestone[];
  availableMilestones: Milestone[];
  attachedFiles: Record<string, AttachedFile[]>;
  statusChoices: StatusChoices;
  completionHolds: { held: string; names: string }[];
  withdrawOperationKey: string;
  moveOperationKey: string;
  statusOperationKey: string;
  ruleCheckWarning?: RuleCheckWarning | null;
  ruleCheckCompletion?: string | null;
}

export type { MilestoneName };
