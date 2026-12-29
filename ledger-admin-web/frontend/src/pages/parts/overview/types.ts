// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ProjectView } from "@/lib/types";
import type { Readiness } from "../milestones/model";

export interface AttentionCount {
  /** The number of the anomalies of the ledger adds it up. */
  hygiene: boolean;
  kind: string;
  count: number;
  atLeast: boolean;
}

export interface AttentionItem {
  kind: string;
  entity: string;
  id: string;
  projectId: string;
  title: string | null;
  owner: string | null;
  updatedAt: string | null;
}

export interface OverviewProps {
  overview: {
    mcp: { state: string; reason: string };
    projects: ProjectView[];
    project: string | null;
    stats: { issues: number; specs: number; tasks: number };
  };
  console: {
    attentionItems: AttentionItem[];
    activeAttentionCounts: AttentionCount[];
    needsVerification: number;
    hygieneAnomalies: { count: number; atLeast: boolean };
    activeWork: number;
    blockedDisputed: number;
    specsCompleted: number;
    tasksCompleted: number;
    issuesOpen: number;
    specsActive: number;
    tasksActive: number;
    issuesDisputed: number;
    specsBlocked: number;
    tasksBlocked: number;
    totalItems: number;
    nonZeroIssuesByStatus: Record<string, number>;
    nonZeroIssuesBySeverity: Record<string, number>;
    nonZeroSpecsByStatus: Record<string, number>;
    nonZeroTasksByState: Record<string, number>;
  };
  projectNames: Record<string, string>;
  allProjectsToken: string;
  defaultProjectId: string | null;
  selectedAttentionKind: string | null;
  selectedAttentionAllHref: string | null;
  /** The full list of each kind that has items, by the kind. */
  attentionHrefs?: Record<string, string>;
  milestoneReadiness: Readiness[];
  hiddenMilestoneCount: number;
}
