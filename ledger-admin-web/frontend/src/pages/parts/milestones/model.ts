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
  unverifiedIssues: number;
  unverifiedSpecs: number;
  unverifiedTasks: number;
  version: number;
  closedUnverified: number;
  done: number;
  remaining: number;
  total: number;
}

export const workspaceHref = (project: string | null, milestoneId: string, query: Query = {}) => href("/milestones/workspace", { milestoneId, project, ...query });

const joined = (parts: [string, number][]) =>
  parts
    .filter(([, count]) => count > 0)
    .map(([key, count]) => t(key, count))
    .join(" · ");

/** What is left of a milestone by kind, in one line. */
export const leftText = (m: Readiness) =>
  joined([
    ["milestones.left.issues", m.openIssues],
    ["milestones.left.tasks", m.openTasks],
    ["milestones.left.specs", m.openSpecs],
    ["milestones.left.tests", m.testsUnmet],
  ]);

export const workText = (m: Readiness) =>
  joined([
    ["milestones.confirm.issues", m.openIssues],
    ["milestones.confirm.tasks", m.openTasks],
    ["milestones.confirm.specs", m.openSpecs],
  ]);

export const testsText = (m: Readiness) => joined([["milestones.confirm.tests", m.testsUnmet]]);
