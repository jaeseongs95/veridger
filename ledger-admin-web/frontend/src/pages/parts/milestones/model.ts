// SPDX-License-Identifier: AGPL-3.0-or-later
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
  items: number;
  verifiedItems: number;
  reportedItems: number;
  unworkedItems: number;
  reportedIssues: number;
  reportedSpecs: number;
  reportedTasks: number;
  testsTotal: number;
  testsPassed: number;
}

/** Whether a milestone is still to be closed and nothing keeps it from that or from being closed empty. */
export const showsReadiness = (m: Readiness) => m.status === "ACTIVE" && m.readinessState !== "BLOCKED";

/** The tests that the issues and tasks of a milestone need; only the page of one milestone gets them. */
export interface ItemTests {
  total: number;
  passed: number;
}

/** The records of a milestone and how far each is checked. */
export const coverageHref = (project: string | null, milestone: string) => href("/coverage", { project, milestone });

export const workspaceHref = (project: string | null, milestoneId: string, query: Query = {}) =>
  href("/milestones/workspace", { milestoneId, project, ...query });
