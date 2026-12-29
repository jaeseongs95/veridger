// SPDX-License-Identifier: AGPL-3.0-or-later
// What the pages of the test cases, the runs and the coverage read from the server.

export interface CaseMilestone {
  milestoneId: string;
  milestoneName: string;
  disabled: boolean;
}

export interface CaseItem {
  id: string;
  projectId: string;
  kindCode: string;
  title: string;
  summary: string | null;
  purpose: string;
  preconditions: string | null;
  inputs: string | null;
  steps: string | null;
  expectedResult: string | null;
  postconditions: string | null;
  environment: string | null;
  priority: string | null;
  test: { name: string; suite: string; framework: string | null; path: string | null; disabled: boolean } | null;
  tags: string[];
  priorId: string | null;
  state: string;
  version: number;
  milestones: CaseMilestone[];
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface TagChoice {
  code: string;
  name: string;
  retired: boolean;
  chosen: boolean;
}

export interface LastResult {
  outcome: string;
  runId: string;
  commit: string | null;
  publishedAt: string | null;
}

/** The texts of a case, as both the form of a new case and the form of an edit hold them. */
export type CaseTexts = {
  title: string;
  summary: string;
  purpose: string;
  preconditions: string;
  inputs: string;
  steps: string;
  expectedResult: string;
  postconditions: string;
  environment: string;
  priority: string;
  tags: string[];
};

/** A title is cut where there is no room for the whole of it, a character of two units counting as one. */
export const shortTitle = (title: string, length = 80) => {
  const characters = [...title];
  return characters.length > length ? `${characters.slice(0, length).join("")}…` : title;
};

export const priorityTone = (priority: string | null) => (priority === "P1" ? "bad" : priority === "P2" ? "warn" : "neutral");
