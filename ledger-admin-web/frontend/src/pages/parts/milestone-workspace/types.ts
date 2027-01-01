// SPDX-License-Identifier: AGPL-3.0-or-later
import type { CodeValue, Paging } from "@/lib/types";
import type { ItemTests, Readiness } from "../milestones/model";

export interface Tests {
  enabled: boolean;
  gateEnabled: boolean;
  ciCounted: boolean;
  members: number;
  failed: number;
  notRun: number;
  unmet: number;
}

export interface Rule {
  ruleId: string;
  level: string;
  title: string;
  body: string | null;
}

export interface PurposeCheck {
  purpose: { id: string; text: string };
  standing: string;
}

export interface RecordCoverage {
  kinds: { kind: string; counts: Record<string, number> }[];
}

export interface Item {
  id: string;
  title: string;
  state: string;
  severity: string | null;
}

export interface Case {
  caseId: string;
  kindCode: string;
  title: string;
  standing: string;
  lastRunId: string | null;
}

export interface DroppedCase {
  caseId: string;
  title: string;
  drops: { ownerKind: string; ownerId: string; droppedBy: string; droppedAt: string; reason: string }[];
}

export interface Run {
  id: string;
  source: string;
  ciRef: string | null;
  ciCommit: string | null;
  state: string;
  pass: number;
  fail: number;
  error: number;
  skip: number;
  flaky: number;
  createdAt: string;
  ciGateExcluded: boolean;
  ingestError: { errorLine: number | null; errorText: string | null } | null;
}

/** Lines or branches as they were counted; `percent` has one decimal and is null where there is nothing to run. */
export interface Measure {
  total: number;
  covered: number;
  percent: number | null;
}

interface Counted {
  lines: Measure;
  branches: Measure;
}

export interface Coverage {
  standing: string;
  /** Percentage points since the earlier milestone. */
  lineChange: number | null;
  branchChange: number | null;
  lineMinimum: number | null;
  branchMinimum: number | null;
  latest: { runId: string; coverage: Counted } | null;
  previous: { milestoneName: string; coverage: Counted } | null;
}

export interface WorkspaceProps {
  project: string;
  projectName: string;
  milestone: Readiness;
  tests: Tests;
  itemTests: ItemTests;
  beforeReleaseRules: Rule[];
  purposeChecks: PurposeCheck[];
  recordCoverage: RecordCoverage | null;
  kind: string;
  tabs: { kind: string; count: number }[];
  q: string | null;
  view?: string;
  views?: { token: string; count: number }[];
  operationKey: string;
  items?: Item[];
  categories?: CodeValue[];
  severities?: CodeValue[];
  cases?: Case[];
  droppedCases?: DroppedCase[];
  dropped?: number;
  /** The other milestones of the project, the latest first. */
  caseSources?: { id: string; name: string }[];
  linkCasesKey?: string;
  carryOverKey?: string;
  unlinkCaseKey?: string;
  /** The brief description of the cases of the page that have one, by case id. */
  caseSummaries?: Record<string, string>;
  /** How many cases linking every active one would add. */
  linkableCases?: number;
  /** How many cases bringing in those of another milestone would add, by that milestone. */
  carryOverCounts?: Record<string, number>;
  runs?: Run[];
  coverage?: Coverage | null;
  runStates?: string[];
  runSources?: string[];
  total: number | null;
  shown: { runState: string[] | null; runSource: string[] | null };
  /** What every form of the page sends, so that a write comes back to the same rows. */
  shownParameters: Record<string, string | string[]>;
  shownHref: string;
  paging: Paging;
  firstRow: number;
  lastRow: number;
}

/** What the tab of each kind tells as left; the tests count only while they can block closing. */
export const leftByKind = (m: Readiness, tests: Tests): Record<string, number> => ({
  issue: m.openIssues,
  task: m.openTasks,
  spec: m.openSpecs,
  test_case: tests.enabled && tests.gateEnabled ? tests.unmet : 0,
});

export const isItemKind = (kind: string) => kind === "issue" || kind === "task" || kind === "spec";
