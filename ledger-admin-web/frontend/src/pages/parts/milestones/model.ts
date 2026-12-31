// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { href, type Query } from "@/lib/links";

/** How far a milestone is, as the server counts it (MilestoneService.Readiness). */
export interface Readiness {
  id: string;
  name: string;
  description: string | null;
  status: string;
  openIssues: number;
  totalIssues: number;
  openSpecs: number;
  totalSpecs: number;
  openTasks: number;
  totalTasks: number;
  readinessState: string;
  testsUnmet: number;
  uncheckedRecords: number;
  unverifiedIssues: number;
  unverifiedSpecs: number;
  unverifiedTasks: number;
  version: number;
  closedUnverified: number;
  done: number;
  remaining: number;
  total: number;
}

/** The records of a milestone and how far each is checked. */
export const coverageHref = (project: string | null, milestone: string) => href("/coverage", { project, milestone });

export const workspaceHref = (project: string | null, milestoneId: string, query: Query = {}) =>
  href("/milestones/workspace", { milestoneId, project, ...query });

/** What is left of a milestone, one text for each kind that has something left. */
export const leftParts = (m: Readiness): string[] =>
  (
    [
      ["milestones.left.issues", m.openIssues],
      ["milestones.left.tasks", m.openTasks],
      ["milestones.left.specs", m.openSpecs],
      ["milestones.left.tests", m.testsUnmet],
      ["milestones.left.records", m.uncheckedRecords],
    ] as const
  )
    .filter(([, count]) => count > 0)
    .map(([key, count]) => t(key, count));
